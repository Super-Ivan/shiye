"""临时家庭库和账号库。禁止任何实际下载。"""
import unittest
import sqlite3
from concurrent.futures import ThreadPoolExecutor
from unittest.mock import patch

import test_accounts
import test_account_reading as reading
from test_hub import hub, store
import accounts
import mobile_access
import quota
import source_shares
import throttle


PATH = '/api/v1/subscription-share'


class Shares(unittest.TestCase):
    request = test_accounts.Accounts.request
    web = test_accounts.Accounts.web
    device = test_accounts.Accounts.device

    def setUp(self):
        test_accounts.Accounts.setUp(self)
        self.enterContext(patch.object(source_shares, '_active', {}))
        self.enterContext(patch.object(throttle, '_recent', {}))
        self.alice = self.device()
        with store.db(True) as c:
            for url, label in [('https://example.org/feed', '私人组'), ('route:twitter/user/ALICE', '另一组'),
                               ('https://example.org/feed?key=secret', '私人组'),
                               ('https://example.org/secret/rss', '私人组'),
                               ('https://local.lan/feed', '私人组'), ('local:personal-agent:secret', '私人组')]:
                sid = c.execute("INSERT INTO sources(name,url,category) VALUES('secret',?,'subscription')",
                                (url,)).lastrowid
                c.execute("INSERT INTO source_options(id,label) VALUES(?,?)", (sid, label))

    def share(self, auth, action, status=200, **args):
        return self.request(PATH, auth, dict(action=action, **args), status=status)

    def code(self, short=True, status=200):
        labels = ['私人组', '另一组']
        result = self.share(self.headers, 'inspect', labels=labels)
        self.assertEqual(result['links'], ['https://example.org/feed', 'https://x.com/alice'])
        self.assertEqual(result['skipped'], 4)
        options = {'short_code': True} if short else {}
        response = self.share(self.headers, 'create', status, labels=labels, revision=result['revision'], **options)
        if status == 200:
            return response['code']

    def test_coolapk_share_round_trip(self):
        values = [('coolapk_topic','Android 玩机'),('coolapk_user','123456')]
        with store.db(True) as c:
            for kind,value in values:
                url=hub.feeds.subscription(kind,value)
                sid=c.execute("INSERT INTO sources(name,url,category) VALUES('secret',?,'subscription')",(url,)).lastrowid
                c.execute("INSERT INTO source_options(id,label) VALUES(?,'酷安')",(sid,))
        data = self.share(self.headers,'inspect',labels=['酷安'])
        self.assertEqual(data['links'],['https://www.coolapk.com/t/Android%20%E7%8E%A9%E6%9C%BA','https://www.coolapk.com/u/123456'])
        code = self.share(self.headers,'create',labels=['酷安'],short_code=True,revision=data['revision'])['code']
        result = self.share(self.alice,'preview',code=code)
        self.share(self.alice,'import',code=code,revision=result['revision'])
        sources = self.request('/api/v1/sources',self.alice)['sources']
        self.assertCountEqual([(row['kind'],row['value']) for row in sources],values)
        self.assertCountEqual([row['name'] for row in sources],['酷安 · '+value for _,value in values])

    def test_short_and_legacy_codes(self):
        code = self.code()
        self.assertRegex(code, '^[ABCDEFGHJKMNPQRSTUVWXYZ2-9]{8}$')
        self.assertFalse(code.isdigit() or code.isalpha())
        typed = ' ' + code[:4].lower() + '－ ' + code[4:].lower() + '\u3000'
        result = self.share(self.alice, 'preview', code=typed)
        self.assertEqual(self.request('/api/v1/sources', self.alice)['sources'], [])
        for bad in [None, [], code[:-1], code + 'X', '分享码' + code]:
            self.share(self.alice, 'preview', 410, code=bad)
        imported = self.share(self.alice, 'import', code=typed, revision=result['revision'])
        with store.use('alice'), store.db() as c:
            self.assertEqual(imported['added_ids'], [r[0] for r in c.execute('SELECT id FROM sources ORDER BY id')])
        with patch.object(source_shares, '_new_code', return_value='aB_-' * 8) as generate:
            legacy = self.code(short=False)
            generate.assert_called_once_with(False)
        self.share(self.alice, 'preview', 410, code=legacy.lower())
        self.share(self.alice, 'preview', code=legacy)
        self.assertEqual(len(self.code(short=False)), 32)

    def test_collision_never_overwrites(self):
        with patch.object(source_shares, '_new_code', side_effect=['ABCD2345', 'ABCD2345', 'EFGH6789']):
            self.assertEqual(self.code(), 'ABCD2345')
            self.assertEqual(self.code(), 'EFGH6789')
        with patch.object(source_shares, '_new_code', return_value='EFGH6789'):
            self.code(status=503)
        self.share(self.alice, 'preview', code='efgh-6789')
        self.share(self.alice, 'preview', 410, code='abcd-2345')

    def test_busy_sender_fails_closed_without_revocation(self):
        code = self.code()
        with patch.object(source_shares, '_catalog', side_effect=sqlite3.OperationalError('busy')):
            self.share(self.alice, 'preview', 503, code=code)
        self.assertEqual(len(self.share(self.alice, 'preview', code=code)['links']), 2)

    def test_import(self):
        self.share(None, 'inspect', 401)
        self.share(self.headers, 'inspect', 400, labels=[])
        self.share(self.headers, 'create', 412, revision='wrong')
        code = self.code()
        self.assertNotIn(code, repr(source_shares._active))
        result = self.share(self.alice, 'preview', code=code)
        self.assertEqual(result['duplicates'], 0)
        self.assertNotIn('secret', repr(result))
        self.assertNotIn('私人组', repr(result))
        self.share(self.alice, 'import', 412, code=code)
        args = dict(code=code, revision=result['revision'])
        self.assertEqual(self.share(self.alice, 'import', **args)['added'], 2)
        self.share(self.alice, 'import', 412, **args)
        self.assertEqual(self.share(self.alice, 'preview', code=code)['duplicates'], 2)
        with store.use('alice'), store.db() as c:
            self.assertEqual([tuple(row) for row in c.execute("""SELECT s.name,s.error,o.label FROM sources s
                JOIN source_options o USING(id) ORDER BY id""")],
                [('example.org', 'pending', ''), ('X · alice', 'pending', '')])

    def test_import_refresh_uses_public_title(self):
        code=self.code()
        result=self.share(self.alice,'preview',code=code)
        self.share(self.alice,'import',code=code,revision=result['revision'])
        with store.use('alice'):
            with store.db() as c:
                row=c.execute("SELECT * FROM sources WHERE url='https://example.org/feed'").fetchone()
            data=b'<rss><channel><title>Public title</title><item><title>Item</title></item></channel></rss>'
            with patch('feeds.download',return_value=data):
                hub.refresh(row)
            with store.db() as c:
                self.assertEqual(c.execute('SELECT name FROM sources WHERE id=?',(row['id'],)).fetchone()[0],'Public title')

    def test_racing_import_and_revoke(self):
        code = self.code()
        revision = self.share(self.alice, 'preview', code=code)['revision']
        data = dict(action='import', code=code, revision=revision)

        def submit():
            return hub.app.test_client().post(PATH, base_url='https://localhost',
                                               headers=self.alice, json=data).status_code

        # 撤销发生在确认有效之后、实际使用前。
        original = source_shares._valid

        def revoke(share):
            result = original(share)
            with ThreadPoolExecutor(1) as pool:
                pool.submit(self.share, self.headers, 'revoke').result()
            return result

        with patch.object(source_shares, '_valid', side_effect=revoke):
            self.assertEqual(submit(), 410)
        data['code'] = self.code()

        def revoke_during_write(c):
            self.assertEqual(c.execute('SELECT count(*) FROM sources').fetchone()[0], 2)
            with ThreadPoolExecutor(1) as pool:
                pool.submit(self.share, self.headers, 'revoke').result()

        with patch.object(quota, 'check', side_effect=revoke_during_write):
            self.assertEqual(submit(), 410)
        self.assertEqual(self.request('/api/v1/sources', self.alice)['sources'], [])
        data['code'] = self.code()
        with ThreadPoolExecutor(2) as pool:
            results = [pool.submit(submit) for _ in range(2)]
            self.assertEqual(sorted(task.result() for task in results), [200, 412])

    def test_public_only_and_rate_limit(self):
        for url in ('https://secret@example.org/feed', 'https://127.0.0.1/rss', 'https://example.org/#secret',
                    'https://example.org/rss?key=secret', 'https://example.org/feed/secret',
                    'route:bilibili/user/dynamic/123', 'route:twitter/user/user?auth=secret'):
            self.assertIsNone(source_shares._public(url))
        for path in ('/', '/rss', '/rss/', '/feed', '/atom.xml', '/feed.xml', '/index.xml'):
            url = 'https://example.org' + path
            self.assertEqual(source_shares._public(url), ('rss', url))
        for _ in range(40):
            self.share(self.alice, 'preview', 410, code='a' * 32)
        self.share(self.alice, 'preview', 429, code='a' * 32)
        self.share(self.alice, 'revoke')
        self.share(self.headers, 'inspect')

    def test_quota_is_atomic(self):
        with store.use('alice'), store.db(True) as c:
            quota.set_limits(c, {'sources': 1})
        code = self.code()
        revision = self.share(self.alice, 'preview', code=code)['revision']
        self.share(self.alice, 'import', 429, code=code, revision=revision)
        self.assertEqual(self.request('/api/v1/sources', self.alice)['sources'], [])

    def test_revoke_replace_expire_disable(self):
        first = self.code()
        second = self.code()
        self.share(self.alice, 'preview', 410, code=first)
        self.share(self.alice, 'revoke')
        self.share(self.alice, 'preview', code=second)
        with patch.object(store, 'now', return_value=store.now() + 1801):
            self.share(self.alice, 'preview', 410, code=second)
        second = self.code()
        self.share(self.headers, 'revoke')
        self.share(self.alice, 'preview', 410, code=second)
        third = self.code()
        with store.db(True) as c:
            c.execute("UPDATE sources SET enabled=0 WHERE url='https://example.org/feed'")
        self.share(self.alice, 'preview', 410, code=third)


