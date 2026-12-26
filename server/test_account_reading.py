"""账号阅读跟随身份，内外网共用用户库。只使用虚构设备和临时数据库。"""
import base64
import hashlib
import hmac
import json
import os
import secrets
import shutil
import ssl
import subprocess
import unittest
from unittest.mock import patch
from urllib.parse import urlencode

from flask import Flask
import test_login_transport as setup
from test_login_transport import USER, LAN, DIRECT, BACKUP, Listener
from test_hub import hub, store
import test_hub
import test_manual
import test_agent_grants
import accounts
import agent_grants
import inbox
import inbox_protocol as wire
import login_transport
import mobile_access
import mobile_gateway


class AccountReading(unittest.TestCase):
    login = setup.Split.login
    upload = test_manual.Manual.upload

    def setUp(self):
        self.enterContext(patch.object(store, 'DATA', store.DATA))
        setup.Split.setUp(self)
        setup.Split.activate(self)
        os.environ['HUB_MOBILE_HTTP'] = '1'
        self.enterContext(patch.object(hub.app, 'wsgi_app', mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))
        with hub.app.test_request_context():
            self.user = hub.reader_login(dict(username=USER, password=self.password), True)
        self.routes = self.user['routes']
        self.first = self.routes['direct_token']
        self.sender = self.login(USER, self.password)
        test_hub.Contract.ingest(self, test_hub.xml('public article'))
        with store.use(USER), store.db() as c:
            hot = c.execute("SELECT id FROM sources WHERE category='hot'").fetchone()[0]
        test_hub.Contract.ingest(self, test_hub.xml('hot fixture'), sid=hot)
        self.legacy = self.deliver(USER, 'legacy', legacy=True)
        self.personal = self.deliver(USER, 'individual')
        note = test_manual.sample((1, 1, 'memo fixture'))
        proof = self.upload(note, auth=self.sender).json['proof']
        self.assertEqual(self.upload(note, proof, auth=self.sender).status_code, 200)
        with store.use(USER), store.db(True) as c:
            c.execute("INSERT INTO source_options(id,label) VALUES(?,?)", (self.personal['source'], '专栏'))
            hub.register_labels(c, '专栏')
            self.group = c.execute("SELECT gid FROM source_group_ids WHERE label='专栏'").fetchone()[0]

    def deliver(self, user, label, legacy=False):
        data = test_agent_grants.sample()
        data['title'] = label
        data['markdown'] = '## ' + label + ('\n' + '日志' * 3600 if label == 'individual' else '')
        data['items'][0].update(title=label, body='body ' + label)
        with store.use(user):
            if legacy:
                data['agent_id'] = 'hermes'
                inbox.receive(data, dict(name=label), wire.validate(data))
            else:
                with store.db(True) as c:
                    grant = agent_grants.create(c, data['agent_id'], data['task_id'], label)
                raw = wire.encode(data)
                _, status = agent_grants.submit(grant['id'], wire.headers(grant['key'], data['agent_id'], raw), raw)
                self.assertEqual(status, 201)
            with store.db() as c:
                row = c.execute("""SELECT i.id,i.source,m.report FROM items i JOIN inbox_members m ON m.item=i.id
                    WHERE i.title=?""", (label,)).fetchone()
                return dict(row, grant=None if legacy else grant['id'])

    def lan(self, path, body=None):
        response = self.api.open('/api/v1/' + path, method='GET' if body is None else 'PATCH', json=body,
                                 headers={'Authorization':'Bearer ' + self.user['token']}, base_url=LAN)
        self.assertEqual(response.status_code, 200)
        return response.json

    def signed(self, path, method='GET', data=None):
        raw = wire.encode(data) if data is not None else b''
        stamp = str(store.now()) + '.' + secrets.token_hex(16)
        msg = f'{stamp}\n{DIRECT}\n{method}\n/api/v1/{path}\n'.encode() + raw
        key = hashlib.sha256(self.first.encode()).digest()
        auth = 'Shiye1 ' + stamp + '.' + hmac.digest(key, msg, 'sha256').hex()
        return self.api.open('/api/v1/' + path, method=method, base_url=DIRECT.replace('https:', 'http:'),
                             environ_overrides={'gunicorn.socket': Listener(8444)},
                             headers={'Authorization':auth}, data=raw, content_type='application/json')

    def inner(self, path, method='GET', body=None, *, origin=DIRECT, credential=None, expected=(200,), legacy=False):
        data = dict(path=path if legacy else 'account/' + path, method=method, body={} if body is None else body,
                    credential=credential or self.first)
        with hub.app.test_request_context('/api/v1/connect', method='POST',
                                          environ_overrides={'shiye.origin':origin, 'shiye.connect':True}):
            reply = hub.remote_request(data)
        self.assertIn(reply.get('status', 200), expected, path)
        return reply

    def test_delivery_preferences_across_routes(self):
        self.enterContext(patch.dict(os.environ,HUB_MOBILE_SELF='all'))
        sid=self.legacy['source']
        listing=self.inner('self/grants',legacy=True)
        self.assertTrue(listing['delivery_controls'])
        site,=listing['site_channels']
        self.assertEqual((site['source_id'],site['widget']),(sid,True))
        self.assertNotIn('key',site)
        self.assertNotIn('url',site)
        personal,=listing['grants']
        self.assertTrue(personal['widget'])
        self.assertEqual(personal['source_id'],self.personal['source'])
        path='self/site-channels/'+str(sid)
        for body in ({'action':'rotate'},{'action':'widget_on','hours':1},{'action':'reminder','hours':True}):
            self.inner(path,'POST',body,legacy=True,expected=(400,))
        self.inner('self/site-channels/'+str(self.personal['source']),'POST',{'action':'widget_off'},legacy=True,expected=(400,))
        self.inner(path,'POST',dict(action='widget_off'),legacy=True)
        for mode in ('latest','picks'):
            reply=self.inner('widget/highlights?mode='+mode,origin=BACKUP,credential=self.routes['backup_token'])
            self.assertNotIn(self.legacy['id'],[r['id'] for r in reply['items']])
            self.assertIn(self.personal['id'],[r['id'] for r in reply['items']])
        self.assertEqual(self.inner('items/'+self.legacy['id'])['id'],self.legacy['id'])
        web='/admin/site-channels/'+str(sid)
        self.assertEqual(self.api.post(web,base_url=LAN,headers=self.sender,json=dict(action='widget_on')).status_code,400)
        reply=self.api.post(web,base_url=LAN,headers=self.sender,json=dict(action='reminder',hours=24,password=self.password))
        self.assertEqual(reply.status_code,200)
        self.assertEqual((reply.json['remind_hours'],reply.json['widget']),(24,False))
        local=self.api.post('/api/v1/'+path,base_url=LAN,headers={'Authorization':'Bearer '+self.user['token']},
                            json=dict(action='widget_on'))
        self.assertEqual(local.status_code,200)
        self.assertTrue(local.json['widget'])
        self.assertEqual(self.inner('self/grants',legacy=True)['site_channels'][0]['remind_hours'],24)
        with patch.dict(os.environ,HUB_MOBILE_SELF='data'):
            self.inner(path,'POST',dict(action='widget_off'),legacy=True,expected=(403,))
        self.assertIn(self.legacy['id'],[r['id'] for r in self.lan('widget/highlights?mode=latest')['items']])

    def test_same_account_both_domains(self):
        self.assertTrue(self.routes['account_read'])
        catalog = self.inner('sources')
        self.assertTrue(catalog['account_read'] and catalog['manage'])
        self.assertEqual(catalog['group_ids']['专栏'], self.group)
        local_sources = self.lan('sources')['sources']
        self.assertEqual({s['id'] for s in catalog['sources']}, {s['id'] for s in local_sources})
        for source in catalog['sources']:
            if source['category'] != 'subscription':
                self.assertTrue(source['read_only'])
                self.assertNotIn('url', source)
        self.assertNotIn('local:personal-agent:', repr(catalog))
        self.assertNotIn('local:manual:', repr(catalog))
        paths = ['items', 'items?filter=following', 'items?filter=knowledge', 'items?filter=hot', 'items?filter=unread',
                 'items?q=individual', 'items?' + urlencode({'group':'专栏'}),
                 'items?source=' + str(self.personal['source']), 'items?limit=1']
        for path in paths:
            local = self.lan(path)
            self.assertTrue(local['items'], path)
            if path == 'items?filter=unread':
                self.assertNotIn('hot', {i['category'] for i in local['items']})
            for host, key in ((DIRECT, 'direct_token'), (BACKUP, 'backup_token')):
                result = self.inner(path, origin=host, credential=self.routes[key])
                self.assertEqual([i['id'] for i in result['items']], [i['id'] for i in local['items']])
                self.assertEqual(result.get('next'), local.get('next'))
                self.assertNotIn('local:personal-agent:', repr(result))
                for item in result['items']:
                    self.assertNotIn('native_id', item)
                    self.assertNotIn('image', item)
        cursor = self.inner('items?limit=1')['next']
        path = 'items?limit=1&cursor=' + cursor
        self.assertEqual(self.inner(path)['items'][0]['id'], self.lan(path)['items'][0]['id'])
        for item in self.lan('items')['items']:
            path = 'items/' + item['id']
            detail = self.inner(path)
            self.assertNotIn('native_id', detail)
            self.assertNotIn('image', detail)
            self.assertEqual(detail['body'], self.lan(path)['body'])

    def test_account_group_members_and_legacy_clients(self):
        catalog = self.inner('sources')
        version = catalog['account_group_version']
        self.assertEqual(version, self.lan('sources')['group_version'])
        self.assertEqual(version, self.lan('sources')['account_group_version'])
        self.assertNotIn('account_group_version', self.inner('sources', legacy=True))
        self.assertNotIn('account_group_version', self.signed('sources').json)
        self.assertEqual(catalog['group_version'], self.inner('sources', legacy=True)['group_version'])
        self.assertIn('专栏', catalog['read_only_groups'])
        hot = next(s['id'] for s in catalog['sources'] if s['category']=='hot')
        personal, site = self.personal['source'], self.legacy['source']
        members = [personal, site, hot, 2]
        endpoint = 'source-groups/edit'
        save = dict(action='save', before='专栏', after='混合', members=members, version=version)
        self.inner(endpoint, 'POST', save, origin=BACKUP, credential=self.routes['backup_token'])
        self.assertEqual(self.inner('sources')['group_ids']['混合'], self.group)
        self.inner(endpoint, 'POST', save, expected=(412,))
        catalog = self.inner('sources')
        old = dict(action='save', before='混合', after='混合', members=[2], version=catalog['group_version'])
        self.inner(endpoint, 'POST', old, legacy=True, expected=(403,))
        self.inner(endpoint, 'POST', old, expected=(412,))
        self.assertEqual({s['id'] for s in self.lan('sources')['sources'] if s['label']=='混合'}, set(members))
        self.inner('sources', 'POST', dict(name='公开', url='https://example.org/feed',
                                           label='混合', pending=True))
        share = self.inner('subscription-share', 'POST', dict(action='inspect', labels=['混合']), legacy=True)
        self.assertIn('https://example.org/feed', share['links'])
        self.assertNotIn('local:', repr(share))
        self.assertNotIn('混合', repr(share))
        self.assertLessEqual(len(share['links']), 2)
        def change(action, before, after, **extra):
            data = dict(action=action, before=before, after=after,
                        version=self.inner('sources')['account_group_version'], **extra)
            return self.inner(endpoint, 'POST', data)
        change('create', '', '目标', members=[])
        change('merge', '混合', '目标')
        self.assertEqual(change('delete', '目标', '')['changed'], 5)
        self.assertEqual(self.inner('sources')['groups'], [])
        self.assertEqual(self.inner('items/'+self.personal['id'])['body'], 'body individual')

    def test_fixed_source_metadata_and_archival(self):
        sid = self.personal['source']
        path = 'sources/'+str(sid)
        def source():
            return next(s for s in self.inner('sources')['sources'] if s['id']==sid)
        def credentials():
            with store.use(USER), store.db() as c:
                return (c.execute('SELECT url FROM sources WHERE id=?',(sid,)).fetchone()[0],
                        [tuple(r) for r in c.execute('SELECT * FROM agent_grants')])
        before = credentials()
        self.assertEqual(source()['kind'], 'fixed')
        edit = dict(name='新名称', label='专栏', version=source()['version'])
        self.inner(path+'/edit', 'POST', edit, legacy=True, expected=(404,))
        for field in ('kind','url','key'):
            self.inner(path+'/edit', 'POST', {**edit,field:'test'}, expected=(400,))
        self.inner(path+'/edit', 'POST', dict(delete=True, version=edit['version']), expected=(404,))
        self.inner(path+'/edit', 'POST', edit)
        self.inner(path+'/edit', 'POST', edit, expected=(412,))
        self.assertEqual(source()['name'],'新名称')
        self.inner(path,'PATCH',dict(enabled=False), legacy=True, expected=(404,))
        previous=source()['version']
        self.inner(path,'PATCH',dict(enabled=False))
        self.inner(path+'/edit','POST',dict(edit,version=previous),expected=(412,))
        self.inner(path,'PATCH',dict(enabled=False,archived=True))
        self.inner(path,'PATCH',dict(enabled=False))
        self.assertTrue(source()['archived'])
        data = dict(action='save', before='专栏', after='新组', members=[sid],
                    version=self.inner('sources')['account_group_version'])
        self.inner('source-groups/edit','POST',data,expected=(400,))
        self.inner('source-groups/edit','POST',dict(data,members=[]))
        self.inner(path,'PATCH',dict(enabled=True))
        self.assertEqual(source()['label'],'新组')
        self.assertEqual(before,credentials())

    def test_complete_reports_and_favorites(self):
        for entry in (self.legacy, self.personal):
            path = 'items/' + entry['id']
            self.assertEqual(self.inner(path)['reports'][0]['id'], entry['report'])
            report = 'reports/' + entry['report']
            self.assertEqual(self.inner(report), self.lan(report))
            self.inner(path + '/state', 'PATCH', {'read':True, 'starred':True})
            self.assertTrue(self.lan(path)['read'] and self.lan(path)['starred'])
            self.lan(path + '/state', {'read':False})
            self.assertFalse(self.inner(path)['read'])
        # 暂停不删除此前收藏，内外网对同一账号仍应一致。
        self.lan('sources/' + str(self.personal['source']), {'enabled':False})
        self.assertNotIn(self.personal['id'], [i['id'] for i in self.inner('items')['items']])
        for read in (self.inner, self.lan):
            self.assertEqual({i['id'] for i in read('items?filter=starred')['items']},
                             {self.personal['id'], self.legacy['id']})

    def test_account_widgets_respect_recipient_choice(self):
        for action, visible in (('widget_off', False), ('widget_on', True), ('revoke', False)):
            with store.use(USER), store.db(True) as c:
                agent_grants.change(c, self.personal['grant'], action)
            for mode in ('latest', 'picks', 'group&group_id=' + self.group):
                path = 'widget/highlights?limit=30&mode=' + mode
                local = {i['id'] for i in self.lan(path)['items']}
                remote = {i['id'] for i in self.inner(path)['items']}
                self.assertEqual(remote, local)
                self.assertEqual(self.personal['id'] in remote, visible)
                if mode == 'latest':
                    self.assertIn(self.legacy['id'], remote)
                    self.assertTrue(remote.isdisjoint(i['id'] for i in self.lan('items?filter=knowledge')['items']))
        self.assertEqual(self.inner('items/' + self.personal['id'])['body'], 'body individual')

    def test_outer_interface_does_not_gain_access(self):
        self.assertEqual([i['category'] for i in self.signed('items').json['items']], ['subscription'])
        for entry in (self.legacy, self.personal):
            self.assertEqual(self.signed('items/' + entry['id']).status_code, 404)
            self.assertEqual(self.signed('reports/' + entry['report']).status_code, 403)
            self.assertEqual(self.signed('items/' + entry['id'] + '/state','PATCH',{'read':True}).status_code, 404)
        self.assertEqual(self.signed('account/items').status_code,403)
        for path in ('admin/accounts', 'admin/grants', 'inbox/v1/submit', 'mobile-config',
                     'items?user=other', 'items?q=a&q=b', 'items?limit=61', 'items?source=0',
                     'reports/' + self.personal['report'] + '?account=other', 'items/../sources'):
            self.inner(path, expected=(400,403))
        self.inner('items', credential=self.user['token'], expected=(401,403))
        self.inner('items', credential=self.routes['backup_token'], expected=(401,403))
        self.inner('sources', 'POST', {'name':'x'}, expected=(400,403))
        self.inner('reports/' + self.personal['report'], 'GET', {'user':'other'}, expected=(400,403))

    def test_other_reader_same_task_cannot_access_first_reader(self):
        self.assertIsNone(accounts.create('other', self.password))
        item = self.deliver('other', 'second')
        with hub.app.test_request_context():
            second = hub.reader_login(dict(username='other', password=self.password), True)
        credential = second['routes']['direct_token']
        with patch.dict(os.environ,HUB_MOBILE_SELF='all'):
            self.assertEqual(self.inner('self/grants',credential=credential,legacy=True)['site_channels'],[])
            self.inner('self/site-channels/'+str(self.legacy['source']),'POST',{'action':'widget_off'},
                       credential=credential,legacy=True,expected=(403,))
            self.assertTrue(self.inner('self/grants',legacy=True)['site_channels'][0]['widget'])
        self.assertEqual(self.inner('items', credential=credential)['items'][0]['id'], item['id'])
        self.assertEqual(self.inner('reports/' + item['report'], credential=credential)['markdown'], '## second')
        self.inner('reports/' + item['report'], expected=(404,))
        for entry in (self.legacy,self.personal):
            self.inner('reports/' + entry['report'], credential=credential, expected=(404,))
            self.inner('items/' + entry['id'], credential=credential, expected=(404,))
            self.inner('items/' + entry['id'] + '/state','PATCH',{'starred':True},
                       credential=credential, expected=(404,))
            self.assertFalse(self.lan('items/' + entry['id'])['starred'])
        self.assertFalse(self.inner('items?q=individual', credential=credential)['items'])
        self.assertNotIn('专栏', repr(self.inner('sources', credential=credential)))
        accounts.update('other', {'enabled':False})
        self.inner('items', credential=credential, expected=(401,403))

    def test_no_implicit_upgrade_and_revocation(self):
        original = store.digest(self.user['token'])
        report = 'reports/' + self.legacy['report']
        self.assertEqual(self.inner(report)['markdown'],'## legacy')
        with store.use(USER), store.db(True) as c:
            token = accounts.new_device(c)['token']
            device = store.digest(token)
            mobile_access.follow(c, device)
            paired = mobile_access.config(c, device, token)
            mobile_access.authorize(c, original, [2])
            custom = mobile_access.config(c, original, self.user['token'])
        for config in (paired,custom):
            self.assertFalse(config.get('account_read'))
            self.inner(report, credential=config['direct_token'], expected=(401,403))
            self.inner('sources/'+str(self.personal['source']), 'PATCH', {'enabled':False},
                       credential=config['direct_token'], expected=(401,403))
            self.inner('source-groups/edit','POST',{},credential=config['direct_token'],expected=(401,403))
        self.inner(report, expected=(401,403))
        with store.use(USER), store.db(True) as c:
            mobile_access.follow(c, original)
            renewed = mobile_access.config(c, original, self.user['token'])
        self.assertEqual(self.inner(report, credential=renewed['direct_token'])['markdown'],'## legacy')
        with patch.object(store,'now',return_value=store.now() + mobile_access.LIFETIME + 1):
            self.inner(report, credential=renewed['direct_token'], expected=(401,403))
        with store.use(USER), store.db(True) as c:
            mobile_access.authorize(c, original, [])
        self.inner(report, credential=renewed['direct_token'], expected=(401,403))
        self.assertEqual(self.lan(report)['markdown'],'## legacy')

    def through_tls(self, path, body=None):
        """模拟两端的内层 TLS，使用备用线路凭据读取跨多条 TLS 记录的内容。"""
        crt, key = self.root / 'test.crt', self.root / 'test.key'
        subprocess.run(['openssl', 'req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1',
                        '-subj', '/CN=localhost', '-addext', 'subjectAltName=DNS:localhost',
                        '-keyout', key, '-out', crt], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(crt, key)
        context.num_tickets = 0
        self.enterContext(patch.object(login_transport, 'context', return_value=context))
        client = ssl.create_default_context(cafile=str(crt))
        rx, tx = ssl.MemoryBIO(), ssl.MemoryBIO()
        tls = client.wrap_bio(rx, tx, server_hostname='localhost')
        channel = ''

        def pump():
            nonlocal channel
            packet = dict(channel=channel, data=base64.b64encode(tx.read()).decode())
            response = self.api.post('/api/v1/connect', base_url=BACKUP.replace('https:', 'http:'),
                                     environ_overrides={'gunicorn.socket':Listener(8444)}, json=packet)
            self.assertEqual(response.status_code, 200)
            self.assertEqual(set(response.json), {'channel','data'})
            channel = response.json['channel']
            rx.write(base64.b64decode(response.json['data']))

        for _ in range(8):
            try:
                tls.do_handshake()
                if tx.pending:
                    pump()
                break
            except ssl.SSLWantReadError:
                pump()
        self.assertEqual(json.loads(tls.read(2048))['origin'], BACKUP)
        payload = dict(path='account/' + path, method='GET' if body is None else 'POST',
                       credential=self.routes['backup_token'], body={} if body is None else body)
        tls.write(login_transport.frame(payload))
        pump()
        self.assertFalse(channel)
        result = bytearray()
        while not result.endswith(b'\n'):
            chunk = tls.read(16384)
            self.assertTrue(chunk)
            result.extend(chunk)
        return json.loads(result)

    @unittest.skipUnless(shutil.which('openssl'), 'OpenSSL required for temporary TLS certificate')
    def test_mixed_group_inside_connect(self):
        catalog=self.through_tls('sources')
        payload=dict(action='save',before='专栏',after='混合',version=catalog['account_group_version'],
                     members=[self.personal['source'],self.legacy['source'],2])
        self.assertEqual(self.through_tls('source-groups/edit',payload)['changed'],3)
        self.assertEqual(self.lan('sources')['group_ids']['混合'],self.group)

    @unittest.skipUnless(shutil.which('openssl'), 'OpenSSL required for temporary TLS certificate')
    def test_unread_inside_connect(self):
        page = self.through_tls('unread', {})
        self.assertGreater(page['count'],0)
        self.assertNotIn('url',page['items'][0])
        self.assertNotIn('body',page['items'][0])
        key=page['items'][0]['id']
        marked=self.through_tls('unread',dict(action='mark',ids=[key]))
        self.assertTrue(self.lan('items/'+key)['read'])
        changed=self.through_tls('unread',dict(action='undo',undo=marked['undo']))
        self.assertEqual(changed['ids'],[key])
        self.assertFalse(self.lan('items/'+key)['read'])

    @unittest.skipUnless(shutil.which('openssl'), 'OpenSSL required for temporary TLS certificate')
    def test_private_report_inside_connect(self):
        path = 'reports/' + self.personal['report']
        self.assertEqual(self.through_tls(path), self.lan(path))

    @unittest.skipUnless(shutil.which('openssl'), 'OpenSSL required for temporary TLS certificate')
    def test_large_article_inside_connect(self):
        # 纯文字与段落布局并存时，普通长文也可能超过旧版 700,000 字节上限。
        text = '正文' * 65000
        test_hub.Contract.ingest(self, test_hub.xml('&lt;p&gt;' + text + '&lt;/p&gt;', 'big'))
        item, = self.lan('items?' + urlencode({'q':'正文'}))['items']
        path = 'items/' + item['id']
        local = self.lan(path)
        self.assertGreater(len(login_transport.frame(local)), 700000)
        result = self.through_tls(path)
        self.assertTrue(result.get('body') == text)
        self.assertTrue(result.get('layout') == local['layout'])
