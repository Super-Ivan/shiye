import json
import unittest

import feeds
import store
import test_hub


def sample(body, url='https://t.me/demo/5'):
    return f"""<rss><channel><item><title>演示</title><guid>article</guid>
        <link>{url}</link><description><![CDATA[{body}]]></description>
        </item></channel></rss>""".encode()


class ArticleLinks(unittest.TestCase):
    setUp = test_hub.Contract.setUp
    call = test_hub.Contract.call
    ingest = test_hub.Contract.ingest

    def detail(self, source, raw):
        with store.db() as c:
            sid = c.execute('SELECT id FROM sources WHERE url=?', (source,)).fetchone()[0]
        self.ingest(raw, sid)
        with store.db() as c:
            key = c.execute('SELECT id FROM items WHERE source=?', (sid,)).fetchone()[0]
        return self.call('items/'+key).json

    def test_telegram(self):
        raw = sample('<a href="https://www.v2ex.com/t/1#r2"><b>热点</b></a>'
                     '<br>更多 https://example.org/topic?a=1&amp;b=2。<img src="/photo"/>')
        item = self.detail('route:telegram/channel/telegram', raw)
        parts = item['layout']['parts']
        self.assertEqual([p['link'] for p in parts if 'link' in p],
                         ['https://www.v2ex.com/t/1#r2','https://example.org/topic?a=1&b=2'])
        self.assertTrue(parts[0]['b'])
        self.assertFalse(any('src' in p or 'image' in p for p in parts))
        self.assertEqual(self.detail('route:telegram/channel/telegram', raw)['revision'],1)

    def test_hot(self):
        item = self.detail('route:weibo/search/hot', sample('<a href="/topic?q=热点">热点</a>', 'https://weibo.com/'))
        self.assertEqual(item['layout']['parts'][0]['link'], 'https://weibo.com/topic?q=%E7%83%AD%E7%82%B9')

    def test_plain_and_hidden(self):
        raw = sample('第一行\nhttps://example.org/abc。')
        parts = json.loads(feeds.parse(raw, 'https://example.org/rss')[0]['layout'])['parts']
        self.assertEqual(parts[1]['break'],1)
        self.assertEqual(parts[1]['link'],'https://example.org/abc')
        self.assertFalse(feeds.parse(raw,feeds.BRIDGE)[0]['layout'])
        body = ''.join('<a href="'+url+'">不跳转</a>' for url in
                       ['javascript:bad','file:///tmp','intent://x','https://u:p@example.org/',
                        'https://127.0.0.1','https://127.1','https://local.lan','https://example.org:8443'])
        body += '<script>https://example.org/hidden</script><code>https://example.org/code</code>'
        parts = json.loads(feeds.parse(sample(body),'https://example.org/rss')[0]['layout'])['parts']
        self.assertFalse(any('link' in part for part in parts))

    def test_weibo(self):
        raw = sample('视频介绍<video src="https://media.example.org/signed.mp4" '
                     'poster="https://img.example.org/cover.jpg">视频无法显示</video>',
                     'https://weibo.com/123/Abc123456')
        item = self.detail('route:weibo/user/1195230310',raw)
        self.assertEqual(item['kind'],'video')
        self.assertEqual(item['body'],'视频介绍')
        self.assertTrue(item['cover'])
        self.assertNotIn('signed.mp4', json.dumps(item))
        placeholder = sample('视频无法显示', 'https://weibo.com/123/Abc123456')
        row = feeds.parse(placeholder,'route:weibo/user/123')[0]
        self.assertEqual((row['kind'],row['body']),('video',''))
        row = feeds.parse(sample('今天的视频无法显示，原因如下。'),'route:weibo/user/123')[0]
        self.assertEqual(row['kind'],'article')
