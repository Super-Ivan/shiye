"""成套备份与独立台账的隔离复验。"""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import json
import os
from pathlib import Path
import shutil
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

import accounts
import lifecycle
import recovery_guard
import snapshots
import store
import test_lifecycle


class Recovery(unittest.TestCase):
    setUpFixture=test_lifecycle.Closure.setUp
    close=test_lifecycle.Closure.close

    def setUp(self):
        self.setUpFixture()
        self.root=Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.object(snapshots,'BACKUPS',self.root))
        self.dest=self.root/'staged'

    def backup(self):
        return self.root/snapshots.household()

    def stage(self,bundle,guard=None,digest=None):
        self.assertEqual(snapshots.prepare(bundle,self.dest,guard=guard,expected_guard_sha256=digest),2)
        self.enterContext(patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(self.dest/'accounts')))
        self.enterContext(patch.object(store,'DATA',self.dest/'data'))

    def test_purge_after_backup_cannot_be_undone(self):
        bundle=self.backup()
        state=self.close()
        with patch.object(store,'now',return_value=state['deadline']):
            self.assertTrue(lifecycle.purge_due('fixture'))
        guard=self.root/'latest.sqlite'
        recovery_guard.export(guard)
        self.assertNotIn(b'fixture',guard.read_bytes())
        # 隔离容器只挂载独立副本和备份目录。
        isolated=self.root/'isolated'
        isolated.mkdir()
        self.enterContext(patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(isolated)))
        self.stage(bundle,guard,snapshots.checksum(guard))
        with self.assertRaises(ValueError):
            accounts.validate_primary()
        recovery_guard.location().parent.mkdir()
        shutil.copyfile(guard,recovery_guard.location())
        accounts.validate_primary()
        for change in ({'password':self.password},{'enabled':True}):
            with self.assertRaises(ValueError):
                accounts.update('fixture',change)
        with self.assertRaises(ValueError):
            lifecycle.restore('fixture',self.password)
        with store.use('fixture'),store.db() as c:
            self.assertEqual(lifecycle.status(c)['state'],'purged')
            for table in ('items','state','sources','devices','pairing'):
                self.assertFalse(c.execute('SELECT 1 FROM '+table).fetchone())

    def test_stale_pair_without_current_guard(self):
        bundle=self.backup()
        stale=self.root/'stale.sqlite'
        recovery_guard.export(stale)
        self.close()
        latest=self.root/'latest.sqlite'
        recovery_guard.export(latest)
        isolated=self.root/'empty'
        isolated.mkdir()
        with patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(isolated)):
            for digest in (None,snapshots.checksum(latest)):
                with self.assertRaisesRegex(ValueError,'digest'):
                    snapshots.prepare(bundle,self.dest,guard=stale,expected_guard_sha256=digest)
            self.assertFalse(self.dest.exists())

    def test_retry_interrupted_reactivation(self):
        state=self.close()
        with patch.object(recovery_guard,'cancel',side_effect=OSError()),self.assertRaises(OSError):
            lifecycle.restore('fixture',self.password)
        with store.use('fixture'),store.db() as c:
            self.assertEqual(lifecycle.status(c),state)
            self.assertFalse(accounts.enabled(c))
        self.backup()
        lifecycle.restore('fixture',self.password)
        self.assertTrue(accounts.verify('fixture',self.password))

    def test_latest_pending_and_expiration(self):
        bundle=self.backup()
        state=self.close()
        with patch.object(snapshots,'now',return_value=state['deadline']):
            expired=self.root/'expired'
            snapshots.prepare(bundle,expired)
            with closing(sqlite3.connect(expired/'accounts/fixture.sqlite')) as c:
                self.assertEqual(lifecycle.status(c)['state'],'purged')
                self.assertFalse(c.execute('SELECT 1 FROM items').fetchone())
        self.stage(bundle)
        with store.use('fixture'),store.db() as c:
            self.assertEqual(lifecycle.status(c),state)
            self.assertTrue(c.execute('SELECT 1 FROM items').fetchone())
            self.assertFalse(accounts.enabled(c))

    def test_cancelled_closure_requires_new_credentials(self):
        self.close()
        bundle=self.backup()
        lifecycle.restore('fixture',self.password)
        guard=recovery_guard.location()
        self.stage(bundle)
        recovery_guard.location().parent.mkdir()
        shutil.copyfile(guard,recovery_guard.location())
        self.assertFalse(accounts.verify('fixture',self.password))
        accounts.update('fixture',{'password':self.password})
        accounts.update('fixture',{'enabled':True})
        with store.use('fixture'),store.db() as c:
            self.assertTrue(accounts.enabled(c))
            self.assertIsNone(lifecycle.status(c))
            for table in ('account_logins','devices','mobile_grants','pairing'):
                self.assertFalse(c.execute('SELECT 1 FROM '+table).fetchone())

    def test_missing_stale_and_foreign_evidence(self):
        self.close()
        stale=self.root/'early.sqlite'
        recovery_guard.export(stale)
        bundle=self.backup()
        outdated=self.root/'outdated.sqlite'
        recovery_guard.export(outdated)
        lifecycle.restore('fixture',self.password)
        with self.assertRaises(ValueError):
            snapshots.prepare(bundle,self.dest,guard=outdated)
        with patch.dict(os.environ,HUB_PRIMARY_USER='another'),self.assertRaises(ValueError):
            snapshots.prepare(bundle,self.dest)
        empty=self.root/'foreign'
        empty.mkdir()
        with patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(empty)):
            for guard in (None,stale):
                with self.assertRaises(ValueError):
                    snapshots.prepare(bundle,self.dest,guard=guard)
            with recovery_guard.ledger(create=True,write=True):
                pass
            with self.assertRaises(ValueError):
                snapshots.prepare(bundle,self.dest)
            with store.db() as c:
                self.assertFalse(accounts.enabled(c))
        self.assertFalse(self.dest.exists())

    def test_legacy_inspect_only_and_rollback_import(self):
        legacy=self.root/'old'
        legacy.mkdir()
        manifest={}
        for name in accounts.names():
            with store.use(name):
                path=legacy/(name+'.sqlite')
                snapshots.snapshot(path)
                manifest[name]=snapshots.checksum(path)
        (legacy/'manifest.json').write_text(json.dumps(manifest))
        self.assertEqual(snapshots.inspect_legacy(legacy),2)
        bundle=self.backup()
        with self.assertRaisesRegex(ValueError,'inspect only'):
            snapshots.prepare(legacy,self.dest)
        with patch.object(recovery_guard,'register'):  # 模拟回退运行的版本不写独立台账。
            state=self.close()
        with patch.object(snapshots,'now',return_value=state['requested']+10):
            self.backup()
        self.stage(bundle)
        with store.use('fixture'),store.db() as c:
            self.assertEqual(lifecycle.status(c),state)

    def test_concurrent_backup_and_closure(self):
        snapshot=snapshots.snapshot
        with ThreadPoolExecutor(1) as pool:
            def overlap(path):
                result=snapshot(path)
                if path.stem=='fixture':
                    pool.submit(self.close).result(timeout=8)
                return result
            with patch.object(snapshots,'snapshot',side_effect=overlap):
                bundle=self.backup()
        self.stage(bundle)
        with store.use('fixture'),store.db() as c:
            self.assertEqual(lifecycle.status(c)['state'],'pending')
