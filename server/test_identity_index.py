"""隔离站点的凭据定位。全部设备与授权都在临时库内生成。"""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import hmac
import os
from pathlib import Path
import secrets
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from flask import Flask

import accounts
import agent_grants
import identity_index as index
import mobile_access
import store


class IdentityIndex(unittest.TestCase):
    def setUp(self):
        root=Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.users=root/'users'
        self.users.mkdir()
        self.enterContext(patch.object(store,'DATA',root/'data'))
        self.enterContext(patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(self.users),
            HUB_PRIMARY_USER='reader',HUB_BROWSER_DIR=str(root/'web')))
        self.enterContext(store.use('admin'))
        self.addCleanup(index.invalidate)
        store.init()
        index.warm()

    def add(self,name):
        self.assertIsNone(accounts.create(name,secrets.token_urlsafe()))
        with store.use(name),store.db(True) as c:
            return accounts.new_device(c,account_login=True)['token']

    def test_new_account_duplicate_then_revoke_and_rollback(self):
        key=store.digest(self.add('alice'))
        self.assertEqual(index.candidates('device',key),('alice',))
        self.add('bobby')
        with self.assertRaises(ValueError),store.use('bobby'),store.db(True) as c:
            c.execute('INSERT INTO devices VALUES(?,0)',(key,))
            raise ValueError()
        self.assertEqual(index.candidates('device',key),('alice',))
        with store.use('bobby'),store.db(True) as c:
            c.execute('INSERT INTO devices VALUES(?,0)',(key,))
        self.assertEqual(index.stats()['conflicts'],1)
        self.assertFalse(index.candidates('device',key))
        with store.use('alice'),store.db(True) as c:
            c.execute('DELETE FROM devices')
        self.assertEqual(index.candidates('device',key),('bobby',))
        accounts.update('bobby',{'enabled':False})
        self.assertFalse(index.candidates('device',key))

    def test_cold_start_old_schema_bad_neighbour_concurrent_misses(self):
        key=store.digest(self.add('bravo'))
        with store.use('bravo'),store.db(True) as c:
            c.execute('DROP TABLE mobile_grants')
        (self.users/'alpha.sqlite').write_bytes(b'invalid fixture')
        index.invalidate()
        def find(i):
            return index.candidates('device',key if i%2 else store.digest(str(i)))
        with patch.object(sqlite3,'connect',wraps=sqlite3.connect) as opened:
            with ThreadPoolExecutor(8) as pool:
                self.assertEqual(list(pool.map(find,range(32))),[(),('bravo',)]*16)
            self.assertEqual(opened.call_count,3)
        self.assertEqual(index.stats()['failed_accounts'],1)
        self.assertTrue(all(type(v) is int for v in index.stats().values()))

    def test_primary_and_member_do_not_cross_sites(self):
        key=store.digest(self.add('alice'))
        with store.db(True) as c:
            main=store.digest(accounts.new_device(c)['token'])
        self.assertEqual(index.candidates('device',main),('reader',))
        with patch.dict(os.environ,HUB_PRIMARY_USER='',HUB_ACCOUNTS_DIR=''), \
                patch.object(store,'DATA',self.users.parent/'other'):
            store.init()
            self.assertFalse(index.candidates('device',key))
            self.assertFalse(index.candidates('device',main))
        self.assertEqual(index.candidates('device',key),('alice',))

    def test_unavailable_database_retry_then_offline_replacement(self):
        key=store.digest(self.add('alice'))
        path=store.member_path('alice')
        index.invalidate()
        connect=sqlite3.connect

        def busy(db,*args,**kwargs):
            if str(db).startswith(path.as_uri()):
                raise sqlite3.OperationalError('busy')
            return connect(db,*args,**kwargs)

        with patch.object(index.time,'monotonic',return_value=10),patch.object(sqlite3,'connect',side_effect=busy):
            self.assertFalse(index.candidates('device',key))
        with patch.object(index.time,'monotonic',return_value=21):
            self.assertEqual(index.candidates('device',key),('alice',))
        self.assertEqual(index.stats()['failed_accounts'],0)
        # 模拟独立管理进程撤销设备。即使索引仍命中，账号库也没有授权。
        with closing(connect(path)) as c:
            c.execute('DELETE FROM devices')
            c.commit()
        for name in index.candidates('device',key):
            with store.use(name),store.db() as c:
                self.assertFalse(c.execute('SELECT 1 FROM devices WHERE key=?',(key,)).fetchone())
        index.invalidate()
        self.assertFalse(index.candidates('device',key))

    def test_routes_signed_and_personal_and_grant(self):
        token=self.add('alice')
        direct,backup='https://one.example.org','https://two.example.org'
        with patch.dict(os.environ,HUB_MOBILE_DIRECT=direct,HUB_MOBILE_BACKUP=backup,
                        HUB_MOBILE_HTTP='1',HUB_PUBLIC_LOGIN='1'):
            with store.use('alice'),store.db(True) as c:
                key=store.digest(token)
                mobile_access.follow(c,key)
                cfg=mobile_access.config(c,key,token)
                grant=agent_grants.create(c,'demo','daily','测试')
            credential=cfg['direct_token']
            stamp=str(store.now())+'.'+secrets.token_hex(16)
            path='/api/v1/session'
            msg=f'{stamp}\n{direct}\nGET\n{path}\n'.encode()
            proof='Shiye1 '+stamp+'.'+hmac.digest(bytes.fromhex(store.digest(credential)),msg,'sha256').hex()
            with Flask(__name__).test_request_context(path),patch.object(sqlite3,'connect') as opened:
                self.assertEqual(mobile_access.candidates(direct,proof),('alice',))
                self.assertFalse(mobile_access.candidates(backup,proof))
                self.assertEqual(mobile_access.candidates(direct,credential,personal=True),('alice',))
                self.assertFalse(mobile_access.candidates(backup,credential,personal=True))
                self.assertEqual(agent_grants._locate(grant['id']),'alice')
                opened.assert_not_called()
            with store.use('alice'),store.db(True) as c:
                agent_grants.revoke_all(c)
                c.execute('DELETE FROM devices')
            self.assertFalse(mobile_access.candidates(direct,credential,personal=True))
            self.assertIsNone(agent_grants._locate(grant['id']))