class RemoteShares(unittest.TestCase):
    setUp = reading.AccountReading.setUp
    login = reading.AccountReading.login
    upload = reading.AccountReading.upload
    deliver = reading.AccountReading.deliver

    def test_primary_member_remote(self):
        self.enterContext(patch.object(source_shares, '_active', {}))
        self.assertIsNone(accounts.create('other', self.password))
        with hub.app.test_request_context():
            other = hub.reader_login(dict(username='other', password=self.password), True)['routes']['direct_token']

        def call(credential, action, **args):
            with hub.app.test_request_context('/api/v1/connect', method='POST',
                    environ_overrides={'shiye.origin': reading.DIRECT, 'shiye.connect': True}):
                return hub.remote_request(dict(path='subscription-share', method='POST',
                                               credential=credential, body=dict(action=action, **args)))

        self.assertEqual(call(self.user['token'], 'inspect')['status'], 401)
        catalog = call(self.first, 'inspect')
        self.assertNotIn('专栏', repr(catalog))
        code = call(self.first, 'create', revision=catalog['revision'])['code']
        preview = call(other, 'preview', code=code)
        self.assertGreater(len(preview['links']), 0)
        result = call(other, 'import', code=code, revision=preview['revision'])
        self.assertEqual(result['added'], len(preview['links']))
        with store.use(reading.USER), store.db(True) as c:
            device = store.digest(self.user['token'])
            mobile_access.authorize(c, device, [2])
            restricted = mobile_access.config(c, device, self.user['token'])
        self.assertEqual(call(restricted['direct_token'], 'inspect')['status'], 401)
        self.assertEqual(call(other, 'preview', code=code)['status'], 410)
