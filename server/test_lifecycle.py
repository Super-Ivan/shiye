"""在虚构个人空间验证注销、撤权、冷静期与到期清理。"""
import os
from pathlib import Path
import secrets
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

import accounts
import browser_auth as browser
import lifecycle
import quota
import snapshots
import store


class Closure(unittest.TestCase):
    def setUp(self):
        folder=Path(self.enterContext(tempfile.TemporaryDirectory()))
        (folder/'accounts').mkdir()
        self.enterContext(patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(folder/'accounts'),
                                    HUB_PRIMARY_USER='original',HUB_BROWSER_DIR=str(folder/'web')))
        self.enterContext(patch.object(store,'DATA',folder/'data'))
        self.enterContext(store.use('admin'))
        store.init()
        self.password=secrets.token_urlsafe(16)
        with patch('hot_boards.DEFAULT_SOURCES', ()):  # 0.36 空成员库
            self.assertIsNone(accounts.create('fixture',self.password))
        with store.use('fixture'):
            with store.db(True) as c:
                self.assertIsNone(lifecycle.status(c))
                accounts.new_device(c,account_login=True)
                c.execute("INSERT INTO mobile_grants(device,salt,binding,sources) SELECT key,'','','{}' FROM devices")
                c.execute("INSERT INTO device_names SELECT key,'test' FROM devices")
                c.execute("INSERT INTO pairing VALUES('pair',1,1)")
                c.execute("INSERT INTO sources(id,name,url,category) VALUES(1,'s','https://example.org','subscription')")
                c.execute("INSERT INTO source_options(id,label) VALUES(1,'news')")
                c.execute("INSERT INTO source_groups VALUES('news')")
                c.execute("INSERT INTO items(id,source,native_id) VALUES('test',1,'test')")
                c.execute("INSERT INTO state(id,read,starred) VALUES('test',1,1)")
                c.execute("INSERT INTO rss_layouts VALUES('test','[]')")
            browser.issue(store.now(),True,None)

    def close(self):
        with store.use('fixture'):
            return lifecycle.close('fixture',self.password)

    def assert_revoked(self,c):
        for table in ('devices','account_logins','mobile_grants','device_names','pairing'):
            self.assertFalse(c.execute(f'SELECT 1 FROM {table}').fetchone(),table)
        self.assertEqual(browser.file().read_text(),'{}')

    def test_confirm_identity_and_password(self):
        with self.assertRaises(ValueError):
            lifecycle.close('fixture',self.password)
        with store.use('fixture'):
            with self.assertRaises(ValueError):
                lifecycle.close('someone_else',self.password)
            with self.assertRaises(PermissionError):
                lifecycle.close('fixture',secrets.token_urlsafe())
            self.assertTrue(browser.active(store.now()))
        for name in ('admin','original'):
            with store.use(name),self.assertRaises(ValueError):
                lifecycle.close(name,self.password)
            with self.assertRaises(ValueError):
                lifecycle.restore(name,self.password)
        self.assertTrue(accounts.verify('fixture',self.password))

    def test_cooling_period_and_recovery(self):
        state=self.close()
        self.assertEqual(state['state'],'pending')
        self.assertEqual(state['deadline']-state['requested'],7*86400)
        self.assertFalse(accounts.verify('fixture',self.password))
        with store.use('fixture'),store.db() as c:
            self.assert_revoked(c)
            self.assertEqual(tuple(c.execute('SELECT enabled,password FROM profile').fetchone()),(0,''))
        # 回退时旧版普通重置和启用不能跳过注销流程。
        for query in ("UPDATE profile SET password='invalid'","UPDATE profile SET enabled=1"):
            with store.use('fixture'),self.assertRaises(sqlite3.IntegrityError),store.db(True) as c:
                c.execute(query)
        replacement=secrets.token_urlsafe(16)
        with patch.object(store,'now',return_value=state['deadline']-1):
            self.assertFalse(lifecycle.purge_due('fixture'))
            with self.assertRaises(ValueError):
                lifecycle.restore('fixture','')
            lifecycle.restore('fixture',replacement)
        self.assertTrue(accounts.verify('fixture',replacement))
        self.assertFalse(accounts.verify('fixture',self.password))
        with store.use('fixture'),store.db() as c:
            self.assertIsNone(lifecycle.status(c))
            self.assert_revoked(c)
            self.assertEqual(tuple(c.execute('SELECT read,starred FROM state').fetchone()),(1,1))
        self.password=replacement
        self.assertEqual(self.close()['state'],'pending')

    def test_expired_and_repeated_purge(self):
        with store.use('fixture'),store.db(True) as c:
            quota.set_limits(c,dict(fetches=5))
            quota.charge(c)
        state=self.close()
        with store.db() as c:
            old=c.execute('SELECT count(*) FROM sources').fetchone()[0]
        with patch.object(store,'now',return_value=state['deadline']):
            with self.assertRaises(ValueError):
                lifecycle.restore('fixture',self.password)
            self.assertTrue(lifecycle.purge_due('fixture'))
            self.assertFalse(lifecycle.purge_due('fixture'))
        with store.use('fixture'),store.db() as c:
            self.assertEqual(lifecycle.status(c)['state'],'purged')
            self.assert_revoked(c)
            for table in ('items','rss_layouts','state','sources','source_options','source_groups','source_group_ids',
                          'quota_fetches','quota_limits'):
                self.assertFalse(c.execute(f'SELECT 1 FROM {table}').fetchone(),table)
            self.assertFalse(c.execute('PRAGMA foreign_key_check').fetchall())
        with store.db() as c:
            self.assertEqual(c.execute('SELECT count(*) FROM sources').fetchone()[0],old)
        with self.assertRaises(ValueError):
            lifecycle.restore('fixture',self.password)
        self.assertEqual(accounts.create('fixture',self.password),'duplicate_account')

    def test_snapshot_preserves_closure(self):
        state=self.close()
        backup=Path(self.enterContext(tempfile.TemporaryDirectory()))
        with patch.object(snapshots,'BACKUPS',backup):
            bundle=backup/snapshots.household()
            dest=backup/'recovered'
            self.assertEqual(snapshots.prepare(bundle,dest),2)
        with patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(dest/'accounts')),store.use('fixture'),store.db() as c:
            self.assertEqual(lifecycle.status(c),state)
            self.assertEqual(tuple(c.execute('SELECT enabled,password FROM profile').fetchone()),(0,''))

    def test_purge_rolls_back_on_write_failure(self):
        deadline=self.close()['deadline']
        with store.use('fixture'),store.db(True) as c:
            c.execute("""CREATE TRIGGER prevent_cleanup BEFORE DELETE ON sources
                         BEGIN SELECT RAISE(ABORT,'test'); END""")
        with patch.object(store,'now',return_value=deadline):
            with self.assertRaises(sqlite3.IntegrityError):
                lifecycle.purge_due('fixture')
            with store.use('fixture'),store.db(True) as c:
                self.assertEqual(lifecycle.status(c)['state'],'pending')
                self.assertEqual(c.execute('SELECT count(*) FROM state').fetchone()[0],1)
                c.execute('DROP TRIGGER prevent_cleanup')
            self.assertTrue(lifecycle.purge_due('fixture'))
