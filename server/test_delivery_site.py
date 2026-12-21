"""认证后的实际访问线路、本站工具包和纯 HTTP 内网回环验证。"""
import hashlib
import http.client
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from flask import Flask
from werkzeug.serving import make_server
import agent_kit
import mobile_gateway
import test_governance as setup
from test_hub import hub
from test_mobile_gateway import Listener
from test_personal_http import Quiet


class Site(unittest.TestCase):
    setUp=setup.Governance.setUp
    request=setup.Governance.request
    device=setup.Governance.device
    web=setup.Governance.web

    def listen(self,env,start):
        env['gunicorn.socket']=Listener(8445)
        return hub.app(env,start)

    def test_complete_lan_delivery(self):
        with make_server('127.0.0.1',0,self.listen,request_handler=Quiet) as srv:
            addr='127.0.0.1:'+str(srv.server_port)
            origin='http://'+addr
            self.enterContext(patch.dict(os.environ,HUB_WEB_HOST=addr,HUB_NETWORK='127.0.0.1/32',
                            HUB_LOGIN_LAN='https://127.0.0.1:18443',HUB_MOBILE_DIRECT='',
                            HUB_MOBILE_BACKUP='',HUB_PUBLIC_LOGIN='0'))
            self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))
            env={'gunicorn.socket':Listener(8445)}
            header={**self.phone,'X-Shiye-LAN':'1'}
            for key in ('Cookie','Sec-Fetch-Site','Origin','Referer','X-Forwarded-For'):
                extra={'HTTP_'+key.upper().replace('-','_'):'origin'}
                r=hub.app.test_client(use_cookies=False).get('/api/v1/session',base_url=origin,environ_overrides={**env,**extra},headers=header)
                self.assertEqual(r.status_code,403,key)
            for path in ('/api/v1/mobile-config','/api/v1/console/','/api/v1/connect','/api/v1/deliver'):
                self.assertEqual(self.api.get(path,base_url=origin,environ_overrides=env,headers=header).status_code,403)
            self.assertEqual(self.api.get('/api/v1/session',base_url=origin,environ_overrides=env,
                                          headers=self.phone).status_code,403)
            self.assertEqual(self.api.get('/api/v1/session',base_url=origin,environ_overrides=env,
                                          headers=header).status_code,200)
            form=dict(agent='assistant',task='daily',name='测试日报',password=setup.MEMBER['password'])
            result=self.api.post('/api/v1/self/grants',json=form,headers=header,base_url=origin,environ_overrides=env)
            self.assertEqual(result.status_code,200)
            info=result.json
            self.assertEqual(info['delivery_mode'],'lan')
            self.assertEqual(info['connection']['origin'],origin)
            self.assertEqual(info['connection']['certificate'],'')
            self.assertNotIn('remote_origin',info['connection'])
            web=self.api.post('/admin/remember/login',json=dict(setup.MEMBER,remember=False),
                              headers={'Origin':origin},base_url=origin,environ_overrides=env)
            self.assertEqual(web.status_code,200)
            browser=self.api.get('/admin/grants',base_url=origin,
                                 headers={'Authorization':'Admin '+web.json['session']},environ_overrides=env)
            self.assertEqual(browser.status_code,200)
            self.assertEqual(browser.json['endpoint'],info['endpoint'])
            grant=dict(kind='shiye-personal-v1',grant=info['id'],**{k:info[k] for k in ('agent','task','key','endpoint')})
            server=threading.Thread(target=srv.serve_forever,daemon=True)
            server.start()
            try:
                client=http.client.HTTPConnection('127.0.0.1',srv.server_port,timeout=4)
                client.request('GET',agent_kit.PATH)
                r=client.getresponse()
                self.assertEqual(r.status,200)
                raw=r.read()
                client.close()
                self.assertEqual(hashlib.sha256(raw).hexdigest(),info['kit_sha256'])
                with tempfile.TemporaryDirectory() as td:
                    root=Path(td)
                    with ZipFile(io.BytesIO(raw)) as package:
                        self.assertEqual(set(package.namelist()),{'README.md','sample.json','agent_sender.py',
                                                                    'agent_remote.py','inbox_protocol.py'})
                        package.extractall(root)
                    for name,value in (('grant',grant),('hub',info['connection'])):
                        dest=root/(name+'.json')
                        dest.write_text(json.dumps(value))
                        dest.chmod(0o600)
                    run=subprocess.run([sys.executable,'-B','agent_sender.py','--personal-profile','grant.json',
                                '--hub-config','hub.json','--queue','daily.sqlite','--input','sample.json'],
                                cwd=root,capture_output=True,timeout=20)
                    self.assertEqual(run.returncode,0)
                    self.assertIn(b'sent',run.stdout)
            finally:
                srv.shutdown()
                server.join(3)
            rows=self.api.get('/api/v1/items?filter=following',headers=header,base_url=origin,environ_overrides=env)
            self.assertEqual(rows.status_code,200)
            self.assertIn('测试条目',''.join(item['title'] for item in rows.json['items']))
