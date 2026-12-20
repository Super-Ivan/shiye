"""固定公开标识、模拟响应和临时库，不访问真实平台。"""
import unittest
from unittest.mock import patch
import test_hub
from test_hub import feeds, hub, store


class Preview(unittest.TestCase):
    call = test_hub.Contract.call

    def setUp(self):
        self.enterContext(patch.object(store, 'DATA', store.DATA))
        test_hub.Contract.setUp(self)
        self.enterContext(patch.object(hub.throttle, '_recent', {}))
        self.enterContext(patch('fxembed.fetch',side_effect=TimeoutError()))
        self.download = self.enterContext(patch.object(feeds, 'download'))

    def preview(self, kind, value):
        return self.call('sources/resolve', 'POST', dict(kind=kind, url=value))

    def test_titles(self):
        before = self.call('sources').json
        for kind, value, title, name, route in [
                ('x', '@Sample', 'Twitter @某作者', '某作者', 'route:twitter/user/sample'),
                ('weibo', '123', '小明的微博', '小明', 'route:weibo/user/123'),
                ('telegram', 'Books', '  每周\n 读书 - Telegram Channel', '每周 读书', 'route:telegram/channel/books'),
                ('bili_video', '234', '某作者 的 bilibili 空间', '某作者', 'route:bilibili/user/video/234'),
                ('bili_dynamic', '234', '某作者 的 bilibili 动态', '某作者', 'route:bilibili/user/dynamic/234'),
                ('bili_video', '235', '某作者 的视频', '某作者', 'route:bilibili/user/video/235'),
                ('bili_dynamic', '235', '某作者的动态', '某作者', 'route:bilibili/user/dynamic/235')]:
            self.download.return_value = f'<rss><channel><title>{title}</title></channel></rss>'.encode()
            result = self.preview(kind, value)
            self.assertEqual(result.json, dict(kind=kind, url=value.lstrip('@').lower(), name=name,**({'supports_x_filters':True} if kind=='x' else {})))
            self.assertEqual(self.download.call_args.args,(route,))
            self.assertEqual(self.download.call_args.kwargs['redirects'],0)
            self.assertTrue(0 < self.download.call_args.kwargs['timeout'] <= 6)
        self.assertEqual(before, self.call('sources').json)

    def test_handle(self):
        channel = 'UC' + 'a' * 22
        self.download.return_value = (
            f'<html><head></head><body><link rel="canonical" href="https://www.youtube.com/channel/{channel}">'
            '<meta content="甲 &amp; 乙" property="og:title"></body></html>').encode()
        for value in ('https://youtube.com/@some_author?si=sample', '@some_author'):
            self.assertEqual(self.preview('youtube', value).json,
                             dict(kind='youtube', url=channel, name='甲 & 乙'))
            self.download.assert_called_with('https://www.youtube.com/@some_author', redirects=0, timeout=6)
        self.assertEqual(self.download.call_count, 1)
        self.download.return_value += ('<meta itemprop="channelId" content="UC' + 'b' * 22 + '">').encode()
        self.assertEqual(self.preview('youtube', '@other_author').status_code, 422)
        self.download.return_value = b'<script>{"channelId":"UCaaaaaaaaaaaaaaaaaaaaaa"}</script>'
        self.assertEqual(self.preview('youtube', '@other_author').status_code, 422)
        self.download.return_value = b'<feed xmlns="http://www.w3.org/2005/Atom"><title>Author</title></feed>'
        self.assertEqual(self.preview('youtube', channel).json['name'], 'Author')

    def test_bili_redirect_is_not_followed(self):
        with patch.object(feeds, 'VerifiedConnection') as conn:
            reply = conn.return_value.getresponse.return_value
            reply.status = 302
            reply.getheader.return_value = 'https://space.bilibili.com/123?from=share'
            self.download.return_value = b'<rss><channel><title>Hello</title></channel></rss>'
            result = self.preview('bili_video', 'https://b23.tv/abc?from=share')
            self.assertEqual(result.json, dict(kind='bili_video', url='123', name='Hello'))
            conn.return_value.request.assert_called_once_with('GET', '/abc')
            reply.getheader.return_value = 'https://m.bilibili.com/space/123/dynamic/?from=share'
            result = self.preview('bili_video', 'https://b23.tv/abc2')
            self.assertEqual(result.json, dict(kind='bili_video', url='123', name='Hello'))
            self.assertEqual(self.download.call_args.args[0], 'route:bilibili/user/video/123')
            for target in ('https://127.0.0.1/', 'https://space.bilibili.com.example.org/123',
                           'https://www.bilibili.com/video/123'):
                reply.getheader.return_value = target
                self.assertEqual(self.preview('bili_video', 'https://b23.tv/other').status_code, 422)
            self.assertEqual(self.download.call_count, 2)

    def test_denied(self):
        self.assertEqual(self.api.post('/api/v1/sources/resolve', json={'kind':'x','url':'a'}).status_code, 401)
        for kind, value in [('rss','https://example.org/'), ('youtube','https://youtube.com@evil.example/@user'),
                            ('youtube','@name?next=other'), ('youtube','https://youtube.com/@a%2Fb'),
                            ('x','https://127.0.0.1/'), ('bili_video','https://b23.tv.evil.example/abc')]:
            self.assertEqual(self.preview(kind, value).status_code, 400)
        with patch.object(hub.throttle, 'allow', return_value=False):
            self.assertEqual(self.preview('weibo', '123').status_code, 429)
        self.download.assert_not_called()

    def test_failed_title_preserves_identifier(self):
        self.download.return_value = b'<!DOCTYPE rss><rss/>'
        self.assertEqual(self.preview('weibo', '123').json, dict(kind='weibo',url='123',name=''))
        self.download.side_effect = TimeoutError()
        self.assertEqual(self.preview('x', '@Author').json, dict(kind='x',url='author',name='',supports_x_filters=True))
        self.assertEqual(self.preview('youtube', '@other_author').status_code, 422)
