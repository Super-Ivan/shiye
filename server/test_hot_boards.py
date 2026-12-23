import os
import tempfile
import unittest
from collections import OrderedDict
from pathlib import Path
from unittest.mock import patch

import accounts
import feeds
import hot_boards
import store
import test_hub
import test_quota
import quota


class NewBoards(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (root / 'members').mkdir()
        self.enterContext(patch.dict(os.environ, HUB_ACCOUNTS_DIR=str(root / 'members'), HUB_PRIMARY_USER=''))
        self.enterContext(patch.object(store, 'DATA', root / 'main'))
        self.enterContext(store.use('admin'))
        store.init()

    def assert_defaults(self, c):
        enabled = [b['key'] for b in hot_boards.handle(c, {})['boards'] if b['enabled']]
        self.assertEqual(enabled, ['weibo', 'zhihu', 'baidu', 'bilibili'])

    def test_primary_keeps_ids_and_never_reselects(self):
        with store.db(True) as c:
            self.assert_defaults(c)
            urls = [r[0] for r in c.execute('SELECT url FROM sources ORDER BY id')]
            self.assertEqual(urls[:len(feeds.DEFAULTS)], [url for _, url, _ in feeds.DEFAULTS])
            hot_boards.handle(c, dict(key='baidu', enabled=False))
            before = hot_boards.handle(c, {})
        store.init()
        with store.db(True) as c:
            self.assertEqual(hot_boards.handle(c, {}), before)
            c.execute('DELETE FROM sources')
        store.init()
        with store.db() as c:
            self.assertIsNone(c.execute('SELECT 1 FROM sources').fetchone())

    def test_member_schedule_quota_and_repeat_login(self):
        credentials = dict(username='reader', password='board-fixture')
        self.assertIsNone(accounts.create('reader', credentials['password']))
        with store.use('reader'), patch.object(test_hub.hub, 'refresh') as refresh:
            test_hub.hub.run(False)
            self.assertCountEqual([hot_boards.ROUTES[call.args[0]['url']] for call in refresh.call_args_list],
                                  ['weibo', 'zhihu', 'baidu', 'bilibili'])
            with store.db(True) as c:
                self.assert_defaults(c)
                usage = quota.info(c)
                self.assertEqual((usage['total_sources'], usage['used']['sources'], usage['used']['fetches']),
                                 (4, 4, 0))
                hot_boards.handle(c, dict(keys=[], version=hot_boards.handle(c, {})['version']))
            store.init()
        for _ in range(2):
            api = test_hub.hub.app.test_client()
            login = api.post('/api/v1/login', json=credentials, base_url='https://localhost')
            self.assertEqual(login.status_code, 200)
            headers = {'Authorization': 'Bearer ' + login.json['token']}
            self.assertEqual(api.get('/api/v1/items?filter=hot', headers=headers).json['boards'], [])

    def test_unread_excludes_boards_before_paging_and_keeps_favorites(self):
        with store.db(True) as c:
            for source in c.execute("SELECT * FROM sources WHERE category='hot' OR id IN (1,2) ORDER BY id"):
                store.ingest(c, source, feeds.parse(test_hub.xml(), source['url']))
            board = store.query(c, dict(filter='hot'))['items'][0]
            c.execute('INSERT INTO state(id,starred) VALUES(?,1)', (board['id'],))
            first = store.query(c, dict(filter='unread', limit=1))
            second = store.query(c, dict(filter='unread', cursor=first['next'], limit=1))
            self.assertEqual([i['source'] for i in first['items'] + second['items']], [2, 1])
            self.assertIsNone(second['next'])
            self.assertEqual(store.query(c, dict(filter='unread', source=board['source'], q='标题'),
                                         allowed=[board['source']])['items'], [])
            self.assertEqual(store.query(c, dict(filter='starred'))['items'][0]['id'], board['id'])


class Boards(unittest.TestCase):
    def setUp(self):
        root = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(patch.object(store, 'DATA', Path(root)))
        self.enterContext(store.use('admin'))
        with patch.object(store, 'DEFAULTS', feeds.DEFAULTS):  # 0.36 主库仅启用微博
            store.init()

    def handle(self, **data):
        with store.db(True) as c:
            return hot_boards.handle(c, data)

    def test_visible_boards_on_empty_and_scoped_pages(self):
        self.handle(key='zhihu',enabled=True)
        with store.db() as c:
            all_boards=store.query(c,dict(filter='hot'))['boards']
            self.assertEqual(len(all_boards),2)
            one=all_boards[-1]
            args=dict(filter='hot',source=str(one['id']))
            self.assertEqual(store.query(c,args,allowed=[one['id']])['boards'],[one])
            self.assertEqual(store.query(c,args,allowed=[])['boards'],[])
            self.assertNotIn('boards',store.query(c,dict(filter='following')))
        self.handle(key='zhihu',enabled=False)
        with store.db() as c:
            self.assertEqual(store.query(c,args)['boards'],all_boards[:1])

    def test_overview_fits_five_per_board(self):
        for key in hot_boards.BOARDS:
            self.handle(key=key,enabled=True)
        with store.db(True) as c:
            for source in c.execute("SELECT * FROM sources WHERE category='hot' AND enabled").fetchall():
                rows = feeds.parse(test_hub.xml().replace(b'https://example.org/a',b'https://www.coolapk.com/feed/1'),source['url'])
                store.ingest(c,source,[dict(rows[0],native_id=str(i)) for i in range(6)])
            result = store.query(c,dict(filter='hot'))
            self.assertEqual(len(result['items']),5*len(hot_boards.BOARDS))
            self.assertTrue(result['next'])
            self.assertEqual(len(store.query(c,dict(filter='hot',limit=4))['items']),4)

    def test_only_explicit_catalog_and_native_order(self):
        self.assertFalse(feeds.permitted_route('route:zhihu/hot?sorted=false'))
        self.assertFalse(feeds.permitted_route('route:zhihu/hot/other'))
        with patch('feeds.http.client.HTTPConnection') as connect:
            response = connect.return_value.getresponse.return_value
            response.status = 200
            response.read.return_value = b'rss'
            for route in hot_boards.ROUTES:
                self.assertTrue(feeds.permitted_route(route))
                feeds.download(route)
                self.assertEqual(connect.return_value.request.call_args.args,
                                 ('GET', '/' + route[6:] + '?sorted=false'))

    def test_normalize_preserves_order_and_valid_summary(self):
        row = dict(url='https://www.zhihu.com/question/1', title='问题', body=' 问 题 ',
                   native_id='a', published=1, image='https://example.org/pic', layout='old')
        second = dict(row, native_id='b', url='https://www.zhihu.com/question/2',
                      body='有效摘要', published=10)
        bad = dict(row, url='https://www.zhihu.com.example.org/question/1')
        rows = hot_boards.normalize('route:zhihu/hot', [row, bad, second, row])
        self.assertEqual([r['native_id'] for r in rows], ['a', 'b'])
        self.assertEqual([r['body'] for r in rows], ['', '有效摘要'])
        self.assertTrue(all(not r['image'] for r in rows))
        self.assertEqual([r['layout'] for r in rows], ['', 'old'])
        with self.assertRaisesRegex(ValueError, 'empty_feed'):
            hot_boards.normalize('route:zhihu/hot', [bad])

    def test_batch_reuses_disabled_and_preserves_backoff(self):
        start = self.handle()
        self.assertEqual([b['key'] for b in start['boards'] if b['enabled']], ['weibo'])
        sid = self.handle(key='zhihu', enabled=True)['added'][0]
        self.assertEqual(self.handle(key='zhihu', enabled=True)['added'], [])
        self.assertEqual(self.handle(keys=[], version=start['version'])[1], 412)
        with store.db(True) as c:
            c.execute('UPDATE sources SET failures=1,due=1234567890 WHERE id=?', (sid,))
        disabled = self.handle(keys=[], version=self.handle()['version'])
        self.assertFalse(any(b['enabled'] for b in disabled['boards']))
        result = self.handle(keys=['zhihu','baidu'], version=disabled['version'])
        self.assertIn(sid, result['added'])
        self.assertEqual(len(result['added']), 2)
        with store.db() as c:
            self.assertEqual(c.execute('SELECT due FROM sources WHERE id=?', (sid,)).fetchone()[0], 1234567890)

    def test_malformed_input_does_not_change_selection(self):
        start = self.handle()
        for data in [dict(key='zhihu', enabled=1), dict(key='zhihu', enabled=True, url='route:x'),
                     dict(key='route:zhihu/hot', enabled=True), dict(keys=['baidu']),
                     dict(keys=['baidu','baidu'], version=start['version'])]:
            with self.assertRaises(ValueError):
                self.handle(**data)
        self.assertEqual(self.handle(), start)

    def test_capacity_checked_before_disabling_previous_boards(self):
        with store.db(True) as c:
            size = c.execute('SELECT count(*) FROM sources').fetchone()[0]
            c.executemany("INSERT INTO sources(name,url,category) VALUES('fixture',?,'subscription')",
                          [(f'https://example.org/{i}',) for i in range(99-size)])
        start = self.handle()
        self.assertEqual(self.handle(keys=['zhihu','baidu'], version=start['version'])[1], 409)
        self.assertEqual(self.handle(), start)

    def test_interleaved_paging_and_reordering_keep_item_identity(self):
        self.handle(key='zhihu', enabled=True)
        with store.db(True) as c:
            boards = c.execute("SELECT * FROM sources WHERE category='hot' ORDER BY id").fetchall()
            def load(board, reverse=False):
                host = hot_boards.HOSTS[hot_boards.ROUTES[board['url']]]
                items = ''.join(f'<item><title>T{i}</title><link>https://{host}/{i}</link>'
                                f'<description>{body}</description></item>'
                                for i, body in ((1, 'T1'), (2, 'details')))
                rows = feeds.parse(f'<rss><channel>{items}</channel></rss>'.encode(), board['url'])
                if reverse:
                    rows.reverse()
                store.ingest(c, board, hot_boards.normalize(board['url'], rows))
            for board in boards:
                load(board)
            first = store.query(c, {'filter':'hot', 'limit':1})
            second = store.query(c, {'filter':'hot', 'cursor':first['next']})
            all_items = first['items'] + second['items']
            self.assertEqual([item['rank'] for item in all_items], [1, 1, 2, 2])
            self.assertEqual([item['has_body'] for item in all_items], [False, False, True, True])
            self.assertEqual(len({item['source'] for item in all_items[:2]}), 2)
            key = all_items[0]['id']
            c.execute('INSERT INTO state(id,read) VALUES(?,1)', (key,))
            for board in boards:
                load(board, reverse=True)
            after = store.query(c, {'filter':'hot'})['items']
            self.assertEqual([item['title'] for item in after], ['T2', 'T2', 'T1', 'T1'])
            self.assertEqual([item['id'] for item in after if item['read']], [key])


class BoardQuota(unittest.TestCase):
    setUp = test_quota.Quota.setUp

    def test_member_toggle_cannot_bypass_source_limit(self):
        with store.db(True) as c:
            c.execute('CREATE TABLE profile(username TEXT, enabled INTEGER)')
            c.execute('INSERT INTO profile VALUES(?,1)', (store.space.get(),))
            quota.set_limits(c, {'sources':1})
            sid = hot_boards.handle(c, dict(key='weibo', enabled=True))['added'][0]
            hot_boards.handle(c, dict(key='weibo', enabled=False))
            hot_boards.handle(c, dict(key='zhihu', enabled=True))
        with self.assertRaises(quota.Exceeded), store.db(True) as c:
            hot_boards.handle(c, dict(key='weibo', enabled=True))
        with test_hub.hub.app.test_request_context(json={'enabled':True}), self.assertRaises(quota.Exceeded):
            test_hub.hub.toggle(sid)
        with store.db() as c:
            self.assertEqual(c.execute('SELECT enabled FROM sources WHERE id=?', (sid,)).fetchone()[0], 0)
            self.assertEqual(quota.info(c)['used']['sources'], 1)


class BoardEndpoint(unittest.TestCase):
    call = test_hub.Contract.call

    def setUp(self):
        self.enterContext(patch.object(store, 'DATA', store.DATA))
        test_hub.Contract.setUp(self)

    def test_authenticated_selection_and_failed_refresh(self):
        self.assertEqual(self.api.post('/api/v1/hot-boards', json={}).status_code, 401)
        start = self.call('hot-boards', 'POST', {}).json
        self.assertEqual(self.call('hot-boards', 'POST', {'url':'route:zhihu/hot'}).status_code, 400)
        data = {'keys':['zhihu'], 'version':start['version']}
        saved = self.call('hot-boards', 'POST', data)
        self.assertEqual(saved.status_code, 200)
        self.assertEqual(self.call('hot-boards', 'POST', data).status_code, 412)
        sid = saved.json['added'][0]
        with store.db() as c:
            source = c.execute('SELECT * FROM sources WHERE id=?', (sid,)).fetchone()
        valid = test_hub.xml('<![CDATA[详情 <a href="/question/456">关联问题</a><img src="/pic"/>]]>')
        valid = valid.replace(b'example.org/a', b'www.zhihu.com/question/123')
        control = test_hub.hub.fetch_control
        with patch.object(feeds, 'download', side_effect=[valid, test_hub.xml()]), \
             patch.object(control, '_cache', OrderedDict()), patch.object(control, 'retry'):
            test_hub.hub.refresh(source)
            control._cache.clear()
            test_hub.hub.refresh(source)
        items = self.call('items?filter=hot').json['items']
        self.assertEqual([item['url'] for item in items], ['https://www.zhihu.com/question/123'])
        detail = self.call('items/'+items[0]['id']).json
        parts = detail['layout']['parts']
        self.assertEqual([part['link'] for part in parts if 'link' in part], ['https://www.zhihu.com/question/456'])
        self.assertFalse(any('src' in part or 'image' in part for part in parts))
        with store.db() as c:
            self.assertEqual(c.execute('SELECT failures FROM sources WHERE id=?', (sid,)).fetchone()[0], 1)
