"""只用虚构 Agent 和 Flask 测试客户端，不触碰部署。"""
import os
import unittest
from unittest.mock import patch

import agent_sender
import delivery_edge
import inbox_protocol as wire
import test_inbox


class Hermes(unittest.TestCase):
    setUp=test_inbox.Inbox.setUp
    call=test_inbox.Inbox.call
    post=test_inbox.Inbox.post

    def test_lan_boundary(self):
        origin=agent_sender.LAN_TARGET
        forwarded=[]
        def accept(h,b):
            forwarded.append(h)
            return self.client.post(wire.PATH,data=b,headers=h)
        gate=delivery_edge.application('192.168.0.42:19546','192.168.0.0/24',accept,lan=True).test_client(use_cookies=False)
        self.policy['hermes']['tasks']['topics']=dict(name='选题',widget=True)
        def send(name='hermes',task='topics',host=origin,ip='192.168.0.30',extra=None):
            packet=test_inbox.sample(name,task)
            raw=wire.encode(packet)
            headers=wire.headers(self.policy[name]['key'],name,raw)
            return gate.post(wire.PATH,data=raw,base_url=host,headers={**headers,**(extra or {})},
                             environ_base={'REMOTE_ADDR':ip})
        for h in ['X-Forwarded-For','X-Real-IP','Forwarded','CF-Access-Client-Id','Cookie','Authorization','Origin']:
            self.assertEqual(send(extra={h:'fixture'}).status_code,403)
        self.assertEqual(send(host=origin.replace('https:','http:')).status_code,403)
        self.assertEqual(send(host='https://agent.example.com').status_code,403)
        self.assertEqual(send(ip='192.168.1.5').status_code,403)
        self.assertEqual(send('teleagent','github').status_code,401)
        self.assertFalse(forwarded)
        with patch.dict(os.environ,HERMES_ONLY='1'):
            self.assertEqual(send(task='region').status_code,403)
            self.assertEqual(send().status_code,201)
            self.assertEqual(send().status_code,200)
            self.assertEqual(len(self.call('widget/highlights').json['items']),2)
            self.assertEqual(self.post(test_inbox.sample('teleagent','github'),'teleagent').status_code,403)

    def test_refuse_bad_profile(self):
        record={'agent_id':'hermes','origin':agent_sender.LAN_TARGET,'tasks':list(agent_sender.LAN_TASKS),
                'certificate':'bad','sha256':'0'*64}
        with patch('agent_sender.http.client.HTTPSConnection') as conn:
            for overrides in [{'tasks':['region']},{'origin':'http://192.168.0.42:19546'},{}]:
                with self.assertRaises(ValueError):
                    agent_sender.lan_transport(dict(record,**overrides),'hermes')
            conn.assert_not_called()

