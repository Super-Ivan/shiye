"""临时目录和内存数据库。不得读取实际身份、队列或证书。"""
from contextlib import closing
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import agent_sender as sender
import delivery_edge as edge
import inbox_protocol as wire
import test_inbox


class Endpoint(unittest.TestCase):
    env = dict(HERMES_BIND='10.22.3.4', HERMES_NETWORK='10.22.3.0/24', HERMES_PORT='21546')

    def test_strict_endpoint(self):
        self.assertEqual(wire.hermes_endpoint({}),('127.0.0.1',19546,'127.0.0.1/32'))
        for bad in [dict(HERMES_BIND='example.invalid'),dict(HERMES_BIND='10.22.3.255'),
                    dict(HERMES_BIND='10.22.4.1'),dict(HERMES_NETWORK='0.0.0.0/0'),
                    dict(HERMES_PORT='65536'),dict(HERMES_PORT='80'),dict(HERMES_PORT='19546/'),
                    dict(HERMES_BIND='8.8.8.8',HERMES_NETWORK='8.8.8.0/24')]:
            with self.subTest(bad),self.assertRaises(ValueError):
                wire.hermes_endpoint({**self.env,**bad})
        with self.assertRaises(ValueError):
            wire.hermes_endpoint(dict(HERMES_BIND='10.22.3.4'))

    def test_file_and_edge_agree(self):
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/'hermes.local.env'
            self.assertEqual(sender.lan_endpoint(path),wire.hermes_endpoint({}))
            data=''.join(f'{k}={v}\n' for k,v in self.env.items())
            for bad in ('',data+'HERMES_BIND=10.22.3.8\n',data+'UNEXPECTED=1\n'):
                path.write_text(bad,encoding='ascii')
                with self.assertRaises(ValueError):
                    sender.lan_endpoint(path)
            path.write_text(data,encoding='ascii')
            host,port,net=sender.lan_endpoint(path)
            with patch.dict(os.environ,self.env),patch.object(edge,'application') as app:
                edge.hermes()
                app.assert_called_once_with(f'{host}:{port}',net,lan=True)

    def test_no_redirect_or_target_swap(self):
        peer=b'fixture'
        profile=dict(origin=sender.LAN_TARGET,agent_id='hermes',tasks=list(sender.LAN_TASKS),
                     certificate='temporary',sha256=hashlib.sha256(peer).hexdigest())
        with patch.object(sender.ssl,'PEM_cert_to_DER_cert',return_value=peer),\
             patch.object(sender.ssl,'SSLContext') as tls,\
             patch.object(sender.http.client,'HTTPSConnection') as connect:
            with self.assertRaises(ValueError):
                sender.lan_transport(dict(profile,origin='https://other.invalid'),'hermes')
            with self.assertRaises(ValueError):
                sender.lan_transport(dict(profile,sha256='0'*64),'hermes')
            send=sender.lan_transport(profile,'hermes')
            tls.assert_called_once_with(sender.ssl.PROTOCOL_TLS_CLIENT)
            self.assertEqual(tls.return_value.minimum_version,sender.ssl.TLSVersion.TLSv1_2)
            conn=connect.return_value
            conn.sock.getpeercert.return_value=b'wrong'
            raw=wire.encode(test_inbox.sample('hermes','topics'))
            with self.assertRaises(sender.ssl.SSLError):
                send(raw,{})
            conn.request.assert_not_called()
            conn.sock.getpeercert.return_value=peer
            conn.getresponse.return_value.status=307
            self.assertEqual(send(raw,{}),(403,b''))
            conn.request.assert_called_once_with('POST',wire.PATH,raw,{})
            self.assertEqual(send(wire.encode(test_inbox.sample('hermes','region')),{}),(403,b''))
            self.assertEqual(conn.request.call_count,1)

    def test_existing_queue_cannot_change_destination(self):
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/'outbox.db'
            scope=['hermes','https://10.22.3.4:21546']
            with closing(sender.queue(path)) as db:
                sender.bind(db,'submit',scope)
                sender.add(db,wire.encode(test_inbox.sample('hermes','topics')))
            with closing(sender.queue(path)) as db:
                with self.assertRaises(sender.BindingError):
                    sender.bind(db,'submit',['hermes','https://10.22.3.5:21546'])
                sender.bind(db,'submit',scope)
                self.assertEqual(db.execute('select state from outbox').fetchall(),[('pending',)])
