"""在虚构旧库验证权限分离与端到端登录。测试过程不访问公网。"""
import base64
import json
import os
import secrets
import shutil
import ssl
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from flask import Flask
import test_hub
from test_hub import store,hub
import accounts
import login_transport
import mobile_gateway
from test_mobile_gateway import Listener,DIRECT,BACKUP

USER='reader_test'
LAN='https://127.0.0.1:18443'


class Split(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ,HUB_PRIMARY_USER='',HUB_ACCOUNTS_DIR='',HUB_MOBILE_HTTP='0',
            HUB_PUBLIC_LOGIN='0',HUB_BROWSER_DIR='',HUB_REGISTRATION='closed'))
        test_hub.Contract.setUp(self)
        self.admin=secrets.token_urlsafe()
        self.password=secrets.token_urlsafe()
        self.root=Path(self.enterContext(tempfile.TemporaryDirectory()))
        (store.DATA/'admin').write_text(self.admin)
        self.enterContext(patch.object(hub,'attempts',{}))
        self.enterContext(patch.object(hub,'admins',{}))
        self.enterContext(patch.object(login_transport,'_sessions',{}))
        self.enterContext(patch.object(login_transport,'_starts',login_transport.deque()))
        self.old=self.api.get('/api/v1/session',headers=self.headers).json
        self.assertEqual(self.old['account'],'admin')
        self.api.environ_base.update({'gunicorn.socket':Listener(8443)})
        os.environ.update(HUB_PRIMARY_USER=USER,HUB_ACCOUNTS_DIR=str(self.root),HUB_LOGIN_LAN=LAN,
            HUB_PAIRED_ROAM='1',HUB_PUBLIC_LOGIN='1',HUB_MOBILE_DIRECT=DIRECT,HUB_MOBILE_BACKUP=BACKUP)
        self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))
        self.auth=self.login('admin',self.admin)
        self.path='/admin/accounts/'+USER

    def login(self,name,password):
        result=self.api.post('/admin/login',base_url=LAN,json=dict(username=name,password=password))
        self.assertEqual(result.status_code,200)
        self.assertTrue(result.json['split_admin'])
        return {'Authorization':'Admin '+result.json['session']}

    def activate(self):
        r=self.api.post(self.path,headers=self.auth,json=dict(password=self.password,initial=True))
        self.assertEqual(r.status_code,200)

    def remote(self,path,origin=DIRECT,**kwargs):
        return self.api.open('/api/v1/'+path,base_url=origin,environ_overrides={'gunicorn.socket':Listener(8444)},**kwargs)

    def test_roles_and_original_data(self):
        test_hub.Contract.ingest(self,test_hub.xml('fixture'))
        key=self.api.get('/api/v1/items',headers=self.headers).json['items'][0]['id']
        item='/api/v1/items/'+key
        self.api.patch(item+'/state',headers=self.headers,json={'read':True,'starred':True})
        for path in ('/admin/devices','/api/v1/items','/api/v1/sources','/admin/sync'):
            self.assertEqual(self.api.get(path,headers=self.auth).status_code,403)
        self.assertEqual(self.api.post('/admin/code',headers=self.auth,json={}).status_code,403)
        self.assertEqual(self.api.post('/api/v1/login',base_url=LAN,json=dict(username='admin',password=self.admin)).status_code,403)
        self.assertTrue(self.api.get('/admin/accounts',headers=self.auth).json['accounts'][0]['needs_password'])
        self.assertEqual(self.api.post(self.path,headers=self.auth,json=dict(password=self.admin,initial=True)).status_code,400)
        self.activate()
        self.assertEqual(self.api.post(self.path,headers=self.auth,json=dict(password=self.password,initial=True)).status_code,409)
        legacy=self.api.get('/api/v1/session',headers=self.headers).json
        self.assertEqual((legacy['account'],legacy['previous_account'],legacy['id']),(USER,'admin',self.old['id']))
        r=self.login(USER,self.password)
        self.assertEqual(self.api.get('/admin/accounts',headers=r).status_code,403)
        self.assertEqual(self.api.get('/api/v1/items',headers=r).json['items'][0]['id'],key)
        token=self.api.post('/api/v1/login',base_url=LAN,json=dict(username=USER,password=self.password)).json['token']
        detail=self.api.get(item,headers={'Authorization':'Bearer '+token}).json
        self.assertTrue(detail['starred'] and detail['read'])
        self.assertEqual(self.api.post(self.path,headers=self.auth,json={'enabled':False}).status_code,400)
        self.assertEqual(self.api.post(self.path,headers=self.auth,json={'password':secrets.token_urlsafe()}).status_code,200)
        self.assertEqual(self.api.get(item,headers=self.headers).status_code,401)
        self.assertEqual(self.api.get('/admin/accounts',headers=self.auth).status_code,200)
        self.assertFalse((store.DATA/'primary.json').exists())

    def test_primary_collision(self):
        self.activate()
        with patch.dict(os.environ,HUB_PRIMARY_USER=''):
            with self.assertRaises(RuntimeError):
                accounts.validate_primary()
        with patch.dict(os.environ,HUB_PRIMARY_USER='new_user'):
            with self.assertRaises(RuntimeError):
                accounts.validate_primary()
        (self.root/(USER+'.sqlite')).touch()
        with self.assertRaises(RuntimeError):
            accounts.validate_primary()

    def invite(self):
        return self.api.post('/admin/invitations',json={},headers=self.auth)

    def signup(self,code,name='reader_two',**extra):
        return self.api.post('/api/v1/register',base_url=LAN,
                             json=dict(username=name,password=self.password,invite=code,**extra))

    def test_registration_policies(self):
        self.assertEqual(self.signup('').status_code,403)
        self.assertEqual(self.invite().status_code,403)
        with patch.dict(os.environ,HUB_REGISTRATION='open'):
            self.assertEqual(self.signup('',role='owner').status_code,400)
            self.assertEqual(self.signup('','admin').status_code,403)
            signup=self.signup('').json
            self.assertEqual(signup['account'],'reader_two')
            auth={'Authorization':'Bearer '+signup['token']}
            boards=self.api.get('/api/v1/items?filter=hot',headers=auth,base_url=LAN).json['boards']
            self.assertEqual([b['name'] for b in boards],['微博热搜','知乎热榜','百度热搜','B 站综合热门'])
            self.assertEqual(self.signup('').status_code,409)
        self.assertEqual(self.signup('','reader_other').status_code,403)

    def test_invitations(self):
        os.environ['HUB_REGISTRATION']='invite'
        ticket=self.invite().json
        code=ticket['code']
        self.assertNotIn(code,(self.root/'invitations.json').read_text())
        listing=self.api.get('/admin/accounts',headers=self.auth).json
        self.assertNotIn(code,repr(listing))
        self.assertEqual(len(listing['invitations']),1)
        self.assertEqual(self.signup(code,USER).status_code,409)
        self.assertEqual(self.signup(code).status_code,200)
        self.assertEqual(self.signup(code,'reader_other').status_code,401)
        reader=self.login('reader_two',self.password)
        self.assertEqual(self.api.post('/admin/invitations',headers=reader,json={}).status_code,403)
        ticket=self.invite().json
        self.assertEqual(self.api.post('/admin/invitations/'+ticket['id'],headers=self.auth,json={'revoke':True}).status_code,200)
        self.assertEqual(self.signup(ticket['code'],'reader_other').status_code,401)
        ticket=self.invite().json
        with patch.object(store,'now',return_value=ticket['expires']):
            self.assertEqual(self.signup(ticket['code'],'reader_other').status_code,401)
        self.assertEqual(accounts.members(),['reader_two'])

    def test_personal_scope(self):
        os.environ.update(HUB_REGISTRATION='invite',HUB_MOBILE_HTTP='1')
        ticket=self.invite().json
        with hub.app.test_request_context(), patch('hot_boards.DEFAULT_SOURCES', ()):  # 0.36 空成员库
            result=hub.reader_login(dict(username='second',password=self.password,invite=ticket['code']),True)
        routes=result['routes']
        self.assertTrue(routes['manage'])
        def call(path='sources',method='GET',credential=routes['direct_token'],**body):
            with hub.app.test_request_context(environ_overrides={'shiye.origin':DIRECT}):
                return hub.remote_request(dict(path=path,method=method,credential=credential,body=body))
        self.assertEqual(call()['sources'],[])
        for bad in (routes['backup_token'],result['token'],''):
            self.assertEqual(call(credential=bad)['status'],401)
        self.assertEqual(call('admin/accounts')['status'],403)
        self.enterContext(patch('fxembed.fetch',side_effect=TimeoutError()))
        with patch.object(hub.feeds,'download',return_value=b'<rss><channel><title>Reader</title></channel></rss>') as fetch:
            self.assertEqual(call('sources/resolve','POST',kind='x',url='author'),
                             dict(kind='x',url='author',name='Reader',supports_x_filters=True))
            self.assertEqual(call('sources/resolve','POST',credential=routes['backup_token'],
                                  kind='x',url='author')['status'],401)
            self.assertEqual(call('account/sources/resolve','POST',kind='x',url='author')['status'],403)
            self.assertEqual(fetch.call_count,1)
        with patch.object(hub.feeds,'download',return_value=test_hub.xml()):
            key=call('sources','POST',name='private_fixture',url='https://example.org/feed')['id']
        self.assertEqual(call()['sources'][0]['name'],'private_fixture')
        self.assertFalse(call('sources/'+str(key),'PATCH',enabled=False)['enabled'])
        self.assertEqual(call()['sources'][0]['enabled'],0)
        self.assertNotIn('private_fixture',repr(self.api.get('/api/v1/sources',headers=self.headers).json))
        stats=self.api.get('/admin/accounts',headers=self.auth).json['accounts'][1]
        self.assertNotIn('private_fixture',repr(stats))
        self.assertEqual(stats['usage']['sources'],1)
        self.assertTrue(call()['supports_x_filters'])
        temp=call('sources','POST',name='public',kind='x',url='sample',pending=True,include_reposts=True)
        uri='sources/'+str(temp['id'])+'/edit'
        edit=dict(name='public',label='',version=0,kind='x',url='sample',include_replies=True,include_reposts=False)
        self.assertEqual(call('account/'+uri,'POST',**edit)['version'],1)
        self.assertEqual(call(uri,'POST',**edit)['status'],412)
        self.assertEqual(call(uri,'POST',**dict(edit,version=1))['version'],2)
        source=next(s for s in call()['sources'] if s['id']==temp['id'])
        self.assertTrue(source['include_replies'])
        self.assertFalse(source['include_reposts'])
        with store.use('second'),store.db(True) as c:
            import mobile_access
            paired=accounts.new_device(c)['token']
            device=store.digest(paired)
            mobile_access.follow(c,device)
            config=mobile_access.config(c,device,paired)
            self.assertNotIn('manage',config)
            c.execute("UPDATE source_options SET label='mixed' WHERE id=?",(key,))
            for label in ('mixed','internal_only'):
                sid=c.execute("INSERT INTO sources(name,url,category) VALUES(?,?,'manual')",(label,label)).lastrowid
                c.execute('INSERT INTO source_options(id,label) VALUES(?,?)',(sid,label))
                hub.register_labels(c,label)
        catalog=call()
        self.assertEqual(catalog['groups'],['mixed'])
        self.assertNotIn('internal_only',repr(catalog))
        self.assertEqual(call('sources/'+str(sid),'PATCH',enabled=False)['status'],404)
        self.assertEqual(call('source-groups/edit','POST',action='delete',before='mixed',
                              version=catalog['group_version'])['status'],403)
        self.assertEqual(call('source-groups/rename','POST',before='mixed',after='other')['status'],403)
        self.assertEqual(call()['group_ids'],catalog['group_ids'])
        self.assertEqual(call(credential=config['direct_token'])['status'],401)
        self.assertEqual(call('session','DELETE',device=device)['status'],403)
        self.assertEqual(call('session','DELETE',credential=config['direct_token']),{'ok':True})
        self.assertEqual(call('session','DELETE',credential=config['direct_token'])['status'],401)
        self.assertTrue(call()['manage'])
        self.api.post('/admin/accounts/second',headers=self.auth,json={'password':secrets.token_urlsafe()})
        self.assertEqual(call()['status'],401)

    def test_default_deny(self):
        self.assertEqual(self.remote('entry').json['mode'],'remote')
        self.assertEqual(self.api.get('/api/v1/entry',base_url=LAN).json['mode'],'lan')
        for path in ('login','register','pair','mobile-config','sources'):
            self.assertEqual(self.remote(path,method='POST',json={}).status_code,403)
        self.assertEqual(self.remote('connect',method='POST',json={'password':'fake'}).status_code,400)
        self.assertEqual(self.remote('connect',method='POST',headers=self.headers,json={}).status_code,403)
        self.assertEqual(self.remote('entry?foo=1').status_code,403)
        with patch.dict(os.environ,HUB_PUBLIC_LOGIN='0'):
            self.assertEqual(self.remote('entry').status_code,403)
            self.assertEqual(self.remote('connect',method='POST',json={}).status_code,403)

    @unittest.skipUnless(shutil.which('openssl'),'OpenSSL required for temporary TLS certificate')
    def test_tls_login(self):
        crt,key=self.root/'test.crt',self.root/'test.key'
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
                        '-addext','subjectAltName=DNS:localhost','-keyout',key,'-out',crt],
                       check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(crt,key)
        ctx.num_tickets=0
        self.enterContext(patch.object(login_transport,'context',return_value=ctx))
        self.activate()
        os.environ['HUB_REGISTRATION']='invite'
        invitation=self.invite().json['code']
        for origin,name,secret,code in [(DIRECT,'admin',self.admin,403),(BACKUP,USER,secrets.token_urlsafe(),401),
                                         (DIRECT,USER,self.password,200),(BACKUP,USER,self.password,200),
                                         (BACKUP,'reader_tls',self.password,200),(DIRECT,'reader_reuse',self.password,401)]:
            client=ssl.create_default_context(cafile=str(crt))
            inp,out=ssl.MemoryBIO(),ssl.MemoryBIO()
            tls=client.wrap_bio(inp,out,server_hostname='localhost')
            channel=''
            def pump():
                nonlocal channel
                packet=dict(channel=channel,data=base64.b64encode(out.read()).decode())
                r=self.remote('connect',origin,method='POST',json=packet)
                self.assertEqual(r.status_code,200)
                self.assertNotIn(secret,repr(r.json))
                if channel:
                    self.assertEqual(self.remote('connect',origin,method='POST',json=packet).status_code,400)
                channel=r.json['channel']
                inp.write(base64.b64decode(r.json['data']))
            for _ in range(8):
                try:
                    tls.do_handshake()
                    if out.pending:pump()
                    break
                except ssl.SSLWantReadError:pump()
            self.assertEqual(json.loads(tls.read(2048))['origin'],origin)
            body=dict(username=name,password=secret)
            if name in ('reader_tls','reader_reuse'):
                body['invite']=invitation
            tls.write(login_transport.frame(body))
            pump()
            self.assertFalse(channel)
            result=json.loads(tls.read(8192))
            self.assertEqual(result.get('status',200),code)
            if code==200:
                self.assertNotIn('manage',result['routes'])
                self.assertEqual((result['account'],result['lan']),(name,LAN))
                for host,label in [(DIRECT,'direct'),(BACKUP,'backup')]:
                    auth={'Authorization':'Bearer '+result['routes'][label+'_token']}
                    self.assertEqual(self.remote('session',host,headers=auth).json['account'],name)
                self.assertEqual(self.remote('session',headers={'Authorization':'Bearer '+result['token']}).status_code,401)
            else:
                self.assertNotIn('token',result)
