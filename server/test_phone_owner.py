"""隔离手机账号合同。无外部连接，所有授权仅存在临时目录。"""
import base64
import hashlib
import io
import json
import os
import shutil
import ssl
import subprocess
import unittest
from unittest.mock import patch
import zipfile

import accounts
import login_transport
import mobile_access
import mobile_export
import test_account_reading as fixture
import test_login_transport as setup
import throttle
from test_hub import hub,store
from test_mobile_gateway import DIRECT,BACKUP,Listener
from flask import Flask
import mobile_gateway


class PhoneOwner(unittest.TestCase):
    login=setup.Split.login
    deliver=fixture.AccountReading.deliver
    upload=fixture.AccountReading.upload
    signed=fixture.AccountReading.signed

    def setUp(self):
        fixture.AccountReading.setUp(self)
        self.enterContext(patch.dict(os.environ,HUB_MOBILE_SELF='all'))
        self.enterContext(patch.object(throttle,'_recent',{}))
        self.enterContext(patch.object(login_transport,'_reads',{}))
        self.enterContext(patch.object(mobile_export,'_pending',None))
        self.addCleanup(self.close_export)
        self.auth={'Authorization':'Bearer '+self.user['token']}

    def close_export(self):
        if mobile_export._pending:
            mobile_export._pending.close()

    def inner(self,path,body=None,code=200,credential=None,origin=DIRECT):
        with hub.app.test_request_context('/api/v1/connect',method='POST',
                        environ_overrides={'shiye.origin':origin,'shiye.connect':True}):
            response=hub.remote_request(dict(method='POST' if body is not None else 'GET',
                path='self/'+path,credential=credential or self.first,body=body or {}))
            self.assertEqual(response.get('status',200),code)
            return response

    def test_public_web_isolated(self):
        with patch.dict(os.environ,HUB_PUBLIC_CONSOLE='1'):
            path='/api/v1/console/'
            def req(tail='',origin=DIRECT,**kwargs):
                return self.api.open(path+tail,base_url=origin.replace('https:','http:'),
                     environ_overrides={'gunicorn.socket':Listener(8444)},**kwargs)
            with req(headers={'Sec-Fetch-Site':'cross-site','Sec-Fetch-Mode':'navigate'}) as r:
                self.assertEqual(r.status_code,200)
            headers={'X-Shiye-Console':'1','Origin':DIRECT}
            body=dict(username='admin',password=self.admin,remember=True)
            def login(h):
                return req('admin/remember/login',headers=h,method='POST',json=body)
            self.assertEqual(login({'Origin':DIRECT}).status_code,403)
            self.assertEqual(login(dict(headers,Origin=BACKUP)).status_code,403)
            session=login(headers)
            self.assertEqual(session.status_code,200)
            self.assertIn('Secure;',session.headers['Set-Cookie'])
            auth={'Authorization':'Admin '+session.json['session']}
            api={**auth,'X-Shiye-Console':'1'}
            self.assertEqual(req('admin/accounts',headers=api).status_code,200)
            with patch('source_health._healthy',return_value=False):
                self.assertEqual(req('admin/source-health',headers=api).status_code,200)
                self.assertEqual(req('admin/source-health',headers=api,method='POST',json={}).status_code,403)
                self.assertEqual(req('admin/source-health',headers=api,origin=BACKUP).status_code,401)
            self.assertEqual(req('admin/accounts',origin=BACKUP,headers=api).status_code,401)
            self.assertEqual(self.api.get('/admin/accounts',headers=auth,base_url=setup.LAN).status_code,401)
            for denied in ('admin/grants','admin/connection','api/v1/items','admin/profile','admin/devices'):
                self.assertEqual(req(denied,headers=api).status_code,403)
        self.assertEqual(req(headers=api).status_code,403)

    def test_large_chunk_count(self):
        with patch.object(mobile_export,'CHUNK',28):
            data=self.inner('profile/export',dict(password=self.password))
            count=1
            while data['cursor']:
                data=self.inner('profile/export',dict(cursor=data['cursor']))
                count+=1
            self.assertGreater(count,40)

    def test_public_single_hostname(self):
        with patch.dict(os.environ,HUB_MOBILE_BACKUP='',HUB_PUBLIC_ONLY='1',HUB_LOGIN_LAN=''),patch.object(
                hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))),patch.object(
                hub,'connection',return_value={'certificate':'demo'}):
            r=self.api.get('/api/v1/entry',base_url=DIRECT.replace('https:','http:'),
                           environ_overrides={'gunicorn.socket':Listener(8444)})
            self.assertTrue(r.json['public_only'])
            self.assertEqual(r.json['certificate'],'demo')
            with hub.app.test_request_context():
                first=hub.reader_login(dict(username=setup.USER,password=self.password),True)
                self.assertEqual(first['lan'],DIRECT)
                self.assertTrue(first['routes']['public_only'])
                self.assertEqual(hub._delivery()['delivery_mode'],'unavailable')
                with patch.dict(os.environ,HUB_PUBLIC_DELIVERY='1'):
                    self.assertEqual(hub._inbox_endpoint(),DIRECT+'/inbox/v1/submit')
            self.assertEqual(self.inner('profile',credential=first['routes']['direct_token'])['username'],setup.USER)

    def test_backup_delivery_and_download_scope(self):
        import agent_kit
        with patch.dict(os.environ,HUB_PUBLIC_DELIVERY='1'),patch.object(
                hub,'connection',side_effect=lambda:dict(format='shiye-1',certificate='QUJD',sha256=hashlib.sha256(b'ABC').hexdigest())):
            result=self.inner('grants',dict(agent='visitor',task='test',name='Test',password=self.password),
                              credential=self.routes['backup_token'],origin=BACKUP)
            self.assertEqual(result['connection']['origin'],BACKUP)
            self.assertEqual(result['endpoint'],BACKUP+'/inbox/v1/submit')
            self.assertEqual(result['connection']['remote_origin'],BACKUP)
            self.assertNotIn(DIRECT,repr(result))
            self.assertNotIn(setup.LAN,repr(result))
            for origin in (DIRECT,BACKUP):
                def get(path,**kw):
                    return self.api.get(path,base_url=origin.replace('https:','http:'),
                                environ_overrides={'gunicorn.socket':Listener(8444)},**kw)
                response=get(agent_kit.PATH)
                self.assertEqual(response.status_code,200)
                self.assertEqual(hashlib.sha256(response.data).hexdigest(),result['kit_sha256'])
                self.assertNotIn(result['key'].encode(),response.data)
                self.assertEqual(get(agent_kit.PATH+'?x=1').status_code,403)
                self.assertEqual(get(agent_kit.PATH,headers=self.auth).status_code,403)
                with patch.dict(os.environ,HUB_PUBLIC_DELIVERY='0'):
                    self.assertEqual(get(agent_kit.PATH).status_code,403)

    def test_device_scope_and_site_policy(self):
        self.assertEqual(self.inner('profile')['username'],setup.USER)
        self.assertEqual(self.api.get('/api/v1/self/profile',headers=self.auth,base_url=setup.LAN).status_code,200)
        self.assertEqual(self.api.get('/api/v1/self/profile',headers=self.headers,base_url=setup.LAN).status_code,403)
        self.assertEqual(self.api.get('/api/v1/self/profile',headers=self.auth).status_code,403)
        self.assertEqual(self.signed('self/profile').status_code,403)
        self.inner('../admin/accounts',code=403)
        self.inner('profile',credential=self.routes['backup_token'],code=401)
        self.inner('profile/close',dict(username=setup.USER,password=self.password),403)
        with patch.dict(os.environ,HUB_MOBILE_SELF='data'):
            self.inner('profile')
            self.inner('grants',code=403)
        with patch.dict(os.environ,HUB_MOBILE_SELF='off'):
            self.inner('profile',code=403)
        with store.use(setup.USER),store.db(True) as c:
            mobile_access.authorize(c,store.digest(self.user['token']),[2])
            config=mobile_access.config(c,store.digest(self.user['token']),self.user['token'])
        self.inner('profile',credential=config['direct_token'],code=401)

    def test_export_chunks_bound_to_device(self):
        self.enterContext(patch.object(mobile_export,'CHUNK',333))
        self.inner('profile/export',dict(password='wrong'),400)
        data=self.inner('profile/export',dict(password=self.password))
        out=bytearray(base64.b64decode(data['chunk']))
        cursor=data['cursor']
        self.assertTrue(cursor)
        second=self.api.post('/api/v1/login',base_url=setup.LAN,
            json=dict(username=setup.USER,password=self.password)).json
        other={'Authorization':'Bearer '+second['token']}
        def get(headers):
            return self.api.post('/api/v1/self/profile/export',base_url=setup.LAN,
                                 headers=headers,json={'cursor':cursor})
        self.assertEqual(get(other).status_code,410)
        while data['cursor']:
            data=self.inner('profile/export',dict(cursor=data['cursor']))
            out.extend(base64.b64decode(data['chunk']))
        self.assertEqual(get(self.auth).status_code,410)
        self.assertEqual(len(out),data['size'])
        self.assertEqual(hashlib.sha256(out).hexdigest(),data['sha256'])
        with zipfile.ZipFile(io.BytesIO(out)) as z:
            self.assertIsNone(z.testzip())
            self.assertIn(b'individual',z.read('articles.jsonl'))
            for secret in (self.password,self.first,self.user['token']):
                self.assertNotIn(secret.encode(),b''.join(z.read(name) for name in z.namelist()))

    def test_export_limits_and_revocation(self):
        with patch.object(mobile_export,'MAX_SIZE',10):
            self.inner('profile/export',dict(password=self.password),413)
        with patch.object(mobile_export,'CHUNK',10):
            cursor=self.inner('profile/export',dict(password=self.password))['cursor']
        with store.use(setup.USER),store.db(True) as c:
            c.execute('DELETE FROM devices WHERE key=?',(store.digest(self.user['token']),))
        self.inner('profile/export',dict(cursor=cursor),401)

    def test_confirm_closure(self):
        self.assertIsNone(accounts.create('newuser',self.password))
        with hub.app.test_request_context():
            user=hub.reader_login(dict(username='newuser',password=self.password),True)
        cred=user['routes']['direct_token']
        self.inner('profile/close',dict(username=setup.USER,password=self.password),400,cred)
        self.inner('profile/close',dict(username='newuser',password='wrong'),400,cred)
        self.assertTrue(self.inner('profile/close',dict(username='newuser',password=self.password),200,cred)['ok'])
        self.inner('profile',code=401,credential=cred)
        self.inner('profile')

    @unittest.skipUnless(shutil.which('openssl'),'temporary TLS certificate')
    def test_grant_and_connection(self):
        self.enterContext(patch.dict(os.environ,HUB_PUBLIC_DELIVERY='1'))
        crt,key=self.root/'test.crt',self.root/'test.key'
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
                        '-keyout',key,'-out',crt],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        self.enterContext(patch.object(hub,'public_cert',crt))
        form=dict(agent='newsbot',task='daily',name='test',password=self.password)
        self.inner('grants',dict(form,password='wrong'),400)
        self.inner('grants',dict(form,recipient='other'),400)
        self.assertEqual(self.signed('self/grants').status_code,403)
        created=self.inner('grants',form)
        self.assertEqual(created['delivery_mode'],'remote')
        self.assertEqual(created['connection']['origin'],DIRECT)
        self.assertEqual(created['connection']['remote_origin'],DIRECT)
        self.assertNotIn('remote_backup',created['connection'])
        self.assertNotIn(setup.LAN,repr(created))
        self.assertEqual(created['kit_sha256'],hub.agent_kit.bundle()[1])
        self.assertEqual(created['endpoint'],created['connection']['origin']+'/inbox/v1/submit')
        self.assertEqual(hashlib.sha256(base64.b64decode(created['connection']['certificate'])).hexdigest(),
                         created['connection']['sha256'])
        self.assertNotIn(created['key'],repr(self.inner('grants')))
        path='grants/'+created['id']
        new=self.inner(path,dict(action='rotate',password=self.password))
        self.assertNotEqual(created['key'],new['key'])
        self.inner(path,dict(action='rotate'),400)
        with patch.dict(os.environ,HUB_PUBLIC_DELIVERY='0'):
            self.assertEqual(self.inner('grants')['delivery_mode'],'unavailable')
            self.inner(path,dict(action='rotate',password=self.password),403)
            self.assertTrue(self.inner('grants')['grants'][0]['active'])
        self.assertTrue(self.inner(path,dict(action='widget_on'))['widget'])
        self.assertFalse(self.inner(path,dict(action='revoke'))['active'])
        self.inner(path,dict(action='reauthorize'),400)
        with patch.dict(os.environ,HUB_PUBLIC_DELIVERY='0'):
            self.inner(path,dict(action='reauthorize',password=self.password),403)
        renewed=self.inner(path,dict(action='reauthorize',password=self.password))
        self.assertEqual(renewed['id'],created['id'])
        self.assertNotEqual(renewed['key'],new['key'])
        self.assertNotIn(setup.LAN,repr(renewed))
        self.assertEqual(self.inner(path,dict(action='pause',password=self.password))['state'],'paused')
        self.inner(path,dict(action='resume'),400)
        self.assertEqual(self.inner(path,dict(action='resume',password=self.password))['state'],'active')

    @unittest.skipUnless(shutil.which('openssl'),'temporary TLS certificate')
    def test_warm_read_rechecks_and_rotates(self):
        crt,key=self.root/'test.crt',self.root/'test.key'
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
                        '-addext','subjectAltName=DNS:localhost','-keyout',key,'-out',crt],
                       check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(crt,key)
        ctx.num_tickets=0
        self.enterContext(patch.object(login_transport,'context',return_value=ctx))
        inp,out=ssl.MemoryBIO(),ssl.MemoryBIO()
        tls=ssl.create_default_context(cafile=str(crt)).wrap_bio(inp,out,server_hostname='localhost')
        channel=''
        def send():
            nonlocal channel
            with hub.app.test_request_context(environ_overrides={'shiye.origin':DIRECT,'shiye.connect':True}):
                packet=login_transport.exchange(DIRECT,dict(channel=channel,data=base64.b64encode(out.read()).decode()),hub.remote_request)
            channel=packet['channel']
            inp.write(base64.b64decode(packet['data']))
        for _ in range(8):
            try:
                tls.do_handshake()
                if out.pending:send()
                break
            except ssl.SSLWantReadError:send()
        self.assertEqual(json.loads(tls.read(2048))['read_reuse'],1)
        data=dict(path='account/items?limit=1',method='GET',credential=self.first,body={},reuse=True)
        def read():
            tls.write(login_transport.frame(data))
            send()
            return json.loads(tls.read(16384))
        self.assertTrue(read()['items'])
        previous=channel
        self.assertTrue(read()['items'])
        self.assertNotEqual(channel,previous)
        self.assertEqual(login_transport.exchange(DIRECT,dict(channel=previous,data='YQ=='),None)[1],410)
        with store.use(setup.USER),store.db(True) as c:
            mobile_access.authorize(c,store.digest(self.user['token']),[])
        self.assertEqual(read()['status'],401)
        self.assertEqual(channel,'')
