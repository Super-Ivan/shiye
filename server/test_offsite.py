"""全程使用临时目录与虚构账号，不连接外部服务。"""
from contextlib import closing
import os
import sqlite3
import unittest
from unittest.mock import patch

import accounts
import agent_grants
import lifecycle
import offsite
import recovery_guard
import snapshots
import store
import test_agent_grants
import test_recovery_guard


class Offsite(unittest.TestCase):
    deliver=test_agent_grants.PersonalDelivery.deliver
    setUpFixture=test_recovery_guard.Recovery.setUpFixture
    setUp=test_recovery_guard.Recovery.setUp
    close=test_recovery_guard.Recovery.close

    def isolate(self):
        empty=self.root/'empty'
        empty.mkdir()
        self.enterContext(patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(empty)))
        self.enterContext(patch.object(store,'DATA',self.root/'unused'))

    def prepare(self,b):
        return self.root/offsite.prepare(b['name'],b['guard_sha256'],b['manifest_sha256'])['name']

    def test_no_credentials_and_isolated_restore(self):
        with store.use('original'),store.db(True) as c:
            owner=agent_grants._initialize(c)
            c.execute("INSERT INTO agent_grants VALUES('id',?,'a','t','n','secret-salt','secret-hash',1,1)",(owner,))
            agent_grants._remind(c,'id',24)
        with store.use('fixture'),store.db() as c:
            password=c.execute('SELECT password FROM profile').fetchone()[0]
        result=offsite.export()
        self.assertEqual(result['count'],2)
        bundle=self.root/result['name']/'bundle'
        self.assertNotIn(b'secret-salt',(bundle/'admin.sqlite').read_bytes())
        self.assertNotIn(password.encode(),(bundle/'fixture.sqlite').read_bytes())
        with closing(sqlite3.connect(bundle/'fixture.sqlite')) as c:
            for table in ('devices','account_logins','mobile_grants','device_names','pairing'):
                self.assertEqual(c.execute('SELECT count(*) FROM '+table).fetchone(),(0,))
        self.assertTrue(accounts.verify('fixture',self.password))
        self.isolate()
        stage=self.prepare(result)
        with self.assertRaises(ValueError):
            self.prepare(result)
        with patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(stage/'accounts')),patch.object(store,'DATA',stage/'data'):
            self.assertEqual(snapshots.checksum(recovery_guard.location()),result['guard_sha256'])
            with store.db() as c:
                recovery_guard.check_open(c)
                self.assertEqual(tuple(c.execute('SELECT id,salt,key_hash,active,widget FROM agent_grants').fetchone()),
                                 ('id','','',0,0))
            with store.use('fixture'),store.db() as c:
                self.assertFalse(accounts.enabled(c))
                self.assertEqual(tuple(c.execute('SELECT read,starred FROM state').fetchone()),(1,1))
                self.assertEqual(c.execute('SELECT password FROM profile').fetchone()[0],'')

    def test_resume_delivery_after_reauthorization(self):
        with store.use('original'),store.db(True) as c:
            old=agent_grants.create(c,'demo','daily','日报')
            agent_grants.change(c,old['id'],'widget_on')
            agent_grants.change(c,old['id'],'reminder',hours=24)
        receipt=self.deliver(old)
        with store.db(True) as c:
            item,source=c.execute('SELECT id,source FROM items').fetchone()
            c.execute('INSERT INTO state VALUES(?,1,1)',(item,))
        b=offsite.export()
        self.isolate()
        stage=self.prepare(b)
        self.enterContext(patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(stage/'accounts')))
        self.enterContext(patch.object(store,'DATA',stage/'data'))
        self.assertFalse((store.account_root()/'.agent-master').exists())
        self.deliver(old,status=401)
        with store.use('original'),store.db(True) as c:
            self.assertEqual(agent_grants.list_grants(c)[0]['state'],'revoked')
            self.assertEqual(c.execute('SELECT hours FROM agent_reminders').fetchone()[0],24)
            renewed=agent_grants.change(c,old['id'],'reauthorize')
        self.assertNotEqual(old['key'],renewed['key'])
        self.assertEqual(old['id'],renewed['id'])
        self.deliver(old,status=401)
        self.assertEqual(self.deliver(renewed,status=200)['receipt_id'],receipt['receipt_id'])
        batch=test_agent_grants.sample()
        batch['items'][0].update(revision=2,body='修订')
        self.deliver(renewed,dict(batch,batch_id='second'))
        with store.db() as c:
            self.assertEqual(tuple(c.execute('SELECT id,source,revision,read,starred FROM items JOIN state USING(id)').fetchone()),
                             (item,source,2,1,1))
            self.assertEqual(c.execute('SELECT count(*) FROM inbox_reports').fetchone()[0],2)
            self.assertFalse(c.execute('SELECT 1 FROM inbox_allowed').fetchone())

    def test_multiple_databases_require_accounts_directory(self):
        with patch.dict(os.environ,HUB_PRIMARY_USER=''):
            b=offsite.export()
            self.isolate()
            with patch.dict(os.environ,HUB_ACCOUNTS_DIR=''),self.assertRaisesRegex(ValueError,'HUB_ACCOUNTS_DIR'):
                self.prepare(b)
            self.assertFalse((self.root/('staged-'+b['name'])).exists())

    def test_stale_foreign_and_expired(self):
        with store.use('fixture'),store.db(True) as c:
            agent_grants.create(c,'demo','daily','日报')
        old=offsite.export()
        state=self.close()
        new=offsite.export()
        with self.assertRaises(ValueError):
            self.prepare(old)
        self.isolate()
        with self.assertRaisesRegex(ValueError,'guard digest'):
            self.prepare(dict(old,guard_sha256=new['guard_sha256']))
        with patch.dict(os.environ,HUB_PRIMARY_USER='other'),self.assertRaises(ValueError):
            self.prepare(new)
        with patch.object(snapshots,'now',return_value=state['deadline']):
            stage=self.prepare(new)
        with closing(sqlite3.connect(stage/'accounts/fixture.sqlite')) as c:
            self.assertEqual(lifecycle.status(c)['state'],'purged')
            self.assertFalse(c.execute('SELECT 1 FROM items').fetchone())
            self.assertFalse(c.execute('SELECT 1 FROM agent_reminders').fetchone())

    def test_manifest_and_content_corruption(self):
        b=offsite.export()
        bundle=self.root/b['name']/'bundle'
        listing=bundle/'manifest.json'
        raw=listing.read_bytes()
        listing.write_bytes(raw+b' ')
        with self.assertRaisesRegex(ValueError,'manifest digest'):
            self.prepare(b)
        listing.write_bytes(raw)
        (bundle/'fixture.sqlite').write_bytes(b'bad')
        with self.assertRaisesRegex(ValueError,'snapshot mismatch'):
            self.prepare(b)
        self.assertEqual(list(self.root.iterdir()),[bundle.parent])

    def test_purged_between_snapshot_and_guard_copy(self):
        with store.use('fixture'),store.db(True) as c:
            owner=agent_grants._initialize(c)
            c.execute("INSERT INTO agent_grants VALUES('id',?,'a','t','n','salt','hash',1,1)",(owner,))
            agent_grants._remind(c,'id',24)
        original=recovery_guard.export
        def overlap(path):
            state=self.close()
            with patch.object(store,'now',return_value=state['deadline']):
                self.assertTrue(lifecycle.purge_due('fixture'))
            original(path)
        with patch.object(recovery_guard,'export',side_effect=overlap):
            result=offsite.export()
        with closing(sqlite3.connect(self.root/result['name']/'bundle/fixture.sqlite')) as c:
            self.assertEqual(lifecycle.status(c)['state'],'purged')
            self.assertFalse(c.execute('SELECT 1 FROM items').fetchone())

    def test_changed_during_export(self):
        original=recovery_guard.export
        def overlap(path):
            original(path)
            self.close()
        with patch.object(recovery_guard,'export',side_effect=overlap),self.assertRaisesRegex(ValueError,'changed'):
            offsite.export()
        self.assertFalse(list(self.root.iterdir()))

    def test_changed_during_restore(self):
        b=offsite.export()
        original=snapshots.prepare
        def overlap(*args,**kwargs):
            count=original(*args,**kwargs)
            self.close()
            return count
        with patch.object(snapshots,'prepare',side_effect=overlap),self.assertRaisesRegex(ValueError,'changed'):
            self.prepare(b)
        self.assertEqual(list(self.root.iterdir()),[self.root/b['name']])
