"""隔离账号库，分享导入后的验证不访问外网。"""
import threading
import unittest
from unittest.mock import patch

from test_hub import hub, store
import test_source_shares as shares


class ShareSchedule(unittest.TestCase):
    request = shares.Shares.request
    web = shares.Shares.web
    device = shares.Shares.device
    share = shares.Shares.share
    code = shares.Shares.code

    def setUp(self):
        shares.Shares.setUp(self)
        self.enterContext(patch.dict(hub.os.environ, HUB_SCHEDULE='1'))
        self.enterContext(patch.object(hub, 'member_jobs', {}))
        self.rows = hub.fetch_control.rows
        self.fetch = self.enterContext(patch.object(hub.fetch_control, 'rows', side_effect=TimeoutError()))
        self.token = self.code()

    def receive(self):
        revision = self.share(self.alice, 'preview', code=self.token)['revision']
        return self.share(self.alice, 'import', code=self.token, revision=revision)

    def test_committed_async_and_scoped(self):
        with store.use('alice'), store.db(True) as c:
            c.execute("INSERT INTO sources(name,url,category,error) VALUES('other','https://example.org/other','subscription','pending')")
        release, entered, done = threading.Event(), threading.Event(), threading.Event()
        original = hub.run_for

        def worker(*args):
            try:
                original(*args)
            finally:
                done.set()

        def download(url, reserve, **kwargs):
            with store.db() as c:
                if store.space.get() == 'alice' and c.execute('SELECT 1 FROM sources WHERE url=?',(url,)).fetchone():
                    entered.set()
            if not release.wait(5):
                raise RuntimeError()
            if url.startswith('route:'):
                raise hub.fxembed.NoUpdates()
            raise TimeoutError()

        self.fetch.side_effect = download
        with patch.object(hub,'run_for',worker):
            try:
                result = self.receive()
                self.assertEqual(result['added_ids'], [2,3])
                self.assertTrue(result['automatic'] and result['queued'])
                self.assertTrue(entered.wait(5))
                self.assertTrue(self.request('/api/v1/sync',self.alice)['running'])
                self.assertFalse(self.receive()['queued'])
            finally:
                release.set()
                self.assertTrue(done.wait(5))
        self.assertEqual(self.fetch.call_count,2)
        other, rss, x = self.request('/api/v1/sources',self.alice)['sources']
        self.assertEqual((other['status'],rss['status'],x['status']),('pending','timeout','empty_feed'))
        self.assertEqual((x['last_success'],x['failures']),(0,0))
        self.assertGreaterEqual(x['next_retry'],store.now()+1795)

    def test_empty_rss_is_not_a_fetch_failure(self):
        with store.use('alice'),store.db(True) as c:
            c.execute("INSERT INTO sources(name,url,category,error) VALUES('rss','https://example.org/rss','subscription','pending')")
            source = dict(c.execute('SELECT * FROM sources').fetchone())
        self.fetch.side_effect = self.rows
        with store.use('alice'),patch.object(hub.feeds,'download') as download:
            download.return_value=b'<rss><channel><title>Demo</title></channel></rss>'
            hub.refresh(source)
            with store.db() as c:
                self.assertEqual(tuple(c.execute('SELECT error, failures,last_success FROM sources').fetchone()),('empty_feed',0,0))
            download.return_value=b'<rss><channel><item/></channel></rss>'
            hub.refresh(source)
            with store.db() as c:
                self.assertEqual(c.execute('SELECT failures FROM sources').fetchone()[0],1)

    def test_in_flight_scan_and_import_coalesce(self):
        with store.use('alice'):
            hub.job_state()['running'] = True
        with patch.object(hub.threading,'Thread') as thread:
            result = self.receive()
            self.assertTrue(result['queued'])
            thread.assert_not_called()
        self.assertEqual(set(self.request('/api/v1/sync',self.alice)),{'running','finished'})
        with store.use('alice'):
            hub.run(False)
            self.assertEqual(self.fetch.call_count,2)
            self.assertFalse(hub.job_state()['running'])
            self.assertEqual(hub.job_state()['manual'],0)

    def test_blocked_or_paused_after_import(self):
        with store.use('alice'):
            hub.job_state()['running'] = True
        result = self.receive()
        with store.use('alice'):
            with store.db(True) as c:
                c.execute('UPDATE sources SET enabled=0 WHERE id=1')
                c.execute('UPDATE sources SET due=? WHERE id=2',(store.now()+3600,))
            hub.run(True,999)
            self.fetch.assert_not_called()
            with store.db(True) as c:
                c.execute('UPDATE sources SET due=0')
                hub.quota.set_limits(c,dict(fetches=1))
                hub.quota.charge(c)
            hub.run(False,verify=result['added_ids'])
            self.fetch.assert_not_called()

    def test_import_after_scan_and_pause_before_download(self):
        with store.use('alice'):
            hub.job_state()['running'] = True
        self.assertTrue(self.receive()['queued'])
        original = hub._fetch

        def pause(task):
            name, row = task
            if row['id']==1:
                with store.use(name), store.db(True) as c:
                    c.execute('UPDATE sources SET enabled=0 WHERE id=1')
            original(task)

        with store.use('alice'), patch.object(hub,'_fetch',pause):
            hub.run(True,999)
        self.assertEqual(self.fetch.call_count,1)
        self.assertEqual(self.fetch.call_args.args[0],'route:twitter/user/alice')

    def test_thread_unavailable_keeps_import_for_scheduler(self):
        with patch.object(hub.threading.Thread,'start',side_effect=RuntimeError()):
            result = self.receive()
        self.assertTrue(result['automatic'])
        self.assertFalse(result['queued'])
        self.assertFalse(self.request('/api/v1/sync',self.alice)['running'])
        with store.use('alice'):
            hub.run(False)
        self.assertEqual(self.fetch.call_count,2)

    def test_one_broken_job_keeps_other_verification_running(self):
        with store.use('alice'):
            hub.job_state()['running']=True
        result=self.receive()
        with store.use('alice'):
            hub.job_state().pop('verify')
            with patch.object(hub,'refresh',side_effect=hub.sqlite3.OperationalError('busy')) as refresh, self.assertLogs(level='ERROR'):
                hub.run(False,verify=result['added_ids'])
            self.assertEqual(refresh.call_count,2)
            self.assertFalse(hub.job_state()['running'])
        rows=self.request('/api/v1/sources',self.alice)['sources']
        self.assertTrue(all(x['verification_due'] for x in rows))

    def test_disabled_schedule(self):
        with patch.dict(hub.os.environ,HUB_SCHEDULE='0'), patch.object(hub,'start') as start:
            result = self.receive()
            self.assertFalse(result['automatic'] or result['queued'])
            start.assert_not_called()
