"""临时库验证个人投递的 HTTPS、跨界拒绝、撤权、桌面及恢复。"""
import base64
import hashlib
import os
import secrets
import sqlite3
from contextlib import closing
import snapshots
import shutil
import subprocess
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

from werkzeug.serving import make_server,WSGIRequestHandler
import test_governance as suite
import test_agent_grants
import test_accounts
import agent_grants
import inbox_protocol as wire
import agent_sender
from test_hub import hub,store


class Quiet(WSGIRequestHandler):
    def log(self,*args):
        pass


class PersonalHTTP(unittest.TestCase):
    request=suite.Governance.request
    web=suite.Governance.web
    device=suite.Governance.device
    def setUp(self):
        suite.Governance.setUp(self)
        self.enterContext(patch.dict(os.environ,HUB_LOGIN_LAN='https://127.0.0.1:18443'))
        self.enterContext(patch.object(hub,'connection',side_effect=lambda:dict(
            format='shiye-1',certificate='QUJD',sha256=hashlib.sha256(b'ABC').hexdigest())))
        self.password=suite.MEMBER['password']
        self.grant_path='/admin/grants'
        self.form=dict(agent='demo',task='daily',name='个人日报',password=self.password)
        self.grant=self.request(self.grant_path,self.member,self.form)
        self.path=self.grant_path+'/'+self.grant['id']
        self.raw=wire.encode(test_agent_grants.sample())

    def send(self,status=201,extra=None,base=test_accounts.BASE):
        headers=wire.headers(self.grant['key'],'demo',self.raw)
        headers['X-Shiye-Grant']=self.grant['id']
        reply=self.api.post(wire.PATH,data=self.raw,headers={**headers,**(extra or {})},base_url=base)
        self.assertEqual(reply.status_code,status)
        if status in (200,201):
            self.assertTrue(wire.verify_receipt(self.grant['key'],reply.json,wire.loads(self.raw)))

    def change(self,action):
        return self.request(self.path,self.member,dict(action=action,password=self.password))

    def test_manage_requires_password_and_reminder_respects_account(self):
        self.send()
        for action in ('pause','resume','reauthorize','reminder'):
            self.request(self.path,self.member,dict(action=action),status=400)
        self.request(self.path,self.member,dict(action='pause',password='wrong'),status=400)
        self.request(self.path,self.member,dict(action='reminder',hours=1,password=self.password),status=400)
        self.request(self.path,self.member,dict(action='reminder',hours=24,password=self.password))
        self.assertEqual(self.change('pause')['state'],'paused')
        self.send(401)
        self.change('resume')
        self.send(200)
        self.change('revoke')
        self.send(401)
        old=self.grant
        self.grant=self.change('reauthorize')
        self.assertEqual(self.grant['id'],old['id'])
        self.assertNotEqual(self.grant['key'],old['key'])
        self.assertEqual(self.grant['remind_hours'],24)
        self.send(200)
        with store.use('alice'),store.db(True) as c:
            c.execute("UPDATE sources SET last_success=? WHERE category='agent'",(store.now()-86401,))
        self.assertEqual(self.request('/api/v1/sources',self.phone)['agent_overdue'],1)
        self.change('pause')
        self.assertNotIn('agent_overdue',self.request('/api/v1/sources',self.phone))

    def test_scopes(self):
        self.request(self.grant_path,self.owner,status=403)
        self.request(self.grant_path,self.phone,status=401)
        self.request(self.grant_path,self.member,dict(self.form,password='x'),status=400)
        self.request(self.grant_path,self.member,dict(self.form,recipient='original'),status=400)
        self.assertNotIn(self.grant['key'],repr(self.request(self.grant_path,self.member)))
        self.send(403,base='http://localhost')
        self.send(400,extra={'Origin':'https://invalid.example'})
        self.send(400,extra=self.phone)
        self.send(403,extra={'Forwarded':'for=127.0.0.1'})
        self.send()
        self.send(200)
        self.request(suite.PERSON,self.owner,dict(enabled=False))
        self.send(401)
        self.request(suite.PERSON,self.owner,dict(enabled=True))
        self.send(401)

    def test_all_widget_modes_and_cache(self):
        self.send()
        api='/api/v1/'
        item,=self.request(api+'items',self.phone)['items']
        self.assertTrue(item['private_agent'])
        sid=item['source']
        self.request(api+'sources/'+str(sid)+'/edit',self.phone,
                     dict(version=0,name='个人日报',label='测试'))
        gid=self.request(api+'sources',self.phone)['group_ids']['测试']
        def visible(yes):
            for mode in ('picks','latest','group&group_id='+gid):
                reply=self.request(api+'widget/highlights?mode='+mode,self.phone)
                self.assertEqual(reply['widget_policy'],2)
                self.assertEqual([r['id'] for r in reply['items']],[item['id']] if yes else [])
            status=self.request(api+'cache/check',self.phone,dict(ids=[item['id']]))
            self.assertEqual(status['states'][item['id']]['widget'],yes)
        visible(True)
        self.change('widget_off')
        visible(False)
        self.change('widget_on')
        visible(True)
        self.change('revoke')
        visible(False)
        self.send(401)
        self.assertEqual(len(self.request(api+'items',self.phone)['items']),1)

    def test_restore_never_reactivates_grant(self):
        self.send()
        self.change('widget_on')
        root=Path(self.enterContext(tempfile.TemporaryDirectory()))
        with patch.object(snapshots,'BACKUPS',root):
            bundle=root/snapshots.household()
            snapshots.prepare(bundle,root/'restore')
        with closing(sqlite3.connect(root/'restore/accounts/alice.sqlite')) as c:
            self.assertEqual(c.execute('SELECT active,widget,salt,key_hash FROM agent_grants').fetchone(),(0,0,'',''))
            self.assertIsNone(c.execute('SELECT 1 FROM inbox_allowed').fetchone())
            self.assertEqual(c.execute('SELECT count(*) FROM items').fetchone()[0],1)
        self.send(200)

    def test_no_mobile_ingress(self):
        from flask import Flask
        from test_mobile_gateway import Listener,DIRECT
        import mobile_gateway
        with patch.dict(os.environ,HUB_MOBILE_DIRECT=DIRECT,HUB_MOBILE_BACKUP=''),patch.object(
                hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))):
            headers=wire.headers(self.grant['key'],'demo',self.raw)
            headers['X-Shiye-Grant']=self.grant['id']
            for path in (wire.PATH,'/admin/grants','/admin/profile/close'):
                r=self.api.post(path,base_url=DIRECT,headers=headers,data=self.raw,
                                environ_overrides={'gunicorn.socket':Listener(8444)})
                self.assertEqual(r.status_code,403)
        self.assertFalse(self.request('/api/v1/items',self.phone)['items'])

    def test_closure_and_restore(self):
        self.send()
        self.change('widget_on')
        self.request('/admin/profile/close',self.member,suite.MEMBER)
        new=secrets.token_urlsafe()
        self.request(suite.PERSON,self.owner,dict(restore=True,password=new))
        self.send(401)
        with store.use('alice'),store.db() as c:
            self.assertFalse(agent_grants.list_grants(c)[0]['active'])
            self.assertFalse(c.execute('SELECT 1 FROM inbox_allowed').fetchone())

    @unittest.skipUnless(shutil.which('openssl'),'temporary certificate requires openssl')
    def test_sender_uses_bound_queue_and_certificate(self):
        tmp=Path(self.enterContext(tempfile.TemporaryDirectory()))
        cert,key=tmp/'public.pem',tmp/'private.pem'
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
                        '-addext','subjectAltName=IP:127.0.0.1','-keyout',key,'-out',cert],
                       check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        der=agent_sender.ssl.PEM_cert_to_DER_cert(cert.read_text())
        with make_server('127.0.0.1',0,hub.app,ssl_context=(str(cert),str(key)),request_handler=Quiet) as server:
            t=threading.Thread(target=server.serve_forever,daemon=True)
            t.start()
            try:
                origin='https://127.0.0.1:'+str(server.server_port)
                config=dict(format='shiye-1',origin=origin,certificate=base64.b64encode(der).decode(),
                            sha256=hashlib.sha256(der).hexdigest())
                profile=dict(kind='shiye-personal-v1',agent='demo',task='daily',endpoint=origin+wire.PATH,
                             key=self.grant['key'],grant=self.grant['id'])
                with self.assertRaises(ValueError):
                    agent_sender.personal_transport(dict(profile,endpoint='https://example.org'+wire.PATH),config)
                transport=agent_sender.personal_transport(profile,config)
                db=agent_sender.queue(tmp/'q.sqlite')
                self.addCleanup(db.close)
                agent_sender.bind(db,'submit',agent_sender.personal_scope(profile,config))
                with self.assertRaises(agent_sender.BindingError):
                    agent_sender.bind(db,'submit',agent_sender.personal_scope(dict(profile,grant='b'*32),config))
                agent_sender.add(db,self.raw)
                agent_sender.flush(db,'demo',self.grant['key'],transport)
                self.assertEqual(db.execute('SELECT state FROM outbox').fetchone()[0],'sent')
                self.change('pause')
                next_data=dict(test_agent_grants.sample(),batch_id='next')
                next_data['items'][0]['id']='second'
                next_key=agent_sender.add(db,wire.encode(next_data))
                agent_sender.flush(db,'demo',self.grant['key'],transport)
                self.assertEqual(db.execute('SELECT state FROM outbox WHERE id=?',(next_key,)).fetchone()[0],'review')
                self.change('revoke')
                fresh=self.change('reauthorize')
                profile.update(key=fresh['key'],grant=fresh['id'])
                agent_sender.bind(db,'submit',agent_sender.personal_scope(profile,config))
                agent_sender.requeue(db,next_key)
                agent_sender.flush(db,'demo',profile['key'],agent_sender.personal_transport(profile,config))
                self.assertEqual(db.execute("SELECT count(*) FROM outbox WHERE state='sent'").fetchone()[0],2)
                self.assertEqual(self.request(self.grant_path,self.member)['grants'][0]['article_count'],2)
            finally:
                server.shutdown()
                t.join()
