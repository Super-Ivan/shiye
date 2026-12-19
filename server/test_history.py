"""仅虚构同站分页与临时库。"""
import unittest
from unittest.mock import patch
import test_hub
import feeds
import hub
import store


def feed(content='old', guid='old', link=''):
    raw = test_hub.xml(content, guid)
    if link:
        raw = raw.replace(b'<channel>', b'<channel>' + (
            '<atom:link xmlns:atom="http://www.w3.org/2005/Atom" rel="next" href="'+link+'"/>').encode())
    return raw


class Archive(unittest.TestCase):
    call = test_hub.Contract.call
    ingest = test_hub.Contract.ingest

    def setUp(self):
        test_hub.Contract.setUp(self)
        (store.DATA/'admin').write_text('temporary')
        session = self.api.post('/admin/login', json={'password':'temporary'}).json['session']
        self.auth = {'Authorization':'Admin '+session}
        with store.db(True) as c:
            c.execute("UPDATE sources SET url='https://example.org/feed' WHERE id=2")
        self.enterContext(patch.object(hub, 'history_pages', {}))
        self.enterContext(patch.object(hub, 'manual', 0))

    def fetch(self, cursor='', sid=2):
        return self.api.post('/admin/history', json=dict(source=sid, cursor=cursor), headers=self.auth)

    def test_wordpress_repeat_stops_without_inserting_home(self):
        from test_wordpress import BASE, rss
        with store.db(True) as c:
            c.execute('UPDATE sources SET url=? WHERE id=2',(BASE,))
        with patch('feeds.download',side_effect=[rss(),rss(BASE+'?paged=2')]):
            cursor=self.fetch().json['cursor']
            self.assertTrue(cursor)
            result=self.fetch(cursor).json
            self.assertEqual((result['added'],result['cursor']),(0,''))
        self.assertEqual(self.call('items').json['items'],[])

    def test_history_end_is_not_a_transient_failure(self):
        for last in (ValueError('http_404'), b'<rss><channel/></rss>'):
            hub.manual=0
            with patch('feeds.download',side_effect=[feed(link='/page-2'),last]):
                result=self.fetch(self.fetch().json['cursor'])
                self.assertEqual(result.status_code,200)
                self.assertEqual((result.json['added'],result.json['cursor']),(0,''))

    def test_broken_items_are_not_the_end_of_history(self):
        broken=b'<rss><channel><item><guid>lost</guid></item></channel></rss>'
        with patch('feeds.download',side_effect=[feed(link='/page-2'),broken]):
            self.assertEqual(self.fetch(self.fetch().json['cursor']).status_code,422)

    def test_wordpress_next_and_gone(self):
        from test_wordpress import BASE, rss
        with store.db(True) as c:
            c.execute('UPDATE sources SET url=? WHERE id=2',(BASE,))
        second=rss(BASE+'?paged=2').replace(b'<guid>post',b'<guid>older')
        with patch('feeds.download',side_effect=[rss(),second,ValueError('http_410')]) as get:
            first=self.fetch().json
            second=self.fetch(first['cursor']).json
            self.assertEqual(second['added'],1)
            self.assertEqual(self.fetch(second['cursor']).json['cursor'],'')
            self.assertEqual(get.call_args.args[0],BASE+'?paged=3')
        item,=self.call('items').json['items']
        self.assertEqual(item['native_id'],'older')

    def test_same_site_chain_preserves_article_and_state(self):
        self.ingest(feed('current','a'))
        item, = self.call('items').json['items']
        key = item['id']
        self.call('items/'+key+'/state', 'PATCH', dict(read=True,starred=True))
        original = self.call('items/'+key).json
        with store.db() as c:
            before = c.execute('SELECT * FROM sources WHERE id=2').fetchone()
        pages = [feed('latest','a','pages/2'),feed('obsolete','a','3'),feed(link='/feed')]
        with patch('feeds.download', side_effect=pages) as get:
            start = self.fetch().json
            self.assertNotIn('pages',str(start))
            self.assertEqual(start['added'],0)
            second = self.fetch(start['cursor']).json
            self.assertEqual(second['added'],0)
            self.assertEqual(self.fetch(start['cursor']).status_code,409)
            end = self.fetch(second['cursor']).json
            self.assertEqual((end['added'],end['cursor']),(1,''))
            self.assertEqual([r.args[0] for r in get.call_args_list],
                ['https://example.org/feed','https://example.org/pages/2','https://example.org/pages/3'])
            self.assertTrue(all(r.kwargs['redirects']==0 for r in get.call_args_list))
        self.assertEqual(self.call('items/'+key).json, original)
        self.assertEqual(len(self.call('items').json['items']),2)
        with store.db() as c:
            self.assertEqual(before,c.execute('SELECT * FROM sources WHERE id=2').fetchone())

    def test_archive_link_boundary(self):
        base = 'https://example.org/feed'
        atom = b'<feed xmlns="http://www.w3.org/2005/Atom"><link rel="next" href="/next"/><link rel="prev-archive" href="/old"/></feed>'
        self.assertEqual(feeds.archive_link(atom,base),'https://example.org/old')
        for bad in ('//elsewhere.example.net/2','http://example.org','https://user@example.org/','https://example.org:8443/'):
            self.assertFalse(feeds.archive_link(feed(link=bad),base))
        nested = b'<feed xmlns="http://www.w3.org/2005/Atom"><entry><link rel="next" href="/entry"/></entry></feed>'
        self.assertFalse(feeds.archive_link(nested,base))

    def test_access_and_stale_source(self):
        with patch('feeds.download',return_value=feed(link='older')) as get:
            self.assertEqual(self.api.post('/admin/history',json={'source':2},headers=self.headers).status_code,401)
            self.assertEqual(self.fetch(sid=1).status_code,400)
            self.assertEqual(self.fetch('https://example.org/forged').status_code,409)
            get.assert_not_called()
            cursor = self.fetch().json['cursor']
            with store.db(True) as c:
                c.execute("UPDATE sources SET url='https://other.example.org' WHERE id=2")
            self.assertEqual(self.fetch(cursor).status_code,409)
            self.assertEqual(get.call_count,1)

    def test_history_failure_does_not_disable_regular_refresh(self):
        with patch('feeds.download',side_effect=[feed(link='older'), TimeoutError()]):
            cursor = self.fetch().json['cursor']
            self.assertEqual(self.fetch(cursor).status_code,422)
        with store.db() as c:
            self.assertEqual(c.execute('SELECT failures FROM sources WHERE id=2').fetchone()[0],0)

    def test_reverse_http_history_not_duplicated(self):
        https = feed().replace(b'<guid>old</guid>',b'')
        self.ingest(https)
        before = self.call('items').json
        with patch('feeds.download',side_effect=[feed(link='older'),https.replace(b'https://',b'http://')]):
            self.assertEqual(self.fetch(self.fetch().json['cursor']).json['added'],0)
        self.assertEqual(before,self.call('items').json)

    def test_no_archive_and_budget(self):
        with patch('feeds.download',return_value=feed()):
            self.assertEqual(self.fetch().json,dict(added=0,cursor='',limit=False))
        hub.manual=0
        with patch('feeds.download',side_effect=[feed(link='2'),feed(link='3')]), patch('feeds.LIMIT',100):
            cursor=self.fetch().json['cursor']
            self.assertTrue(cursor)
            self.assertEqual(self.fetch(cursor).json,dict(added=0,cursor='',limit=True,skipped=True))
        self.assertEqual(self.call('items').json['items'],[])

    def test_expiry_and_disable_during_download(self):
        with patch('feeds.download',return_value=feed(link='2')):
            cursor=self.fetch().json['cursor']
            with patch('hub.now',return_value=hub.now()+601):
                self.assertEqual(self.fetch(cursor).status_code,409)
            hub.manual=0
            cursor=self.fetch().json['cursor']
        def disable(*args,**kwargs):
            with store.db(True) as c:
                c.execute('UPDATE sources SET enabled=0 WHERE id=2')
            return feed()
        with patch('feeds.download',side_effect=disable):
            self.assertEqual(self.fetch(cursor).status_code,409)
        with store.db() as c:
            self.assertEqual(c.execute('SELECT count(*) FROM items').fetchone()[0],0)

    def test_repeated_history_atom_relative_page(self):
        entry = b"""<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>tag:example.org,2026:1</id>
            <title>Sample</title><link href="post.html"/><content type="xhtml">
            <div xmlns="http://www.w3.org/1999/xhtml"><p>one</p><img src="photo.jpg"/></div>
            </content></entry></feed>"""
        for expected in (1,0):
            hub.manual=0
            with patch('feeds.download',side_effect=[feed(link='older/1'),entry]):
                self.assertEqual(self.fetch(self.fetch().json['cursor']).json['added'],expected)
        item,=self.call('items').json['items']
        self.assertEqual((item['revision'],item['url']),(1,'https://example.org/older/post.html'))
        self.assertEqual(item['image'],'https://example.org/older/photo.jpg')

    def test_no_redirect(self):
        with patch('feeds.VerifiedConnection') as conn:
            conn.return_value.getresponse.return_value.status=302
            self.assertEqual(self.fetch().status_code,422)
            self.assertEqual(conn.call_count,1)

    def test_revocation_during_download(self):
        with patch('feeds.download',return_value=feed(link='2')):
            cursor=self.fetch().json['cursor']
        def logout(*args,**kwargs):
            self.assertEqual(self.api.post('/admin/logout',headers=self.auth).status_code,200)
            return feed()
        with patch('feeds.download',side_effect=logout):
            self.assertEqual(self.fetch(cursor).status_code,401)
        self.assertEqual(self.call('items').json['items'],[])

    def test_busy_retry_and_undated_history(self):
        self.ingest(feed(guid='current'))
        undated=feed().replace(b'<pubDate>',b'<unused>').replace(b'</pubDate>',b'</unused>')
        with patch('feeds.download',side_effect=[feed(link='older'),TimeoutError(),undated]):
            cursor=self.fetch().json['cursor']
            with hub.history_slot:
                self.assertEqual(self.fetch(cursor).status_code,429)
            self.assertEqual(self.fetch(cursor).status_code,422)
            with patch('hub.now',return_value=hub.now()+31):
                self.assertEqual(self.fetch(cursor).json['added'],1)
        items=self.call('items').json['items']
        self.assertEqual([i['native_id'] for i in items],['current','old'])
        self.assertEqual(items[-1]['published'],0)
