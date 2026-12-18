import json
import unittest
from unittest.mock import patch
import test_hub
import feeds
import store
import rss_media
import snapshots
import shutil
import tempfile
from pathlib import Path


class ArticleLayout(unittest.TestCase):
    setUp=test_hub.Contract.setUp
    call=test_hub.Contract.call
    ingest=test_hub.Contract.ingest

    def test_pre_layout_snapshot_and_restored_media(self):
        # 模拟升级前只有纯文本的数据库，保留读过和收藏的同一篇文章。
        self.ingest(test_hub.xml('before'))
        key=self.call('items').json['items'][0]['id']
        self.call('items/'+key+'/state','PATCH',dict(read=True,starred=True))
        with store.db(True) as c:
            c.execute('DROP TABLE rss_layouts')
        store.init()
        self.assertNotIn('layout',self.call('items/'+key).json)
        self.ingest(test_hub.xml('<![CDATA[<p>after</p><img src="figure.jpg">]]>'))
        before=self.call('items/'+key).json
        self.assertTrue(before['read'] and before['starred'])
        self.assertIn('layout',before)
        with tempfile.TemporaryDirectory() as tmp:
            backup=Path(tmp)/'backup.sqlite'
            snapshots.snapshot(backup)
            destination=Path(tmp)/'restored'
            destination.mkdir()
            shutil.copyfile(backup,destination/'hub.sqlite')
            with patch.object(store,'DATA',destination):
                store.init()
                self.assertEqual(self.call('items/'+key).json,before)
                # 原库和恢复副本不能相互写入。
                self.call('items/'+key+'/state','PATCH',dict(starred=False))
                self.assertFalse(self.call('items/'+key).json['starred'])
        self.assertEqual(self.call('items/'+key).json,before)

    def test_layout_after_legacy_writer_and_upgrade(self):
        # 旧容器只认识 items。回退期间它可以更新正文，但不会同步删除新版布局。
        self.ingest(test_hub.xml('<![CDATA[<p>old</p><img src="photo.jpg">]]>'))
        key=self.call('items').json['items'][0]['id']
        self.call('items/'+key+'/state','PATCH',dict(read=True,starred=True))
        old=self.call('items/'+key).json
        index=next(p['image'] for p in old['layout']['parts'] if 'image' in p)
        with store.db(True) as c:
            c.execute("UPDATE items SET body='new text',revision=revision+1,fingerprint=? WHERE id=?",
                      (feeds.digest('legacy'),key))
        store.init()
        article=self.call('items/'+key).json
        self.assertEqual(article['body'],'new text')
        self.assertNotIn('layout',article)
        with patch('rss_media.download') as read:
            self.assertEqual(self.call(f"items/{key}/images/{article['revision']}/{index}").status_code,404)
            read.assert_not_called()
        self.ingest(test_hub.xml('<![CDATA[<p>current</p><img src="next.jpg">]]>'))
        restored=self.call('items/'+key).json
        self.assertTrue(restored['starred'] and restored['read'])
        self.assertEqual(restored['layout']['parts'][0]['text'],'current')

    def test_media_reject_truncated_body(self):
        with patch('feeds.VerifiedConnection') as conn:
            reply=conn.return_value.getresponse.return_value
            reply.status=200
            reply.getheader.return_value='128'
            reply.read.return_value=b'RIFF1234WEBPpartial'
            with self.assertRaises(ValueError):
                rss_media.download('https://img.example.org/pic.webp')
            conn.return_value.close.assert_called_once()

    def test_upgrade_legacy_atom_and_reparse(self):
        old=b"""<feed xmlns="http://www.w3.org/2005/Atom"><entry>
        <title>Example</title><id>tag:example.org,2026:test</id>
        <link rel="alternate" href="http://news.example.org/article/week.html" />
        <content type="html"><![CDATA[<h2>Heading</h2><p>Intro</p><img src="photo.webp">
        <blockquote>Quote</blockquote><pre>a\n  b</pre><a href="../about">About</a>
        <img src="https://img.example.org/two.png"><script>bad()</script>]]></content>
        </entry></feed>"""
        with store.db(True) as c:
            source=c.execute('select * from sources where id=2').fetchone()
            legacy=feeds.parse(old,source['url'])[0]
            legacy.pop('layout')
            legacy.update(url='',image='',fingerprint='before')
            store.ingest(c,source,[legacy])
        key=self.call('items').json['items'][0]['id']
        self.call('items/'+key+'/state','PATCH',dict(read=True,starred=True))
        self.ingest(old)
        self.ingest(old)
        listing=self.call('items').json['items']
        self.assertEqual(len(listing),1)
        self.assertNotIn('layout',listing[0])
        item=self.call('items/'+key).json
        self.assertEqual((item['read'],item['starred'],item['revision']),(True,True,2))
        self.assertEqual(item['url'],'https://news.example.org/article/week.html')
        self.assertEqual(item['layout']['http_original'],'http://news.example.org/article/week.html')
        parts=item['layout']['parts']
        self.assertEqual([p['image'] for p in parts if 'image' in p],[2,6])
        self.assertTrue(parts[0]['heading'] and parts[3]['quote'] and parts[4]['pre'])
        self.assertEqual(parts[4]['text'],'a\n  b')
        self.assertEqual(parts[5]['link'],'https://news.example.org/about')
        self.assertNotIn('bad()',json.dumps(parts))
        self.assertNotIn('src',json.dumps(parts))
        media='items/'+key+'/images/2/2'
        with patch('rss_media.download',return_value=(b'fixture','image/webp')) as read:
            self.assertEqual(self.api.get('/api/v1/'+media).status_code,401)
            for url in [media+'?src=abc',media[:-1]+'0',media.replace('/2/2','/1/2')]:
                self.assertIn(self.call(url).status_code,(400,404))
            read.assert_not_called()
            self.assertEqual(self.call(media).data,b'fixture')
            read.assert_called_once_with('https://news.example.org/article/photo.webp')
            self.call('sources/2','PATCH',dict(enabled=False))
            self.assertEqual(self.call(media).status_code,404)

    def test_no_layout_leak_or_unsafe_schemes(self):
        raw=test_hub.xml('<![CDATA[<p>text <a href="javascript:alert(1)">plain</a></p>'
            '<img src="data:text/html,text"><img src="file:///x">'
            '<img src="https://x@example.org/private"><iframe>hidden</iframe>]]>')
        parsed=feeds.parse(raw,'https://example.org/rss')[0]
        parts=json.loads(parsed['layout'])['parts']
        self.assertFalse(any('src' in p or 'link' in p for p in parts))
        self.assertNotIn('hidden',str(parts))
        self.assertFalse(feeds.parse(raw,feeds.BRIDGE)[0]['layout'])
        self.assertRaises(ValueError,feeds.public_url,'http://example.org/feed')
        self.assertRaises(ValueError,rss_media.mime,b'<svg onload="alert(1)">')
        self.assertEqual(rss_media.mime(b'RIFF1234WEBPexample'),'image/webp')
        with patch('feeds.socket.getaddrinfo',return_value=[(2,1,6,'',('127.0.0.1',443))]):
            with self.assertRaisesRegex(ValueError,'not_public'):
                rss_media.download('https://images.example.org/private')

    def test_stable_fallback_identity(self):
        raw=test_hub.xml('text').replace(b'<guid>a</guid>',b'').replace(b'https://',b'http://')
        row=feeds.parse(raw,'https://example.org/rss')[0]
        self.assertEqual(row['url'],'https://example.org/a')
        self.assertEqual(row['native_id'],feeds.digest('标题\nSat, 12 Dec 2026 10:00:00 GMT'))
        self.assertFalse(feeds.parse(test_hub.xml('simple'), 'https://example.org/rss')[0]['layout'])
