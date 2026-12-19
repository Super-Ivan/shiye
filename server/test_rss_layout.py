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

    def test_short_feed_keeps_history_and_paginates(self):
        def batch(first, count):
            nodes = ''.join(f'<item><guid>item-{n}</guid><title>Issue {n}</title></item>'
                            for n in range(first, first-count, -1))
            return ('<rss><channel>' + nodes + '</channel></rss>').encode()
        self.ingest(batch(4, 4))
        self.assertEqual(len(self.call('items?source=2').json['items']), 4)
        self.ingest(batch(34, 34))
        self.ingest(batch(35, 4))
        first = self.call('items?source=2').json
        second = self.call('items?source=2&cursor=' + first['next']).json
        self.assertEqual((len(first['items']), len(second['items'])), (30, 5))
        self.assertIsNone(second['next'])
        self.assertEqual(len({i['id'] for i in first['items'] + second['items']}), 35)

    def test_atom_xhtml_mixed_content(self):
        raw = b"""<feed xmlns="http://www.w3.org/2005/Atom"><entry>
        <id>tag:example.org,2026:post</id><title>Sample</title>
        <link href="https://example.org/issue/one.html"/>
        <content type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml">intro
        <p>before <strong>bold</strong> after &amp; &lt;safe&gt;</p>
        <script>hidden</script><img src="../photo.jpg" alt="photo"/>
        <a href="more.html">next</a> end<img src="javascript:bad"/></div></content>
        </entry></feed>"""
        self.ingest(raw)
        self.ingest(raw)
        item, = self.call('items').json['items']
        article = self.call('items/' + item['id']).json
        self.assertIn('before bold after & <safe>', article['body'])
        self.assertIn('intro', article['body'])
        self.assertIn('next end', article['body'])
        self.assertNotIn('hidden', article['body'])
        self.assertEqual(article['revision'], 1)
        parts = article['layout']['parts']
        self.assertTrue(any(p.get('b') and p.get('text') == 'bold' for p in parts))
        self.assertIn('https://example.org/issue/more.html', [p.get('link') for p in parts])
        self.assertEqual(len([p for p in parts if 'image' in p]), 1)
        row = feeds.parse(raw, 'https://example.org/rss')[0]
        self.assertEqual(row['image'], 'https://example.org/photo.jpg')
        self.assertNotIn('javascript:', row['layout'])

    def test_atom_empty_xhtml_preserves_summary(self):
        raw = b"""<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>empty</id>
        <title>Sample</title><summary>fallback</summary></entry></feed>"""
        self.ingest(raw)
        for content in (b'', b'<script>hidden</script>', b'<img src="javascript:bad"/>'):
            self.ingest(raw.replace(b'<summary>', b'<content type="xhtml">'
                b'<div xmlns="http://www.w3.org/1999/xhtml">' + content + b'</div></content><summary>'))
            item, = self.call('items').json['items']
            self.assertEqual(self.call('items/' + item['id']).json['body'], 'fallback')
            self.assertEqual(item['revision'], 1)
        image = raw.replace(b'<summary>', b'<content type="xhtml">'
            b'<div xmlns="http://www.w3.org/1999/xhtml"><img src="photo.jpg"/></div></content><summary>')
        row = feeds.parse(image, 'https://example.org/feed')[0]
        self.assertEqual(row['image'], 'https://example.org/photo.jpg')
        self.assertIn('photo.jpg', row['layout'])

    def test_atom_xhtml_summary_text_fallback(self):
        raw = b"""<feed xmlns="http://www.w3.org/2005/Atom"><entry>
        <title>Plain</title><summary type="xhtml">
        <div xmlns="http://www.w3.org/1999/xhtml">one <span>two</span> three</div>
        </summary></entry></feed>"""
        for source in ('https://example.org/feed', ''):
            row = feeds.parse(raw, source)[0]
            self.assertEqual(row['body'], 'one two three')
            self.assertFalse(row['image'])
            self.assertNotIn('src', row['layout'])
        plain = raw.replace(b'<span>two</span>', b'two')
        self.assertEqual(feeds.parse(plain, '')[0]['body'], 'one two three')

    def test_no_guid_http_to_https_preserves_identity(self):
        https = test_hub.xml('text').replace(b'<guid>a</guid>', b'')
        http = https.replace(b'https://', b'http://')

        self.assertNotEqual(http, https)
        self.assertNotIn(b'<guid>', http)

        # 首次拉取旧 HTTP 文章。
        self.ingest(http)
        items = self.call('items').json['items']
        self.assertEqual(len(items), 1)
        key = items[0]['id']

        # 建立必须保留的用户状态。
        self.call(
            'items/' + key + '/state',
            'PATCH',
            dict(read=True, starred=True),
        )

        def assert_original(revision):
            items = self.call('items').json['items']
            self.assertEqual(len(items), 1)
            self.assertEqual(items[0]['id'], key)
            self.assertTrue(items[0]['read'])
            self.assertTrue(items[0]['starred'])
            self.assertEqual(items[0]['revision'], revision)

        assert_original(1)
        self.assertIn('http_original', self.call('items/' + key).json['layout'])

        # 同一文章升级 HTTPS。
        self.ingest(https)
        assert_original(2)
        self.assertNotIn('layout', self.call('items/' + key).json)

        # 重复拉取不得产生新身份或丢失状态。
        self.ingest(https)
        assert_original(2)
        changed = https.replace(b'text', b'edited')
        self.ingest(changed)
        self.ingest(changed)
        assert_original(3)
        self.assertEqual(self.call('items/' + key).json['body'], 'edited')

    def test_no_guid_distinct_links_stay_separate(self):
        first = test_hub.xml('text').replace(b'<guid>a</guid>', b'')

        # 保持标题和正文相同，只改变文章链接。
        second = first.replace(b'/a</link>', b'/different-article</link>')
        self.assertNotEqual(first, second)

        self.ingest(first)
        items = self.call('items').json['items']
        self.assertEqual(len(items), 1)
        key = items[0]['id']

        self.call(
            'items/' + key + '/state',
            'PATCH',
            dict(read=True, starred=True),
        )

        self.ingest(second)
        items = self.call('items').json['items']
        self.assertEqual(len(items), 2)

        by_id = {item['id']: item for item in items}
        self.assertEqual(len(by_id), 2)
        self.assertIn(key, by_id)
        self.assertTrue(by_id[key]['read'])
        self.assertTrue(by_id[key]['starred'])

        other = next(item for item in items if item['id'] != key)
        self.assertFalse(other['read'])
        self.assertFalse(other['starred'])

        # 两篇文章各自重复拉取，身份集合保持稳定。
        self.ingest(first)
        self.ingest(second)
        items = self.call('items').json['items']
        self.assertEqual(len(items), 2)
        self.assertEqual(
            {item['id'] for item in items},
            set(by_id),
        )

    def test_no_guid_upgrade_checks_link_source_and_guid(self):
        https = test_hub.xml('text').replace(b'<guid>a</guid>', b'')
        self.ingest(https.replace(b'https://', b'http://'))
        key = self.call('items').json['items'][0]['id']
        self.call('items/' + key + '/state', 'PATCH', dict(read=True, starred=True))
        for _ in range(2):
            self.ingest(https.replace(b'/a</link>', b'/b</link>'))
            self.ingest(https, sid=3)
            self.ingest(test_hub.xml('explicit', guid='independent'))
        items = self.call('items').json['items']
        self.assertEqual(len(items), 4)
        for item in items:
            self.assertEqual((item['read'], item['starred']), (item['id'] == key,) * 2)
            self.assertEqual(item['revision'], 1)

    def test_no_guid_ambiguous_history_preserves_both(self):
        https = test_hub.xml('text').replace(b'<guid>a</guid>', b'')
        http = https.replace(b'https://', b'http://')
        self.ingest(http)
        key = self.call('items').json['items'][0]['id']
        self.call('items/' + key + '/state', 'PATCH', dict(read=True, starred=True))
        # 同一地址已有两个旧回退键，只有其中一个时间与新输入相符。
        self.ingest(http.replace(b'10:00:00', b'09:00:00'))
        before = {i['id']: i for i in self.call('items').json['items']}
        self.assertEqual(len(before), 2)
        self.ingest(https)
        self.ingest(https)
        after = {i['id']: i for i in self.call('items').json['items']}
        self.assertEqual(len(after), 3)
        for old in before:
            self.assertEqual(after.pop(old), before[old])
        new = next(iter(after.values()))
        self.assertEqual((new['read'], new['starred'], new['revision']), (False, False, 1))

    def test_no_guid_conflicting_batch_does_not_claim_history(self):
        https = test_hub.xml('text').replace(b'<guid>a</guid>', b'')
        self.ingest(https.replace(b'https://', b'http://'))
        old = self.call('items').json['items'][0]['id']
        self.call('items/' + old + '/state', 'PATCH', dict(read=True, starred=True))
        other = https.replace(b'10:00:00', b'09:00:00').replace(b'text', b'other')
        for first, second in ((https, other), (other, https)):
            self.ingest(first.split(b'</channel>')[0] + second.split(b'<channel>')[1])
            items = self.call('items').json['items']
            self.assertEqual(len(items), 2)
            self.assertEqual([i['id'] for i in items if i['starred'] or i['read']], [old])
            self.assertEqual(self.call('items/' + old).json['revision'], 1)

    def test_no_guid_existing_https_key_wins(self):
        https = test_hub.xml('text').replace(b'<guid>a</guid>', b'')
        self.ingest(https.replace(b'https://', b'http://'))
        old = self.call('items').json['items'][0]['id']
        self.call('items/' + old + '/state', 'PATCH', dict(read=True, starred=True))
        # 模拟旧写入器没有换链提示，已经另外写入 HTTPS 记录。
        with store.db(True) as c:
            source = c.execute('SELECT * FROM sources WHERE id=2').fetchone()
            row = feeds.parse(https, source['url'])[0]
            row.pop('fallback_id', None)
            store.ingest(c, source, [row])
        items = self.call('items').json['items']
        self.assertEqual(len(items), 2)
        current = next(i['id'] for i in items if i['id'] != old)
        self.ingest(https.replace(b'text', b'edited'))
        self.ingest(https.replace(b'text', b'edited'))
        items = {i['id']: i for i in self.call('items').json['items']}
        self.assertEqual(set(items), {old, current})
        self.assertEqual(items[old]['revision'], 1)
        self.assertTrue(items[old]['starred'] and items[old]['read'])
        self.assertEqual(items[current]['revision'], 2)
        self.assertFalse(items[current]['starred'] or items[current]['read'])

    def test_no_guid_changed_source_has_separate_identity(self):
        https = test_hub.xml('text').replace(b'<guid>a</guid>', b'')
        http = https.replace(b'https://', b'http://')
        self.ingest(http)
        old = self.call('items').json['items'][0]['id']
        self.call('items/' + old + '/state', 'PATCH', dict(read=True, starred=True))
        with patch('feeds.download', return_value=http):
            data = dict(name='Other', label='', kind='rss', url='https://other.example.org/rss', version=0)
            self.assertEqual(self.call('sources/2/edit', 'POST', data).status_code, 200)
        current = next(i['id'] for i in self.call('items').json['items'] if i['id'] != old)
        self.ingest(https)
        items = {i['id']: i for i in self.call('items').json['items']}
        self.assertEqual(set(items), {old, current})
        self.assertTrue(items[old]['read'] and items[old]['starred'])
        self.assertFalse(items[current]['read'] or items[current]['starred'])
        self.assertEqual((items[old]['revision'], items[current]['revision']), (1, 2))

    def test_no_guid_same_time_http_links_do_not_collide(self):
        a = test_hub.xml('text').replace(b'<guid>a</guid>', b'').replace(b'https://', b'http://')
        b = a.replace(b'/a</link>', b'/b</link>')
        both = a.split(b'</channel>')[0] + b.split(b'<channel>')[1]
        self.ingest(both)
        keys = {i['url']: i['id'] for i in self.call('items').json['items']}
        self.assertEqual(len(keys), 2)
        self.ingest(b)
        self.ingest(a)
        self.ingest(both.replace(b'http://', b'https://'))
        items = self.call('items').json['items']
        self.assertEqual(len(items), 2)
        self.assertEqual({i['url']: i['id'] for i in items}, keys)
        self.assertEqual([i['revision'] for i in items], [2, 2])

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
