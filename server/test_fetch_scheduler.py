"""用事件固定慢源，所有响应都来自内存。"""
import unittest
from threading import Event
from concurrent.futures import ThreadPoolExecutor, wait
from unittest.mock import patch

from test_hub import hub, store
import test_account_runtime
import fetch_control


class FetchScheduler(unittest.TestCase):
    def setUp(self):
        self.pool = hub.fetch_pool
        self.jobs = []
        self.release = Event()
        self.started = Event()

    def tearDown(self):
        self.release.set()
        for job in self.jobs:
            if not job.cancelled():
                job.result(timeout=5)
        stats = self.pool.summary()
        self.assertEqual((stats['running'],stats['queued'],stats['accounts']), (0,0,0))

    def submit(self, name, kind, callback, hot=False, url=''):
        def fetch(account, platform, key):
            with store.use(account):
                return fetch_control.coordinated(platform,key,callback,lambda:None,background=True)
        job = self.pool.submit(fetch,name,kind,f'fixture{len(self.jobs)}',hot=hot,url=url)
        self.jobs.append(job)
        return job

    def hold(self):
        self.started.set()
        self.assertTrue(self.release.wait(5))

    def test_slow_shared_lane_does_not_occupy_workers(self):
        for kind in ('bili_video','bili_dynamic','x','bili_video'):
            self.submit('alice',kind,self.hold)
        self.assertTrue(self.started.wait(2))
        self.assertEqual(self.pool.summary()['queued'],3)
        self.assertEqual(fetch_control.snapshot()['bili_video']['queued'],1)
        for who in ('bob','alice'):
            self.assertEqual(self.submit(who,'rss',store.space.get).result(1),who)

    def test_account_and_board_caps_leave_room_for_late_subscriber(self):
        self.submit('alice','weibo',self.hold,hot=True)
        self.submit('alice','telegram',self.hold)
        self.submit('alice','youtube',self.hold)
        self.submit('bob','coolapk_hot',self.hold,hot=True)
        self.assertTrue(self.started.wait(2))
        stats = self.pool.summary()
        self.assertEqual((stats['hot_running'],stats['hot_queued']), (1,1))
        self.assertEqual((stats['running'],stats['queued'],stats['accounts']), (2,2,2))
        self.assertEqual(self.submit('carol','rss',store.space.get).result(1),'carol')
        self.submit('carol','rss',self.hold)
        self.submit('dave','x',self.hold)
        self.assertEqual(self.pool.summary()['running'],3)
        self.assertEqual(self.pool.summary()['queued'],3)

    def test_one_slow_host_leaves_another_rss_slot(self):
        self.submit('alice','rss',self.hold,url='https://slow.example/one')
        self.assertTrue(self.started.wait(2))
        self.submit('alice','rss',self.hold,url='https://SLOW.example./two')
        self.assertEqual(self.pool.summary()['queued'],1)
        self.assertEqual(self.submit('alice','rss',store.space.get,
                                     url='https://fast.example/').result(1),'alice')
        self.submit('alice','rss',self.hold,url='https://second.example/')
        self.assertEqual(self.pool.summary()['running'],2)
        self.assertEqual(self.submit('bob','weibo',store.space.get).result(1),'bob')

    def test_round_robin_and_cancelled_job(self):
        order = []
        self.submit('alice','x',self.hold)
        self.assertTrue(self.started.wait(2))
        for who in ['alice']*5 + ['bob']*2 + ['carol']*2:
            self.submit(who,'x',lambda:order.append(store.space.get()))
        cancelled = self.submit('bob','x',lambda:self.fail('已取消'))
        self.assertTrue(cancelled.cancel())
        self.assertFalse(wait([cancelled],timeout=0).not_done)
        self.assertEqual(self.pool.summary()['queued'],9)
        self.release.set()
        for job in self.jobs[:-1]:
            job.result(timeout=3)
        self.assertEqual(order,['alice','bob','carol']*2 + ['alice']*3)

    def test_shared_slow_rss_host_does_not_occupy_both_slots(self):
        self.submit('alice','rss',self.hold,url='https://slow.example.org/one')
        self.assertTrue(self.started.wait(2))
        blocked=self.submit('bob','rss',self.hold,url='https://SLOW.example.org./two')
        self.assertEqual(self.submit('carol','rss',store.space.get,url='https://fast.example.org/').result(1),'carol')
        self.assertFalse(blocked.running())

    def test_failure_releases_lane(self):
        def fail():
            self.hold()
            raise TimeoutError()
        failed = self.submit('alice','coolapk_user',fail)
        self.jobs.remove(failed)
        self.assertTrue(self.started.wait(2))
        other = self.submit('bob','coolapk_topic',store.space.get)
        self.release.set()
        self.assertIsInstance(failed.exception(timeout=2),TimeoutError)
        self.assertEqual(other.result(timeout=2),'bob')


class AccountBatch(unittest.TestCase):
    setUp = test_account_runtime.Runtime.setUp

    def test_slow_boards_in_first_batch_do_not_block_another_account(self):
        with store.use('alice'),store.db(True) as c:
            c.execute('DELETE FROM sources')
            c.executemany("INSERT INTO sources(name,url,category) VALUES(?,?,'hot')",
                          [(key,url) for url,key in hub.hot_boards.ROUTES.items()])
        boards, release, rss = Event(), Event(), Event()
        def refresh(row):
            if store.space.get() == 'alice':
                boards.set()
                release.wait(5)
            elif store.space.get() == 'bobby' and row['category'] == 'subscription':
                rss.set()
        with patch.object(hub,'refresh',refresh),ThreadPoolExecutor(2) as workers:
            first = workers.submit(hub.run_for,'alice',True,None)
            try:
                self.assertTrue(boards.wait(2))
                second = workers.submit(hub.run_for,'bobby',True,None)
                self.assertTrue(rss.wait(1))
                second.result(timeout=2)
                self.assertFalse(first.done())
                self.assertEqual(hub.fetch_pool.summary()['hot_queued'],len(hub.hot_boards.ROUTES)-1)
            finally:
                release.set()
            first.result(timeout=3)
