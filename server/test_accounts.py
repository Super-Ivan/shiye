"""个人空间接口回归。旧家庭库、成员库与浏览器授权全部使用临时目录。"""
import os
import secrets
import tempfile
import unittest
from unittest.mock import patch

import test_hub
from test_hub import hub, store

BASE = 'https://localhost'
MEMBER = dict(username='alice', password=secrets.token_urlsafe(16))
ACCOUNTS = '/admin/accounts'
LOGIN = '/api/v1/login'
SESSION = '/api/v1/session'


class Accounts(unittest.TestCase):
    def setUp(self):
        # 先取得旧版家庭配对令牌，再启用独立账号目录。
        self.enterContext(patch.dict(os.environ, HUB_ACCOUNTS_DIR='', HUB_BROWSER_DIR=''))
        self.enterContext(patch.object(hub, 'attempts', {}))
        self.enterContext(patch.object(hub, 'pair_attempts', {}, create=True))
        self.enterContext(patch.object(hub, 'admins', {}))
        self.enterContext(patch.object(store, 'DATA', store.DATA))
        test_hub.Contract.setUp(self)
        (store.DATA / 'admin').write_text('owner-fixture', encoding='utf8')
        os.environ['HUB_ACCOUNTS_DIR'] = self.enterContext(tempfile.TemporaryDirectory())
        self.owner = self.web(dict(password='owner-fixture'))
        # 复用本组的隔离与配额合同基于 0.36 空成员库，保留其固定来源编号。
        self.enterContext(patch('hot_boards.DEFAULT_SOURCES', ()))
        self.request(ACCOUNTS, self.owner, MEMBER)

    def request(self, path, headers=None, body=None, *, method=None, status=200, base=BASE):
        response = self.api.open(path, method=method or ('GET' if body is None else 'POST'),
                                 headers=headers, json=body, base_url=base)
        self.assertEqual(response.status_code, status, path)
        return response.json if response.is_json else response.data

    def web(self, credentials=MEMBER):
        data = self.request('/admin/login', body=credentials)
        name = credentials.get('username', 'admin')
        self.assertEqual(data['account'], name)
        self.assertIs(data['owner'], name == 'admin')
        self.assertIs(data['accounts_enabled'], True)
        return {'Authorization': 'Admin ' + data['session']}

    def device(self, credentials=MEMBER):
        data = self.request(LOGIN, body=credentials)
        self.assertEqual(data['account'], credentials['username'])
        return {'Authorization': 'Bearer ' + data['token']}

    def test_unavailable_neighbour_and_first_subscription(self):
        reader=self.device()
        route='/api/v1/items?filter=following'
        def overview():
            return self.request(route,reader)['onboarding']
        self.assertEqual(overview(),dict(sources=0,enabled=0,pending=0,failed=0,discovery=True))
        self.assertNotIn('onboarding',self.request(route+'&q=test',reader))
        self.assertNotIn('onboarding',self.request('/api/v1/items?filter=starred',reader))
        with store.use('alice'),store.db(True) as c:
            c.execute("INSERT INTO sources(name,url,category,error) VALUES('Topic','https://example.org/rss','subscription','pending')")
        self.assertEqual(overview()['pending'],1)
        with store.use('alice'),store.db(True) as c:
            c.execute("UPDATE sources SET failures=1,error='timeout'")
        self.assertEqual(overview()['failed'],1)
        broken=store.member_path('aaa')
        broken.write_bytes(b'not a database')
        hub.identity_index.invalidate()
        self.assertEqual(overview()['failed'],1)
        data=self.request(ACCOUNTS,self.owner)
        self.assertTrue(any(row.get('unavailable') for row in data['accounts']))
        self.assertNotIn('not a database',repr(data))

    def test_login_and_permissions(self):
        member = self.web()
        phone = self.device()
        self.assertEqual(self.request(SESSION, self.headers)['account'], 'admin')
        self.assertEqual(self.request(SESSION, phone)['account'], 'alice')
        self.assertTrue(self.request('/api/v1/sources', self.headers)['sources'])
        for auth in (member, phone):
            self.assertEqual(self.request('/api/v1/sources', auth)['sources'], [])
        self.request(LOGIN, body=MEMBER, base='http://localhost', status=403)
        for invalid in (dict(MEMBER, password='owner-fixture'), dict(MEMBER, username='unknown')):
            self.request(LOGIN, body=invalid, status=401)
            self.request('/admin/login', body=invalid, status=401)
        for path, body in ((ACCOUNTS, None), (ACCOUNTS, dict(MEMBER, username='bob')),
                           (ACCOUNTS + '/alice', dict(enabled=False)),
                           ('/admin/notes/preview', {}), ('/admin/notes/apply', {}),
                           ('/admin/notes/entry/withdraw', {})):
            self.request(path, member, body, status=403)
        self.request('/admin/devices', phone, status=401)
        accounts = self.request(ACCOUNTS, self.owner)['accounts']
        self.assertEqual(accounts, [dict(username='alice', enabled=True)])
        self.request(LOGIN, body=dict(MEMBER, account='admin'), status=400)
        self.request(SESSION + '?account=admin', {'X-Account': 'admin'}, status=401)

    def test_member_browser_resume_and_revocation(self):
        path = '/admin/remember'
        headers = {'Origin': BASE}
        data = self.request(path + '/login', headers, dict(MEMBER, remember=True))
        self.assertEqual(data['account'], 'alice')
        self.assertTrue(data['remember'])
        hub.admins.clear()
        resumed = self.request(path, headers, {})
        self.assertEqual(resumed['account'], 'alice')
        session = {'Authorization': 'Admin ' + resumed['session']}
        self.request(ACCOUNTS, session, status=403)
        owner = self.web(dict(password='owner-fixture'))
        self.request(ACCOUNTS + '/alice', owner, dict(enabled=False))
        self.request(ACCOUNTS + '/alice', owner, dict(enabled=True))
        self.assertIsNone(self.request(path, headers, {})['session'])
        self.request('/admin/devices', session, status=401)
        self.request('/admin/devices', owner)

    def test_account_validation(self):
        for password in ('1234567', 'z' * 129):
            self.request(ACCOUNTS, self.owner, dict(username='bob', password=password), status=400)
            self.request(ACCOUNTS + '/alice', self.owner, dict(password=password), status=400)
        for name in ('admin', '../bob', ''):
            self.request(ACCOUNTS, self.owner, dict(MEMBER, username=name), status=400)
        self.request(ACCOUNTS, self.owner, dict(MEMBER, password='different'), status=409)
        self.device()
        self.request(ACCOUNTS, self.owner, dict(username='bob', password='x' * 8))
        self.request(ACCOUNTS + '/bob', self.owner, dict(password='z' * 128))
        self.device(dict(username='bob', password='z' * 128))

    def test_replaced_browser_identity_is_invalid_even_if_old_cookie_returns(self):
        route='/admin/remember'
        site={'Origin':BASE}
        a=self.request(route+'/login',site,dict(username='admin',password='owner-fixture',remember=True))
        cookie=self.api.get_cookie(hub.browser.COOKIE,path=route).value
        self.request(route+'/login',site,dict(**MEMBER,remember=True))
        self.request('/admin/accounts',{'Authorization':'Admin '+a['session']},status=401)
        self.api.set_cookie(hub.browser.COOKIE,cookie,path=route)
        self.assertIsNone(self.request(route,site,{})['session'])

    def test_success_cannot_reset_another_users_failure_budget(self):
        for _ in range(8):
            self.request(LOGIN,body={'username':'admin','password':'invalid'},status=401)
            if _==3:
                self.device()
        self.request(LOGIN,body={'username':'admin','password':'invalid'},status=429)

    def test_same_ids_different_contents_and_states(self):
        # 相同来源 URL、来源序号和 GUID 产生完全相同的条目 ID。
        other = dict(username='bob', password=secrets.token_urlsafe(16))
        self.request(ACCOUNTS, self.owner, other)
        alice, bob = self.device(), self.device(other)
        for auth, name in ((alice, 'alice'), (bob, 'bob')):
            feed = test_hub.xml(f'<![CDATA[<p>{name}</p><img src="{name}.jpg">]]>')
            with patch('feeds.download', return_value=feed):
                self.request('/api/v1/sources', auth, dict(name=name, url='https://example.org/rss'), status=201)
        items = '/api/v1/items'
        first, = self.request(items, alice)['items']
        second, = self.request(items, bob)['items']
        key = first['id']
        self.assertEqual((first['source'], key), (second['source'], second['id']))
        path = items + '/' + key
        forged = {**alice, 'X-Account': 'bob'}
        self.request(path + '/state?account=bob', forged, dict(read=True), method='PATCH')
        self.request(path + '/state', bob, dict(starred=True), method='PATCH')
        for auth, name in ((forged, 'alice'), (bob, 'bob')):
            row = self.request(path + '?account=bob', auth)
            self.assertIn(name, row['body'])
            states = self.request('/api/v1/cache/check', auth, dict(ids=[key]))['states']
            self.assertEqual(states[key], dict(read=name == 'alice', starred=name == 'bob',
                                               revision=1, widget=True))
            idx = next(p['image'] for p in row['layout']['parts'] if 'image' in p)
            with patch('rss_media.download', return_value=(b'fixture', 'image/jpeg')) as fetch:
                self.request(f'{path}/images/1/{idx}', auth)
                fetch.assert_called_once_with(f'https://example.org/{name}.jpg')
        self.request(path, self.headers, status=404)
        self.request(path + '/state', self.headers, dict(read=True), method='PATCH', status=404)
        with patch('rss_media.download') as fetch:
            self.request(f'{path}/images/1/{idx}', self.headers, status=404)
            fetch.assert_not_called()
        self.assertIsNone(self.request('/api/v1/cache/check', self.headers, dict(ids=[key]))['states'][key])

        sources = '/api/v1/sources'
        group = dict(action='create', after='私人组', members=[first['source']],
                     version=self.request(sources, alice)['group_version'])
        self.request('/api/v1/source-groups/edit', alice, group)
        gid = self.request(sources, alice)['group_ids']['私人组']
        self.assertEqual(self.request(sources, bob)['groups'], [])
        widget = '/api/v1/widget/highlights?mode=group&group_id=' + gid
        self.assertEqual([r['id'] for r in self.request(widget, alice)['items']], [key])
        hidden = self.request(widget, bob)
        self.assertEqual((hidden['group_name'], hidden['items']), ('', []))
        self.request(sources + '/' + str(first['source']), alice, dict(enabled=False), method='PATCH')
        self.assertEqual(self.request('/api/v1/widget/highlights', alice)['items'], [])
        self.assertEqual(self.request('/api/v1/widget/highlights', bob)['items'][0]['source_name'], 'bob')

    def test_image_withheld_if_disabled_during_download(self):
        phone = self.device()
        raw = test_hub.xml('<![CDATA[<p>配图</p><img src="fixture.jpg">]]>')
        with patch('feeds.download', return_value=raw):
            self.request('/api/v1/sources', phone, dict(name='图片', url='https://example.org/rss'), status=201)
        item, = self.request('/api/v1/items', phone)['items']
        path = '/api/v1/items/' + item['id']
        row = self.request(path, phone)
        idx = next(p['image'] for p in row['layout']['parts'] if 'image' in p)

        def disable(_):
            response = hub.app.test_client().post(ACCOUNTS + '/alice', headers=self.owner,
                                                  json=dict(enabled=False), base_url=BASE)
            self.assertEqual(response.status_code, 200)
            return b'withheld-image', 'image/jpeg'

        with patch('rss_media.download', side_effect=disable) as fetch:
            response = self.api.get(f'{path}/images/1/{idx}', headers=phone, base_url=BASE)
            fetch.assert_called_once()
        self.assertEqual(response.status_code, 401)
        self.assertNotIn(b'withheld-image', response.data)
        self.request(SESSION, phone, status=401)

    def test_pairing_and_device_revocation(self):
        member = self.web()
        admin_code = self.request('/admin/code', self.owner, {})
        code = self.request('/admin/code', member, {})
        cancel = self.request('/admin/code/cancel', self.owner, dict(ticket=code['ticket']))
        self.assertFalse(cancel['cancelled'])
        paired = {}
        for name, issued in (('alice', code), ('admin', admin_code)):
            body = dict(code=issued['code'])
            data = self.request('/api/v1/pair', body=body)
            self.assertEqual(data['account'], name)
            self.request('/api/v1/pair', body=body, status=401)
            paired[name] = {'Authorization': 'Bearer ' + data['token']}
            self.assertEqual(self.request(SESSION, paired[name])['account'], name)
        device, = self.request('/admin/devices', member)['devices']
        path = '/admin/devices/' + device['id']
        self.request(path, self.owner, dict(revoke=True), status=404)
        self.request(SESSION, paired['alice'])
        self.request(path, member, dict(revoke=True))
        self.assertEqual(self.request('/admin/devices', member)['devices'], [])
        self.request(SESSION, paired['alice'], status=401)
        self.request(SESSION, paired['admin'], method='DELETE')
        self.request(SESSION, paired['admin'], status=401)
        self.request(SESSION, self.headers)

    def test_ambiguous_code_does_not_choose_an_account(self):
        # 模拟从独立快照恢复后，两个账号恰好各有相同的未过期配对码。
        member = self.web()
        code = self.request('/admin/code', self.owner, {})['code']
        with store.use('alice'), store.db(True) as c:
            c.execute('INSERT INTO pairing VALUES(?,?,5)', (store.digest(code), store.now() + 60))
        self.request('/api/v1/pair', body=dict(code=code), status=401)
        self.assertEqual(self.request('/admin/devices', member)['devices'], [])
        self.assertEqual(len(self.request('/admin/devices', self.owner)['devices']), 1)

    def test_disable_and_reset_revoke_access(self):
        path = ACCOUNTS + '/alice'
        for change in (dict(enabled=False), dict(password='new-fixture')):
            member, phone = self.web(), self.device()
            code = self.request('/admin/code', member, {})['code']
            self.request(path, self.owner, change)
            self.request(LOGIN, body=MEMBER, status=401)
            self.request('/admin/login', body=MEMBER, status=401)
            self.request('/admin/devices', member, status=401)
            self.request(SESSION, phone, status=401)
            if 'enabled' in change:
                self.request(path, self.owner, dict(enabled=True))
                self.request('/admin/devices', member, status=401)
                self.request(SESSION, phone, status=401)
            self.request('/api/v1/pair', body=dict(code=code), status=401)
            self.request(SESSION, self.headers)
        self.device(dict(MEMBER, password='new-fixture'))
