"""在回环测试客户端上核验个人异地发送。外层模拟两条代理，内层使用临时 TLS 证书。"""
import base64
from contextlib import closing
import os
import shutil
import ssl
import subprocess
import unittest
from unittest.mock import patch
from flask import Flask

import test_login_transport as setup
from test_login_transport import USER, LAN, DIRECT, BACKUP, Listener
from test_hub import hub,store
import test_agent_grants
import agent_grants
import agent_sender
import agent_remote
import inbox_protocol as wire
import login_transport
import mobile_gateway


class Origins(unittest.TestCase):
    def test_remote_settings(self):
        self.assertEqual(agent_remote.origin(DIRECT),('reader.example.org',443))
        for value in ('','https://127.0.0.1','http://reader.example.org',DIRECT+'/other',
                      DIRECT+'#part',DIRECT+'?test=1',DIRECT+':443',DIRECT+':65536',
                      'https://user@reader.example.org',DIRECT+'\n',None):
            with self.subTest(value=value),self.assertRaises(ValueError):
                agent_remote.origin(value)


@unittest.skipUnless(shutil.which('openssl'),'OpenSSL required for temporary TLS certificate')
class RemoteSender(unittest.TestCase):
    login=setup.Split.login

    def setUp(self):
        self.enterContext(patch.object(store,'DATA',store.DATA))
        setup.Split.setUp(self)
        os.environ.update(HUB_MOBILE_HTTP='1',HUB_PUBLIC_DELIVERY='1')
        self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))
        crt,key=self.root/'test.crt',self.root/'test.key'
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1','-subj','/CN=localhost',
                        '-addext','subjectAltName=IP:127.0.0.1','-keyout',key,'-out',crt],
                       check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(crt,key)
        ctx.num_tickets=0
        self.enterContext(patch.object(login_transport,'context',return_value=ctx))
        der=ssl.PEM_cert_to_DER_cert(crt.read_text())
        self.config=dict(format='shiye-1',origin=LAN,certificate=base64.b64encode(der).decode(),
                         sha256=wire.digest(der),remote_origin=DIRECT,remote_backup=BACKUP)
        with store.use(USER),store.db(True) as c:
            row=agent_grants.create(c,'demo','daily','虚构投递')
        self.profile=dict(kind='shiye-personal-v1',agent='demo',task='daily',endpoint=LAN+wire.PATH,
                          grant=row['id'],key=row['key'])
        self.attempts=[]
        self.sizes=[]
        self.failure=None
        self.drop_after=False
        self.enterContext(patch.object(agent_remote.http.client,'HTTPSConnection',self.proxy))

    def proxy(self,host,port,*,context,timeout):
        self.assertTrue(context.check_hostname)
        self.assertEqual(context.verify_mode,ssl.CERT_REQUIRED)
        origin='https://'+host+(':'+str(port) if port!=443 else '')
        self.assertIn(origin,(DIRECT,BACKUP))
        suite=self

        class Proxy:
            def connect(self):
                suite.attempts.append(origin)
                if origin==DIRECT and suite.failure:
                    raise suite.failure

            def request(self,method,path,body,headers):
                suite.assertEqual((method,path),('POST','/api/v1/deliver'))
                suite.assertEqual(set(headers),{'Content-Type','Cache-Control'})
                packet=wire.loads(body)
                suite.assertEqual(set(packet),{'channel','data'})
                suite.assertLessEqual(len(body),1024*1024)
                suite.sizes.append(len(body))
                encrypted=base64.b64decode(packet['data'])
                for private in [b'fixture-title',suite.profile['grant'].encode(),suite.profile['key'].encode()]:
                    suite.assertFalse(private in body or private in encrypted)
                res=suite.api.post(path,data=body,headers=headers,base_url=origin.replace('https:','http:'),
                                   environ_overrides={'gunicorn.socket':Listener(8444)})
                self.res=res
                self.status=res.status_code
                if suite.drop_after and self.status==200 and not res.json['channel']:
                    raise ConnectionResetError()

            def getresponse(self):
                return self

            def getheader(self,name,default):
                return self.res.headers.get(name,default)

            def read(self,limit):
                return self.res.data[:limit]

            def close(self):
                pass
        return Proxy()

    def submit(self,raw,config=None):
        send=agent_sender.personal_transport(self.profile,config or self.config,remote=True)
        return send(raw,wire.headers(self.profile['key'],'demo',raw))

    def test_remote_large_receipt_and_queue(self):
        data=dict(test_agent_grants.sample(),title='fixture-title',
                  items=[dict(id=str(i),title='fixture-title',revision=1,body='z'*63900) for i in range(8)])
        raw=wire.encode(data)
        self.assertGreater(len(raw),500000)
        self.assertLess(len(raw),wire.LIMIT)
        send=agent_sender.personal_transport(self.profile,self.config,remote=True)
        with closing(agent_sender.queue(self.root/'queue.db')) as db:
            agent_sender.bind(db,'submit',agent_sender.personal_scope(self.profile,self.config))
            agent_sender.add(db,raw)
            result=agent_sender.flush(db,'demo',self.profile['key'],send)
            self.assertEqual(result,{'sent':1})
        self.assertEqual(self.attempts,[DIRECT])
        self.assertGreater(max(self.sizes),700000)
        self.failure=TimeoutError()
        status,reply=self.submit(raw)
        self.assertEqual(status,200)
        self.assertTrue(wire.verify_receipt(self.profile['key'],wire.loads(reply),data))
        self.assertEqual(self.attempts,[DIRECT,DIRECT,BACKUP])
        with store.use(USER),store.db() as c:
            self.assertEqual(c.execute('SELECT count(*) FROM inbox_reports').fetchone()[0],1)
            self.assertEqual(c.execute('SELECT count(*) FROM items').fetchone()[0],8)

    def test_no_insecure_fallback(self):
        raw=wire.encode(test_agent_grants.sample())
        self.failure=ssl.SSLCertVerificationError()
        with self.assertRaises(ssl.SSLError):
            self.submit(raw)
        self.assertEqual(self.attempts,[DIRECT])
        self.failure=None
        with patch.dict(os.environ,HUB_PUBLIC_DELIVERY='0'):
            self.assertEqual(self.submit(raw)[0],403)
        self.assertEqual(self.attempts,[DIRECT,DIRECT])
        self.drop_after=True
        with self.assertRaises(ConnectionResetError):
            self.submit(raw)
        self.assertEqual(self.attempts,[DIRECT]*3)

    def test_scoped_key_and_remote_config(self):
        raw=wire.encode(test_agent_grants.sample())
        for config in (dict(self.config,remote_origin=''),dict(self.config,remote_backup=DIRECT),
                       dict(self.config,sha256='0'*64)):
            with self.assertRaises(ValueError):
                self.submit(raw,config)
        self.assertEqual(self.submit(wire.encode(dict(test_agent_grants.sample(),task_id='unknown')))[0],403)
        self.assertFalse(self.attempts)
        with store.use(USER),store.db(True) as c:
            agent_grants.change(c,self.profile['grant'],'revoke')
        self.assertEqual(self.submit(raw)[0],401)
        self.assertEqual(self.attempts,[DIRECT])
