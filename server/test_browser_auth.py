"""仅使用一次性数据与虚构口令测试浏览器授权。"""
import os
import secrets
import unittest
from unittest.mock import patch
import test_hub
import browser_auth as auth
from test_hub import hub,store

BASE='https://localhost'
LOGIN='/admin/remember/login'


class TestBrowser(unittest.TestCase):
    def setUp(self):
        test_hub.Contract.setUp(self)
        self.env=patch.dict(os.environ,HUB_BROWSER_DIR=str(store.DATA.parent/(store.DATA.name+'/sessions')))
        self.env.start()
        self.addCleanup(self.env.stop)
        self.password=secrets.token_urlsafe(18)
        (store.DATA/'admin').write_text(self.password)
        hub.attempts.clear()
        self.addCleanup(hub.attempts.clear)

    def request(self,path=auth.PATH,body=None,client=None,key=None,origin=BASE):
        headers={'Origin':origin}
        if key:
            headers['Authorization']='Admin '+key
        return (client or self.api).post(path,json=body or {},headers=headers,base_url=BASE)

    def login(self,client=None,remember=True):
        return self.request(LOGIN,dict(password=self.password,remember=remember),client=client)

    def test_remember_and_revoke(self):
        response=self.login()
        cookie=response.headers['Set-Cookie']
        for value in ('HttpOnly','Secure','SameSite=Strict','Path=/admin/remember','Max-Age=7776000'):
            self.assertIn(value,cookie)
        self.assertNotIn(self.password,auth.file().read_text())
        self.assertNotIn(self.api.get_cookie(auth.COOKIE,path=auth.PATH).value,auth.file().read_text())
        second=hub.app.test_client()
        second_key=self.login(second).json['session']
        self.assertEqual(self.request(origin='https://localhost:18080').status_code,403)
        hub.admins.clear()
        with patch.object(hub,'browser_seed',secrets.token_bytes(32)):
            key=self.request().json['session']
            self.assertTrue(key)
            self.assertNotEqual(key,response.json['session'])
            self.assertTrue(self.request(auth.PATH+'/logout',key=key).json['ok'])
            self.assertIsNone(self.request().json['session'])
            second_key=self.request(client=second).json['session']
            self.assertTrue(second_key)
            a=self.login().json['session']
            self.assertTrue(self.request(auth.PATH+'/revoke',key=a).json['ok'])
            self.assertIsNone(self.request(client=second).json['session'])
            self.assertEqual(second.get('/admin/sync',headers={'Authorization':'Admin '+second_key}).status_code,401)

    def test_change_and_devices(self):
        key=self.login().json['session']
        other=hub.app.test_client()
        old=self.login(other).json['session']
        code=hub.make_code()
        def change(current,new):
            return self.request(auth.PATH+'/password',dict(current=current,password=new,confirmation=new),key=key)
        self.assertEqual(change('wrong','abcdef').status_code,403)
        self.assertEqual(change(self.password,'12345').status_code,400)
        self.assertEqual(change(self.password,'测试密码六位').status_code,200)
        self.assertTrue(auth.credential().startswith(auth.PREFIX))
        self.assertNotIn('测试密码六位',auth.credential())
        self.assertEqual(self.login().status_code,401)
        self.assertIsNone(self.request(client=other).json['session'])
        self.assertEqual(other.get('/admin/sync',headers={'Authorization':'Admin '+old}).status_code,401)
        self.assertEqual(self.api.post('/api/v1/pair',json={'code':code}).status_code,401)
        self.assertEqual(self.api.get('/api/v1/items',headers=self.headers).status_code,200)
        self.password='测试密码六位'
        self.assertEqual(self.login().status_code,200)

    def test_temporary_and_expiry(self):
        response=self.login(remember=False)
        self.assertNotIn('Max-Age',response.headers['Set-Cookie'])
        start=hub.now()
        with patch.object(hub,'now',return_value=start+14402):
            self.assertIsNone(self.request().json['session'])
        self.login()
        with patch.object(hub,'now',return_value=start+80*86400):
            self.assertTrue(self.request().json['session'])
        with patch.object(hub,'now',return_value=start+95*86400):
            self.assertTrue(self.request().json['session'])
        with patch.object(hub,'now',return_value=start+190*86400):
            self.assertIsNone(self.request().json['session'])

