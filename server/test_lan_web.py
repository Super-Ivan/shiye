"""家庭 HTTP 网页仅允许本地浏览器，配对仍由独立的 App 入口完成。"""
import os
import unittest
from unittest.mock import patch
from flask import Flask

import mobile_gateway
import test_hub
from test_hub import hub,store
from test_mobile_gateway import Listener


class LanWeb(unittest.TestCase):
    def setUp(self):
        test_hub.Contract.setUp(self)
        (store.DATA/'admin').write_text('temporary')
        self.addr='http://10.47.0.9:18445'
        self.env={'gunicorn.socket':Listener(8445)}
        self.enterContext(patch.dict(os.environ,HUB_NETWORK='10.47.0.0/24',
            HUB_WEB_HOST=self.addr[7:],HUB_PORT='28443',HUB_MOBILE_DIRECT='https://read.example.org',
            HUB_MOBILE_DIRECT_PEER='10.47.0.1'))
        self.enterContext(patch.object(Listener,'getpeername',return_value=('10.47.0.5',17000)))
        self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))

    def web(self,path='/',data=None,token='',**kwargs):
        headers={'Origin':self.addr,**kwargs.pop('headers',{})}
        if token:headers['Authorization']='Admin '+token
        return self.api.open(path,base_url=kwargs.pop('base_url',self.addr),method='GET' if data is None else 'POST',
            json=data,headers=headers,environ_overrides=kwargs.pop('env',self.env),**kwargs)

    def test_install_pair_and_revoke(self):
        with self.web() as home:
            self.assertEqual(home.status_code,200)
        self.assertEqual(self.web('/admin/releases').status_code,401)
        response=self.web('/admin/remember/login',{'password':'temporary','remember':True})
        self.assertEqual(response.status_code,200)
        self.assertFalse(response.json['remember'])
        self.assertNotIn('Set-Cookie',response.headers)
        self.assertEqual(response.json['app_origin'],'https://10.47.0.9:28443')
        key=response.json['session']
        pkg=store.DATA/'Shiye-1.2.3.apk'
        pkg.write_bytes(b'fixture')
        with patch.object(hub,'releases',store.DATA):
            self.assertEqual(self.web('/admin/releases',token=key).json['files'][0]['name'],pkg.name)
            with self.web('/admin/releases/'+pkg.name,token=key) as download:
                self.assertEqual(download.data,b'fixture')
        code=self.web('/admin/code',{},key).json['code']
        self.assertEqual(self.web('/api/v1/pair',{'code':code}).status_code,403)
        app={'gunicorn.socket':Listener(8443)}
        self.assertEqual(self.api.post('/api/v1/pair',json={'code':code},environ_overrides=app).status_code,200)
        self.assertEqual(self.web('/admin/devices',token=key,env=app).status_code,401)
        self.assertEqual(self.web('/admin/remember/logout',{},key).status_code,200)
        self.assertEqual(self.web('/admin/devices',token=key).status_code,401)

    def test_no_proxy_or_cross_origin(self):
        for addr in ('https://10.47.0.9:18445','http://read.example.org','http://bad.example.org:18445'):
            self.assertEqual(self.web(base_url=addr).status_code,403)
        for h in ('Forwarded','X-Real-Ip','CF-Connecting-IP','X-Forwarded-For','X-Forwarded-Host'):
            self.assertEqual(self.web(headers={h:'10.47.0.5'}).status_code,403)
        for ip in ('10.47.0.1','203.0.113.1','10.47.1.2'):
            with patch.object(Listener,'getpeername',return_value=(ip,2000)):
                self.assertEqual(self.web().status_code,403)

    def test_remember_in_same_browser_only(self):
        import secrets
        path='/admin/remember'
        client={'X-Shiye-Browser':secrets.token_hex(32)}
        start=hub.now()
        result=self.web(path+'/login',dict(password='temporary',remember=True),headers=client)
        self.assertTrue(result.json['remember'])
        cookie=result.headers['Set-Cookie']
        for flag in ('HttpOnly','SameSite=Strict','Max-Age=7776000','Path=/admin/remember'):
            self.assertIn(flag,cookie)
        self.assertNotIn('__Secure-',cookie)
        hub.admins.clear()
        self.assertIsNone(self.web(path,{}).json['session'])
        self.assertIsNone(self.web(path,{},headers={'X-Shiye-Browser':secrets.token_hex(32)}).json['session'])
        self.assertEqual(self.web(path,{},headers={**client,'Origin':'http://10.47.0.9:9000'}).status_code,403)
        with patch.object(hub,'now',return_value=start+89*86400):
            r=self.web(path,{},headers=client)
            self.assertTrue(r.json['session'])
            self.assertTrue(r.json['remember'])
            self.assertIn('Max-Age=7776000',r.headers['Set-Cookie'])
        with patch.object(hub,'now',return_value=start+180*86400):
            self.assertIsNone(self.web(path,{},headers=client).json['session'])

    def test_plain_logout_revokes_remembered_session(self):
        import secrets
        path='/admin/remember'
        client={'X-Shiye-Browser':secrets.token_hex(32)}
        key=self.web(path+'/login',dict(password='temporary',remember=True),headers=client).json['session']
        self.assertEqual(self.web('/admin/devices',token=key).status_code,200)
        self.assertEqual(self.web(path+'/logout',{},key,headers=client).status_code,200)
        self.assertIsNone(self.web(path,{},headers=client).json['session'])
        self.assertEqual(self.web('/admin/devices',token=key).status_code,401)
        self.assertEqual(self.web('/admin/login',{'password':'temporary'},headers={'Origin':'http://evil.invalid'}).status_code,403)
        self.assertEqual(self.web('/api/v1/session',headers=self.headers).status_code,403)
        self.assertEqual(self.web(env={'gunicorn.socket':Listener(8444)}).status_code,403)
        with patch.dict(os.environ,HUB_WEB_HOST=''):
            with patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))):
                self.assertEqual(self.web().status_code,403)
