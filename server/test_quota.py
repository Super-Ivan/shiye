"""独立账号库上的配额回归，不访问订阅源。"""
import os
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch

import quota
import store


class Quota(unittest.TestCase):
    def setUp(self):
        data = Path(self.enterContext(tempfile.TemporaryDirectory()))
        members = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(patch.dict(os.environ, HUB_ACCOUNTS_DIR=members, HUB_PRIMARY_USER='first_reader'))
        self.enterContext(patch.object(store, 'DATA', data))
        self.enterContext(store.use('member_a'))
        for name in ('member_a', 'member_b'):
            store.init(creating=store.member_path(name))

    @staticmethod
    def tables(c):
        return c.execute("SELECT name FROM sqlite_master WHERE name LIKE 'quota_%'").fetchall()

    def test_legacy_and_primary(self):
        with store.db() as c:
            self.assertEqual(quota.info(c)['limits'],
                             dict(sources=50, items=20000, mib=256, fetches=120))
            self.assertFalse(self.tables(c))
        for name in ('admin', 'first_reader'):
            with store.use(name), store.db(True) as c:
                self.assertIsNone(quota.info(c))
                quota.check(c)
                quota.charge(c)
                with self.assertRaises(ValueError):
                    quota.set_limits(c, {'items': 1})
                self.assertFalse(self.tables(c))

    def test_validate_update_and_isolate(self):
        with store.db(True) as c:
            for invalid in (None, [], {}, {'sources': 101}, {'items': 0}, {'mib': 4097},
                            {'fetches': 3601}, {'fetches': 2.0}, {'items': True}, {'extra': 1}):
                with self.assertRaises(ValueError):
                    quota.set_limits(c, invalid)
            quota.set_limits(c, dict(sources=3, items=40, mib=8, fetches=1))
            quota.charge(c)
            quota.set_limits(c, {'sources': 2})
        with store.db() as c:
            state = quota.info(c)
            self.assertEqual(state['limits'], dict(sources=2, items=40, mib=8, fetches=1))
            self.assertTrue(state['blocked'])
            self.assertEqual(state['used']['fetches'], 1)
        with store.use('member_b'), store.db() as c:
            self.assertEqual(quota.info(c)['limits']['sources'], 50)
            self.assertEqual(quota.info(c)['used']['fetches'], 0)

    def test_pause_and_resume(self):
        with store.db(True) as c:
            quota.set_limits(c, {'sources': 1})
            c.execute("""INSERT INTO sources(name,category,enabled)
                         VALUES('first','subscription',1),('second','subscription',0)""")
            quota.charge(c)
            with self.assertRaises(quota.Exceeded) as err:
                quota.charge(c, adding=True)
            self.assertEqual(err.exception.resource, 'sources')
        with self.assertRaises(quota.Exceeded), store.db(True) as c:
            c.execute('UPDATE sources SET enabled=1')
            quota.check(c)
        with store.db(True) as c:
            self.assertEqual(quota.info(c)['used']['sources'], 1)
            c.execute('UPDATE sources SET enabled=0')
            quota.charge(c, adding=True)
            self.assertEqual(quota.info(c)['used']['fetches'], 2)

    def test_rollback_over_limit_preserves_prepaid_fetch(self):
        with store.db(True) as c:
            quota.set_limits(c, {'items': 1, 'mib': 1})
            c.execute("INSERT INTO items(id,active) VALUES('old',0)")
            quota.charge(c)
        for sql, resource in (("INSERT INTO items(id) VALUES('new')", 'items'),
                              ("UPDATE items SET body=zeroblob(1100000)", 'mib')):
            with self.assertRaises(quota.Exceeded) as err, store.db(True) as c:
                c.execute(sql)
                quota.check(c)
            self.assertEqual(err.exception.resource, resource)
        with store.db() as c:
            self.assertEqual([tuple(row) for row in c.execute('SELECT id,body FROM items')], [('old', None)])
            self.assertEqual(quota.info(c)['used']['fetches'], 1)

    def test_rolling_window(self):
        with patch.object(store, 'now', return_value=3600) as clock, store.db(True) as c:
            quota.set_limits(c, {'fetches': 3})
            for bad in (True, 0, -1, 0.1):
                with self.assertRaises(ValueError):
                    quota.charge(c, bad)
            quota.charge(c, 2)
            clock.return_value = 7199
            quota.charge(c)
            with self.assertRaises(quota.Exceeded) as err:
                quota.charge(c)
            self.assertEqual(err.exception.resource, 'fetches')
            self.assertEqual(quota.info(c)['reset_at'], 7200)
            clock.return_value = 7200
            self.assertEqual(quota.info(c)['used']['fetches'], 1)
            quota.charge(c, 2)
            clock.return_value = 10800
            self.assertEqual(quota.info(c)['used']['fetches'], 0)
            self.assertFalse(quota.info(c)['blocked'])

    def test_lowering_limit_never_truncates_existing_data(self):
        with store.db(True) as c:
            c.execute("INSERT INTO items(id) VALUES('old'),('new')")
            c.execute("INSERT INTO state(id,starred) VALUES('old',1)")
            self.assertTrue(quota.set_limits(c, {'items': 1})['blocked'])
        with self.assertRaises(quota.Exceeded) as err, store.db(True) as c:
            quota.charge(c)
        self.assertEqual(err.exception.resource, 'items')
        with store.db(True) as c:
            self.assertEqual(c.execute("SELECT count(*) FROM items").fetchone()[0], 2)
            c.execute("UPDATE state SET read=1 WHERE id='old'")
            self.assertEqual(tuple(c.execute("SELECT read,starred FROM state").fetchone()), (1, 1))
            self.assertEqual(quota.info(c)['used']['fetches'], 0)
            self.assertFalse(quota.set_limits(c, {'items': 2})['blocked'])
            quota.charge(c)

    def test_serialized_budget(self):
        with store.db(True) as c:
            quota.set_limits(c, {'fetches': 1})

        def worker(_):
            try:
                with store.use('member_a'), store.db(True) as c:
                    quota.charge(c)
                return True
            except quota.Exceeded:
                return False

        with ThreadPoolExecutor(3) as workers:
            self.assertEqual(sum(workers.map(worker, range(3))), 1)
