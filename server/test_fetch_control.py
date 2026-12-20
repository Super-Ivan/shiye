"""内存协调、临时成员库与延迟模拟响应。"""
from concurrent.futures import ThreadPoolExecutor
from threading import Event
from unittest.mock import Mock, patch
import unittest

import test_hub
import test_governance
import fetch_control as control
from test_hub import hub, store

SOURCES = '/api/v1/sources'


class Fetch(unittest.TestCase):
    def test_same_account_coalesces_concurrent_requests(self):
        ready, held = Event(), Event()
        def respond():
            ready.set()
            self.assertTrue(held.wait(3))
            return b'sample'
        reserve = Mock()
        with ThreadPoolExecutor(2) as pool:
            first = pool.submit(control.coordinated,'x','duplicate',respond,reserve)
            self.assertTrue(ready.wait(2))
            with patch.object(control.Future,'result',autospec=True,side_effect=self._release(held,control.Future.result)):
                self.assertEqual(control.coordinated('x','duplicate',respond,reserve),b'sample')
            self.assertEqual(first.result(),b'sample')
            reserve.assert_called_once()

    @staticmethod
    def _release(event, result):
        def wake(future, timeout=None):
            event.set()
            return result(future, timeout)
        return wake

    def test_platform_lanes(self):
        ready, held = Event(), Event()
        def respond():
            ready.set()
            self.assertTrue(held.wait(3))
        def request(kind):
            return control.coordinated(kind,kind,respond,lambda:None)
        with ThreadPoolExecutor(2) as pool:
            first = pool.submit(request,'bili_video')
            self.assertTrue(ready.wait(2))
            self.assertFalse(control._lanes['bili_dynamic'].acquire(blocking=False))
            self.assertEqual(control.snapshot()['bili_video']['running'],1)
            self.assertFalse(control._lanes['x'].acquire(blocking=False))
            self.assertEqual(control.coordinated('weibo','other',lambda:1,lambda:None),1)
            held.set()
            first.result()

    def test_cache_expiry_and_isolation(self):
        load = Mock(side_effect=[b'a',b'b',b'c'])
        def request():
            return control.coordinated('x','cache',load,lambda:None,preview=True)
        with patch.object(control,'_cache',control.OrderedDict()):
            with store.use('alice'):
                self.assertEqual(request(),b'a')
                self.assertEqual(request(),b'a')
            with store.use('bob'):
                self.assertEqual(request(),b'b')
            with store.use('alice'),patch.object(control,'monotonic',return_value=control.monotonic()+61):
                self.assertEqual(request(),b'c')

    def test_backoff(self):
        for code, category in [('http_403','auth_required'),('http_429','rate_limited'),
                               ('TimeoutError','timeout'),('not_feed','invalid_feed'),
                               ('guest_unavailable','guest_unavailable'),('empty_feed','empty_feed')]:
            self.assertEqual(control.classify(code), category)
            self.assertGreater(control.backoff(code,1),control.backoff(code,0))
            self.assertEqual(control.backoff(code,100),14400)
        self.assertNotIn('sensitive',control.code_for(ValueError('http_500?sensitive')))


class Member(unittest.TestCase):
    request = test_governance.Governance.request
    device = test_governance.Governance.device
    web = test_governance.Governance.web
    def setUp(self):
        test_governance.Governance.setUp(self)
        self.enterContext(patch('fxembed.fetch',side_effect=TimeoutError()))

    def test_preview_then_add(self):
        self.feed.return_value = test_hub.xml().replace(b'https://example.org/a',b'https://x.com/sample/status/101').replace(b'<channel>', b'<channel><title>Twitter @Author</title>')
        data = dict(kind='x',url='sample')
        self.assertEqual(self.request(SOURCES+'/resolve',self.phone,data)['name'],'Author')
        self.request(SOURCES,self.phone,dict(data,name='Renamed'),status=201)
        self.assertEqual(self.feed.call_count,1)
        self.assertEqual(self.request('/admin/profile',self.member)['quota']['used']['fetches'],1)
        row = self.request(SOURCES,self.phone)['sources'][0]
        self.assertEqual((row['status'],row['count'],row['name']),('ok',1,'Renamed'))

    def test_pending_durable_retry(self):
        data = dict(kind='x',url='author',name='Author')
        self.feed.side_effect = ValueError('http_429')
        self.assertEqual(self.request(SOURCES,self.phone,data,status=422)['reason'],'rate_limited')
        self.assertEqual(self.request(SOURCES,self.phone)['sources'],[])
        self.request(SOURCES,self.phone,dict(data,pending=1),status=400)
        result = self.request(SOURCES,self.phone,dict(data,pending=True),status=201)
        self.assertTrue(result['pending'])
        self.request(SOURCES,self.phone,dict(data,pending=True),status=409)
        catalog = self.request(SOURCES,self.phone)
        self.assertTrue(catalog['supports_pending'])
        self.assertEqual(catalog['sources'][0]['status'],'pending')
        self.assertEqual(self.feed.call_count,1)
        with store.use('alice'):
            hub.run(False)
            hub.run(True)
        row = self.request(SOURCES,self.phone)['sources'][0]
        self.assertEqual(row['status'],'rate_limited')
        self.assertGreater(row['next_retry'], store.now()+1750)
        self.assertEqual(self.feed.call_count,2)
        self.feed.side_effect = None
        self.feed.return_value=self.raw.replace(b'https://example.org/a',b'https://x.com/author/status/102')
        with store.use('alice'):
            with store.db(True) as c:
                c.execute('UPDATE sources SET due=0')
            hub.run(False)
        row = self.request(SOURCES,self.phone)['sources'][0]
        self.assertEqual((row['status'],row['next_retry'],row['count']),('ok',0,1))

    def test_pending_quota_and_health_access(self):
        self.request('/admin/source-health',self.member,status=403)
        self.request('/admin/source-health',self.phone,status=401)
        self.request('/admin/accounts/alice',self.owner,dict(limits=dict(sources=1)))
        self.request(SOURCES,self.phone,dict(name='Saved',url='https://example.org/one',pending=True),status=201)
        self.request(SOURCES,self.phone,dict(name='Other',url='https://example.org/two',pending=True),status=429)
        self.assertEqual(len(self.request(SOURCES,self.phone)['sources']),1)
        self.feed.assert_not_called()
    def test_preview_without_entries_is_not_success(self):
        data=dict(kind='x',url='public_sample')
        self.feed.return_value=b'<rss><channel><title>Twitter @Sample</title></channel></rss>'
        before=control.snapshot()['x']['success']
        self.assertEqual(self.request(SOURCES+'/resolve',self.phone,data)['name'],'Sample')
        self.assertEqual(control.snapshot()['x']['success'],before)
        self.assertEqual(control.snapshot()['x']['last_error'],'empty_feed')
        self.feed.return_value=self.raw.replace(b'https://example.org/a',b'https://x.com/public_sample/status/103')
        self.request(SOURCES,self.phone,dict(data,name='Sample'),status=201)
        self.assertEqual(self.feed.call_count,2)

    def test_pending_quota_retry_window(self):
        self.request('/admin/accounts/alice',self.owner,dict(limits=dict(fetches=1)))
        self.request(SOURCES,self.phone,dict(name='First',url='https://example.org/first'),status=201)
        self.request(SOURCES,self.phone,dict(name='Second',url='https://example.org/next',pending=True),status=201)
        row=self.request(SOURCES,self.phone)['sources'][-1]
        self.assertTrue(row['quota_blocked'])
        self.assertGreater(row['next_retry'],store.now()+3500)
        self.assertFalse(row['automatic'])
