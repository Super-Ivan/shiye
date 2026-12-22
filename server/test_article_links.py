import json
import unittest

import feeds
import rss_media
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

    def test_shared_link_is_not_a_weibo_source(self):
        item=self.detail('https://www.ithome.com/rss/',sample('正文','https://weibo.com/123/Abc123456'))
        self.assertFalse(item['weibo'])
        self.assertFalse(self.call('items').json['items'][0]['weibo'])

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
        raw = sample('视频介绍<img src="https://wx1.sinaimg.cn/large/other.jpg">'
                     '<video src="https://media.example.org/signed.mp4" '
                     'poster="//wx2.sinaimg.cn/orj480/cover.jpg">视频无法显示</video>',
                     'https://weibo.com/123/Abc123456')
        item = self.detail('route:weibo/user/1195230310',raw)
        self.assertEqual(item['kind'],'video')
        self.assertEqual(item['body'],'视频介绍')
        self.assertTrue(item['cover'])
        self.assertTrue(item['weibo'])
        self.assertTrue(self.call('items').json['items'][0]['weibo'])
        with store.db() as c:
            self.assertEqual(rss_media.resolve(c,item['id'],item['revision'],rss_media.COVER),
                             'https://wx2.sinaimg.cn/orj480/cover.jpg')
        self.assertNotIn('signed.mp4', json.dumps(item))
        placeholder = sample('视频无法显示', 'https://weibo.com/123/Abc123456')
        row = feeds.parse(placeholder,'route:weibo/user/123')[0]
        self.assertEqual((row['kind'],row['body']),('video',''))
        row = feeds.parse(sample('今天的视频无法显示，原因如下。'),'route:weibo/user/123')[0]
        self.assertEqual(row['kind'],'article')

    def test_weibo_video_candidates(self):
        source = 'route:weibo/user/123'
        for bad in ('https://wx1.sinaimg.cn.evil.org/large/x.jpg',
                    'https://wx1.sinaimg.cn/large/placeholder.jpg',
                    'https://wx1.sinaimg.cn/mw120/x.jpg',
                    'https://tva1.sinaimg.cn/crop.50/x.jpg',
                    'https://wx1.sinaimg.cn/large/track.mp4'):
            raw = sample(f'<img width="16" src="//wx1.sinaimg.cn/large/x.jpg">'
                         f'<video poster="{bad}"></video>')
            self.assertEqual(feeds.parse(raw,source)[0]['image'],'',bad)
        raw = sample('<img src="//tva1.sinaimg.cn/crop.50/a.jpg">'
                     '<img data-src="//wx1.sinaimg.cn/mw690/b.jpg"><video></video>')
        self.assertEqual(feeds.parse(raw,source)[0]['image'],'https://wx1.sinaimg.cn/mw690/b.jpg')

    def test_weibo_article_and_disabled_favorite(self):
        body='开头'+'正文'*200+'<a href="https://example.org/topic">链接</a>结尾<img src="https://wx1.sinaimg.cn/large/b.jpg">'
        item=self.detail('route:weibo/user/1195230310',sample(body))
        self.assertTrue(item['weibo'])
        self.assertTrue(item['cover'])
        self.assertEqual(item['body'],'开头'+'正文'*200+'链接结尾')
        self.assertEqual(item['layout']['parts'][1]['link'],'https://example.org/topic')
        self.call('items/'+item['id']+'/state','PATCH',{'starred':True})
        with store.db(True) as c:
            c.execute('UPDATE sources SET enabled=0 WHERE id=?',(item['source'],))
        old = self.call('items?filter=starred').json['items'][0]
        self.assertTrue(old['weibo'])
        self.assertFalse(old['cover'])

    def test_weibo_old_video_noise(self):
        item=self.detail('route:weibo/user/1195230310',sample('介绍<video></video>'))
        old='https://wx1.sinaimg.cn/thumbnail/tiny.jpg'
        fingerprint=feeds.content_fingerprint(item['title'],item['body'],item['url'],old,'')
        with store.db(True) as c:
            c.execute('UPDATE items SET image=?,fingerprint=? WHERE id=?',(old,fingerprint,item['id']))
        self.assertFalse(self.call('items').json['items'][0]['cover'])
        self.assertFalse(self.call('items/'+item['id']).json['cover'])
        with store.db() as c:
            self.assertIsNone(rss_media.resolve(c,item['id'],item['revision'],rss_media.COVER))
            row=c.execute('SELECT image,fingerprint,revision FROM items WHERE id=?',(item['id'],)).fetchone()
            self.assertEqual(tuple(row),(old,fingerprint,item['revision']))
