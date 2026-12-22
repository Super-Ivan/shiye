"""用临时成员库和模拟私网入口验证满额登录。"""
import base64
import json
import os
import shutil
import ssl
import subprocess
import unittest
from unittest.mock import patch

import accounts
import login_transport
import mobile_access
import mobile_gateway
import test_http_networks as lan
from test_accounts import LOGIN, MEMBER, store, hub


class Recovery(unittest.TestCase):
    request=lan.Networks.request
    device=lan.Networks.device
    web=lan.Networks.web
    call=lan.Networks.call

    def setUp(self):
        lan.Networks.setUp(self)
        with store.use('alice'),store.db(True) as c:
            for _ in range(27):
                accounts.new_device(c,account_login=True)
            for name in ('expired','other','active','paired'):
                token=accounts.new_device(c,account_login=name!='paired')['token']
                key=store.digest(token)
                setattr(self,name,key)
                c.execute('INSERT INTO device_names VALUES(?,?)',(key,name))
                mobile_access.follow(c,key)
                mobile_access.config(c,key,token)
                if name!='active':
                    c.execute('UPDATE mobile_grants SET expires=? WHERE device=?',(store.now()-1,key))

    def login(self,status=429,secure=True,**fields):
        return self.call(LOGIN,lan.LOCAL,secure=secure,data=dict(MEMBER,**fields),status=status)

    def test_reclaim(self):
        self.assertNotIn('expired_devices',self.login(401,password='wrong'))
        options=self.login()['expired_devices']
        self.assertCountEqual([d['name'] for d in options],['expired','other'])
        self.assertNotIn(self.expired,repr(options))
        ticket=next(d['ticket'] for d in options if d['name']=='expired')
        self.login(401,password='wrong',reclaim=ticket)
        self.login(409,reclaim=ticket,secure=False)
        self.login(409,reclaim=ticket+'a')
        self.assertIn('token',self.login(200,reclaim=ticket))
        self.login(409,reclaim=ticket)
        with store.use('alice'),store.db() as c:
            keys={row[0] for row in c.execute('SELECT key FROM devices')}
            self.assertEqual(len(keys),32)
            self.assertNotIn(self.expired,keys)
            self.assertTrue({self.active,self.paired,self.other}<=keys)

    def test_http_and_stale(self):
        first=self.login(secure=False)['expired_devices'][0]
        with patch.object(store,'now',return_value=store.now()+301):
            self.login(409,secure=False,reclaim=first['ticket'])
        with store.use('alice'),store.db(True) as c:
            c.execute('UPDATE mobile_grants SET expires=? WHERE device=?',(store.now()+3600,getattr(self,first['name'])))
        self.login(409,secure=False,reclaim=first['ticket'])
        option,=self.login(secure=False)['expired_devices']
        self.login(200,secure=False,reclaim=option['ticket'])
        self.assertNotIn('expired_devices',self.login())

    def test_recheck_and_rollback(self):
        ticket=self.login()['expired_devices'][0]['ticket']
        self.assertIsNone(accounts.create('another',MEMBER['password']))
        self.login(409,reclaim=ticket,username='another')
        with patch.object(accounts,'new_device',side_effect=ValueError()):
            self.login(400,reclaim=ticket)
        with store.use('alice'),store.db(True) as c:
            self.assertEqual(c.execute('SELECT count(*) FROM devices').fetchone()[0],32)
            self.assertTrue(c.execute('SELECT 1 FROM mobile_grants WHERE device=?',(self.expired,)).fetchone())
            c.execute('DELETE FROM devices WHERE key=?',(self.paired,))
        self.login(409,reclaim=ticket)
        self.login(200)

    @unittest.skipUnless(shutil.which('openssl'),'OpenSSL required for temporary TLS certificate')
    def test_inner_tls(self):
        crt,key=store.DATA/'temporary.crt',store.DATA/'temporary.key'
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
                        '-addext','subjectAltName=DNS:localhost','-keyout',key,'-out',crt],
                       check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(crt,key)
        context.num_tickets=0
        self.enterContext(patch.object(login_transport,'context',return_value=context))
        self.enterContext(patch.object(login_transport,'_starts',login_transport.deque()))
        self.enterContext(patch.dict(os.environ,HUB_LOGIN_LAN='https://192.168.80.1:18443'))
        origin=mobile_gateway.origins()[0]

        def login(**fields):
            rx,tx=ssl.MemoryBIO(),ssl.MemoryBIO()
            tls=ssl.create_default_context(cafile=str(crt)).wrap_bio(rx,tx,server_hostname='localhost')
            channel=''
            def pump():
                nonlocal channel
                packet=dict(channel=channel,data=base64.b64encode(tx.read()).decode())
                response=login_transport.exchange(origin,packet,hub.remote_request)
                self.assertEqual(set(response),{'channel','data'})
                channel=response['channel']
                rx.write(base64.b64decode(response['data']))
            for _ in range(8):
                try:
                    tls.do_handshake()
                    if tx.pending:
                        pump()
                    break
                except ssl.SSLWantReadError:
                    pump()
            self.assertEqual(json.loads(tls.read(2048))['origin'],origin)
            tls.write(login_transport.frame(dict(MEMBER,**fields)))
            pump()
            self.assertFalse(channel)
            return json.loads(tls.read(16384))

        with hub.app.test_request_context('/api/v1/connect',method='POST',environ_overrides={'shiye.origin':origin}):
            ticket=login()['expired_devices'][0]['ticket']
            self.assertTrue(login(reclaim=ticket)['routes']['enabled'])
            self.assertEqual(login(reclaim=ticket)['status'],409)
