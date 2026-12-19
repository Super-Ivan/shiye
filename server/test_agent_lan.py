"""局域网多身份回归。仅使用虚构任务与临时库。"""
from contextlib import closing
import hashlib
import os
from pathlib import Path
import secrets
import tempfile
import unittest
from unittest.mock import patch

import agent_sender as sender
import delivery_edge
import inbox_protocol as wire
import test_inbox
from test_hub import store


class AgentLAN(unittest.TestCase):
    setUp=test_inbox.Inbox.setUp
    call=test_inbox.Inbox.call
    post=test_inbox.Inbox.post

    def gate(self):
        def forward(headers,raw):
            return self.client.post(wire.PATH,data=raw,headers=headers)
        return delivery_edge.application('localhost','127.0.0.1/32',forward,lan=True).test_client()

    def submit(self,agent,task,secret=None):
        raw=wire.encode(test_inbox.sample(agent,task))
        headers=wire.headers(secret or self.policy[agent]['key'],agent,raw)
        return self.gate().post(wire.PATH,base_url='https://localhost',headers=headers,data=raw)

    @patch.dict(os.environ,HERMES_ONLY='1',LAN_AGENT_MODE='policy')
    def test_authorization_and_two_agents(self):
        self.policy['hermes']['tasks']['topics']=dict(name='选题')
        self.assertEqual(self.submit('hermes','topics').status_code,201)
        self.assertEqual(self.submit('hermes','region').status_code,403)
        self.assertEqual(self.submit('teleagent','github').status_code,403)
        a=self.policy['teleagent']
        a['lan']=True
        self.assertEqual(self.submit('teleagent','topics').status_code,403)
        self.assertEqual(self.submit('teleagent','github',self.policy['hermes']['key']).status_code,401)
        self.policy['bookbot']=dict(key=secrets.token_hex(32),enabled=True,lan=True,tasks={'github':dict(name='书讯')})
        for name in ('teleagent','bookbot'):
            resp=self.submit(name,'github')
            self.assertEqual(resp.status_code,201)
            self.assertTrue(wire.verify_receipt(self.policy[name]['key'],resp.json,test_inbox.sample(name,'github')))
            self.assertEqual(self.submit(name,'github').status_code,200)
        a['enabled']=False
        self.assertEqual(self.submit('teleagent','github').status_code,401)
        self.assertEqual(self.submit('bookbot','github').status_code,200)
        with store.db() as db:
            self.assertEqual(db.execute('SELECT count(*) FROM inbox_reports').fetchone()[0],3)
            self.assertEqual(db.execute('SELECT count(distinct source),count(*) FROM items').fetchone()[:],(3,6))

    @patch.dict(os.environ,HERMES_ONLY='1',LAN_AGENT_MODE='hermes')
    def test_default_closed(self):
        self.policy['teleagent']['lan']=True
        self.assertEqual(self.submit('teleagent','github').status_code,401)
        self.assertEqual(self.post(test_inbox.sample('teleagent','github'),'teleagent').status_code,403)

    def test_profile_file(self):
        with tempfile.TemporaryDirectory() as td:
            f=Path(td)/'profile.json'
            f.write_bytes(b'{}')
            self.assertEqual(sender.lan_profile(f),{})
            f.write_bytes(b' '*65536+b'{}')
            with self.assertRaises(ValueError):
                sender.lan_profile(f)
            with self.assertRaises(ValueError):
                sender.lan_profile(f.parent)

    def test_client_profile_and_queue(self):
        peer=b'fake cert'
        profile=dict(agent_id='bookbot',origin=sender.LAN_TARGET,tasks=['daily'],certificate='temporary',
                     sha256=hashlib.sha256(peer).hexdigest(),kind='agent-lan-v1')
        with patch.object(sender.ssl,'PEM_cert_to_DER_cert',return_value=peer),patch.object(sender.ssl,'SSLContext'),\
                patch.object(sender.http.client,'HTTPSConnection') as connect:
            send=sender.lan_transport(profile,'bookbot')
            for bad in ({'agent_id':'other'},{'origin':'https://other.invalid'},{'tasks':[]},
                        {'tasks':['daily','other']},{'kind':'wrong'}):
                with self.assertRaises(ValueError):
                    sender.lan_transport(dict(profile,**bad),'bookbot')
            self.assertEqual(send(wire.encode(test_inbox.sample('bookbot','other')),{}),(403,b''))
            connect.assert_not_called()
        with tempfile.TemporaryDirectory() as td,closing(sender.queue(Path(td)/'jobs.sqlite')) as db:
            sender.bind_lan(db,profile)
            for change in ({'agent_id':'other'},{'tasks':['other']},{'origin':'https://other.invalid'}):
                with self.assertRaises(sender.BindingError):
                    sender.bind_lan(db,dict(profile,**change))

    def test_independent_transport_namespace(self):
        packet=test_inbox.sample('teleagent','github')
        self.assertEqual(self.post(packet,'teleagent').status_code,201)
        self.policy['teleagent']['lan']=True
        with patch.dict(os.environ,HERMES_ONLY='1',LAN_AGENT_MODE='policy'):
            self.assertEqual(self.post(packet,'teleagent').status_code,409)
            packet['batch_id']='daily-002'
            self.assertEqual(self.post(packet,'teleagent').status_code,201)
        with store.db() as db:
            self.assertEqual(db.execute('SELECT count(distinct source) FROM items').fetchone()[0],2)

    @patch.dict(os.environ,HERMES_ONLY='1',LAN_AGENT_MODE='policy')
    def test_wrong_key_replay_and_receipt(self):
        self.policy['teleagent']['lan']=True
        packet=test_inbox.sample('teleagent','github')
        raw=wire.encode(packet)
        key=self.policy['teleagent']['key']
        headers=wire.headers(key,'teleagent',raw)
        gate=self.gate()
        def send(data):
            return gate.post(wire.PATH,base_url='https://localhost',data=data,headers=headers)
        self.assertEqual(send(raw+b' ').status_code,401)
        receipt=send(raw)
        self.assertEqual(receipt.status_code,201)
        self.assertEqual(send(raw).status_code,409)
        self.assertFalse(wire.verify_receipt(key,dict(receipt.json,counts={}),packet))
        self.assertFalse(wire.verify_receipt(self.policy['hermes']['key'],receipt.json,packet))
        self.policy['teleagent']['key']=secrets.token_hex(32)
        self.assertEqual(self.submit('teleagent','github',key).status_code,401)
        again=self.submit('teleagent','github')
        self.assertEqual(again.status_code,200)
        self.assertTrue(wire.verify_receipt(self.policy['teleagent']['key'],again.json,packet))
