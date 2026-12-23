"""酷安公开订阅和可选热榜。只使用虚构 XML、模拟网络与临时库。"""
import unittest
from unittest.mock import patch
from urllib.parse import quote

import fetch_control
import hot_boards
import public_content
import test_hub
from test_hub import feeds, store


def xml(name, ids):
    items = ''.join(f'<item><title>示例 {key}</title><guid>重复的上游标识</guid>'
                    f'<link>https://www.coolapk.com/feed/{key}</link>'
                    '<description><![CDATA[正文<img src="https://img.example.org/a.jpg">]]>'
                    '</description></item>' for key in ids)
    return f'<rss><channel><title>{name}</title>{items}</channel></rss>'.encode()


class Routes(unittest.TestCase):
    def test_http_destination_and_encoding(self):
        topic = feeds.subscription('coolapk_topic', 'https://www.coolapk.com/t/相机%20C%2B%2B?share=1')
        with patch('feeds.http.client.HTTPConnection') as connection:
            reply = connection.return_value.getresponse.return_value
            reply.status = 200
            reply.read.return_value = b''
            for route, path in [(topic, '/coolapk/huati/%E7%9B%B8%E6%9C%BA%20C%2B%2B'),
                                ('route:coolapk/user/123/dynamic', '/coolapk/user/123/dynamic'),
                                ('route:coolapk/hot', '/coolapk/hot?sorted=false')]:
                feeds.download(route)
                connection.assert_called_with('routes', 1200, timeout=25)
                request = connection.return_value.request.call_args
                self.assertEqual(request.args, ('GET', path))
                self.assertNotIn('Cookie', request.kwargs['headers'])
            reply.status = 302
            with self.assertRaisesRegex(ValueError, 'http_302'):
                feeds.download(topic)
            self.assertEqual(connection.call_count, 4)


class CoolApk(unittest.TestCase):
    call = test_hub.Contract.call

    def setUp(self):
        self.enterContext(patch.object(store, 'DATA', store.DATA))
        test_hub.Contract.setUp(self)
        self.download = self.enterContext(patch.object(feeds, 'download'))

    def test_preview_then_add(self):
        for kind, raw, title, name, value, path in [
                ('coolapk_user', 'https://coolapk.com/u/123?from=share', '酷安个人动态-示例',
                 '示例', '123', 'user/123/dynamic'),
                ('coolapk_topic', '#手机  C++#', '酷安话题-手机 C++', '手机 C++',
                 '手机 C++', 'huati/' + quote('手机 C++'))]:
            route = 'route:coolapk/' + path
            self.download.return_value = xml(title, [1, 2, 2, 3, 4])
            preview = self.call('sources/resolve', 'POST', dict(kind=kind, url=raw))
            self.assertEqual(preview.json, dict(kind=kind, url=value, name=name,
                               samples=['示例 1', '示例 2', '示例 3']))
            self.assertEqual(self.call('sources/resolve', 'POST', dict(kind=kind, url=value)).json,
                             preview.json)
            self.download.assert_called_with(route, redirects=0, timeout=6)
            self.assertEqual(feeds.channel(route), (kind, value))
            self.assertTrue(feeds.permitted_route(route))
            self.assertTrue(public_content.eligible(route))
            self.assertEqual(fetch_control.platform(route), kind)
            link = feeds.platform_url(route)
            self.assertEqual(feeds.subscription(kind, link), route)
            data = dict(kind=kind, url=value, name=name)
            added = self.call('sources', 'POST', data)
            self.assertEqual(added.status_code, 201)
            self.assertEqual(self.call('sources', 'POST', dict(data, url=link)).status_code, 409)
            with store.db() as c:
                rows = c.execute('SELECT url,image FROM items WHERE source=?', (added.json['id'],)).fetchall()
                self.assertEqual(len(rows), 4)
                self.assertTrue(all(row['image'] == 'https://img.example.org/a.jpg' for row in rows))
        self.assertEqual(self.download.call_count, 2)

    def test_reject_invalid_values_and_noncanonical_routes(self):
        for kind, values in [
                ('coolapk_user', ['０１', '01', '1/dynamic', 'https://www.coolapk.com/feed/12']),
                ('coolapk_topic', ['..', 'a/b', 'a?b', 'a%20b', 'a\x00b', 'a' * 61,
                                   'https://coolapk.com.evil.example/t/abc',
                                   'https://x@coolapk.com/t/abc', 'https://coolapk.com/t/a%2Fb',
                                   'https://coolapk.com/t/%FF', 'https://coolapk.com/t/%252E'])]:
            for raw in values:
                with self.subTest(raw=raw):
                    result = self.call('sources/resolve', 'POST', dict(kind=kind, url=raw))
                    self.assertEqual(result.status_code, 400)
        self.download.assert_not_called()
        for path in ('user/1', 'user/1/dynamic?', 'huati/%41', 'huati/a%2Fb', 'huati/中文',
                     'huati/a%20%20b', 'huati/a+b', 'huati/..', 'hot?limit=9', 'toutiao'):
            route = 'route:coolapk/' + path
            self.assertIsNone(feeds.channel(route))
            self.assertFalse(feeds.permitted_route(route))
            self.assertFalse(public_content.eligible(route))
            self.assertEqual(feeds.platform_url(route), '')

    def test_unavailable_and_pending(self):
        self.download.side_effect = ValueError('http_429')
        data = dict(kind='coolapk_topic', url='https://www.coolapk.com/huati/相机')
        preview = self.call('sources/resolve', 'POST', data)
        self.assertEqual(preview.json, dict(kind='coolapk_topic', url='相机', name='', samples=[]))
        data.update(name='相机')
        failed = self.call('sources', 'POST', data)
        self.assertEqual(failed.status_code, 422)
        self.assertEqual(failed.json['reason'], 'rate_limited')
        added = self.call('sources', 'POST', dict(data, pending=True))
        self.assertEqual(added.status_code, 201)
        self.assertTrue(added.json['pending'])
        self.assertEqual(self.download.call_count, 2)

    def test_optional_board_and_original_links(self):
        with store.db(True) as c:
            boards = hot_boards.handle(c, {})['boards']
            self.assertFalse(next(b['enabled'] for b in boards if b['key'] == 'coolapk'))
            sid, = hot_boards.handle(c, dict(key='coolapk', enabled=True))['added']
            source = c.execute('SELECT * FROM sources WHERE id=?', (sid,)).fetchone()
            self.assertEqual(source['category'], 'hot')
            url = source['url']
            self.assertEqual(fetch_control.platform(url), 'coolapk_hot')
            self.assertTrue(feeds.permitted_route(url))
            data = xml('今日热门', [9, 7, 8, 9])
            rows = hot_boards.normalize(url, feeds.parse(data, url))
            self.assertEqual([r['title'] for r in rows], ['示例 9', '示例 7', '示例 8'])
            for replacement in (b'other.example.org/feed', b'www.coolapk.com/u'):
                with self.assertRaisesRegex(ValueError, 'empty_feed'):
                    feeds.parse(data.replace(b'www.coolapk.com/feed', replacement), url)
