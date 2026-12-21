"""单一公网域名与显式私网 HTTP 的个人投递，只用临时证书、虚构任务与回环。"""
import base64
from contextlib import closing
from pathlib import Path
import secrets
import shutil
import ssl
import subprocess
import tempfile
import threading
import unittest
from unittest.mock import patch

from werkzeug.serving import make_server

import agent_sender as sender
import inbox_protocol as wire
import login_transport
import test_agent_grants
import test_personal_http
import test_remote_sender as remote


@unittest.skipUnless(shutil.which('openssl'),'OpenSSL required for temporary TLS certificate')
class SingleSite(unittest.TestCase):
    login = remote.RemoteSender.login
    proxy = remote.RemoteSender.proxy
    submit = remote.RemoteSender.submit

    def setUp(self):
        remote.RemoteSender.setUp(self)
        self.config.update(origin=remote.DIRECT,remote_backup='')
        self.profile['endpoint']=remote.DIRECT+wire.PATH
        self.raw=wire.encode(test_agent_grants.sample())

    def test_domain_only_with_private_ip_certificate(self):
        status,reply=self.submit(self.raw)
        self.assertEqual(status,200)
        self.assertTrue(wire.verify_receipt(self.profile['key'],wire.loads(reply),wire.loads(self.raw)))
        self.assertEqual(self.attempts,[remote.DIRECT])
        self.failure=ssl.SSLCertVerificationError()
        with self.assertRaises(ssl.SSLError):
            self.submit(self.raw)
        self.assertEqual(self.attempts,[remote.DIRECT]*2)

    def test_pin_still_required(self):
        with self.assertRaises(ValueError):
            self.submit(self.raw,dict(self.config,sha256='0'*64))
        self.assertFalse(self.attempts)
        # 用相同密钥签发同名但不同序列号的受信证书，必须在交付前被精确固定拦下。
        self.replace_certificate('1')
        with self.assertRaises(ssl.SSLError):
            self.submit(self.raw)

    def replace_certificate(self,days):
        path,key=self.root/'changed.pem',self.root/'test.key'
        subprocess.run(['openssl','x509','-in',self.root/'test.crt','-signkey',key,
                        '-set_serial','33','-days',days,'-out',path],
                       check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(path,key)
        ctx.num_tickets=0
        self.enterContext(patch.object(login_transport,'context',return_value=ctx))
        return ssl.PEM_cert_to_DER_cert(path.read_text())

    def test_expired_even_when_pin_matches(self):
        der=self.replace_certificate('0')
        self.config.update(certificate=base64.b64encode(der).decode(),sha256=wire.digest(der))
        with self.assertRaises(ssl.SSLCertVerificationError) as error:
            self.submit(self.raw)
        self.assertEqual(error.exception.verify_code,10)

    def test_other_site_does_not_relax_hostname(self):
        with self.assertRaises(ssl.SSLCertVerificationError):
            self.submit(self.raw,dict(self.config,remote_origin=remote.BACKUP))


class PlainSite(unittest.TestCase):
    def setUp(self):
        self.secret=secrets.token_hex(32)
        self.grant=secrets.token_hex(16)
        self.raw=wire.encode(test_agent_grants.sample())
        self.origin='http://127.0.0.1:18445'

    def transport(self,site,remote_mode=False,endpoint=None,**changes):
        config=dict(format='shiye-1',origin=site,certificate='',sha256='')
        config.update(changes)
        profile=dict(kind='shiye-personal-v1',agent='demo',task='daily',grant=self.grant,
                     key=self.secret,endpoint=endpoint or site+wire.PATH)
        return sender.personal_transport(profile,config,remote=remote_mode)

    def test_private_addresses_and_rejections(self):
        for host in ('127.0.0.1','10.15.0.1','172.16.0.1','172.31.255.254','192.168.0.1'):
            self.transport('http://'+host+':443')
        for host in ('127.0.0.2','0.0.0.0','100.64.0.1','172.32.0.1','172.15.0.1','169.254.1.2',
                     '192.169.0.1','example.org','[::1]','127.1','8.8.8.8','user@127.0.0.1'):
            with self.subTest(host=host),self.assertRaises(ValueError):
                self.transport('http://'+host+':8443')
        for site in ('http://127.0.0.1','http://127.0.0.1:0','http://127.0.0.1:65536',
                     self.origin+'/',self.origin+'?a',self.origin+'#a',self.origin+'\n'):
            with self.assertRaises(ValueError):
                self.transport(site)
        for change in (dict(remote_mode=True),dict(certificate='anything'),dict(sha256='0'*64),
                       dict(endpoint=self.origin+'/other'),dict(remote_origin=remote.DIRECT),
                       dict(remote_backup=remote.BACKUP)):
            with self.assertRaises(ValueError):
                self.transport(self.origin,**change)

    def test_loopback_signature_receipt_and_redirect(self):
        calls=[]
        def receiver(env,start):
            raw=env['wsgi.input'].read(int(env['CONTENT_LENGTH']))
            signature=wire.signature(self.secret,'demo',env['HTTP_X_AGENT_TIME'],env['HTTP_X_AGENT_NONCE'],raw)
            calls.append((env['REQUEST_METHOD'],env['PATH_INFO'],env['HTTP_X_SHIYE_GRANT']==self.grant,
                          env['HTTP_X_AGENT_SIGNATURE']==signature))
            data=wire.loads(raw)
            receipt=dict(receipt_id=wire.receipt_id(data),batch_id=data['batch_id'],sha256=wire.digest(raw))
            receipt['proof']=wire.sign_receipt(self.secret,receipt)
            if len(calls)==2:
                receipt['proof']='0'*64
            if len(calls)>2:
                start('307 Temporary Redirect',[('Location','https://other.example.org/')])
                return [b'']
            start('201 Created',[('Content-Type','application/json')])
            return [wire.encode(receipt)]

        with make_server('127.0.0.1',0,receiver,request_handler=test_personal_http.Quiet) as server:
            t=threading.Thread(target=server.serve_forever,daemon=True)
            t.start()
            try:
                send=self.transport('http://127.0.0.1:'+str(server.server_port))
                self.assertEqual(send(wire.encode(dict(wire.loads(self.raw),task_id='other')),{}),(403,b''))
                with tempfile.TemporaryDirectory() as root:
                    for n,expected in enumerate(('sent','pending','review')):
                        with closing(sender.queue(Path(root)/f'{n}.sqlite')) as db:
                            sender.add(db,self.raw)
                            self.assertEqual(sender.flush(db,'demo',self.secret,send),{expected:1})
                self.assertEqual(calls,[('POST',wire.PATH,True,True)]*3)
            finally:
                server.shutdown()
                t.join()
