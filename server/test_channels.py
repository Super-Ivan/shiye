"""隔离的入口、Access 和邮件回归。所有服务账号、邮件和网络响应均为虚构。"""
import copy
import os
from contextlib import closing
from pathlib import Path
import secrets
import time
import unittest
from unittest.mock import patch

import agent_mail as mail
import agent_sender as sender
import delivery_edge
import inbox_protocol as wire
import test_inbox
import store


class Folder:
    def __init__(self,rows):
        self.rows=rows
        self.calls=[]

    def select(self,name,readonly):
        assert readonly and name=='Shiye-Demo'
        return 'OK',[]

    def response(self,key):
        assert key=='UIDVALIDITY'
        return key,[b'1']

    def uid(self,command,*args):
        if command=='SEARCH':
            assert args[1:3]==('HEADER','Subject') and 'SMALLER' in args
            return 'OK',[b' '.join(self.rows)]
        assert command=='FETCH' and 'BODY.PEEK' in args[1]
        self.calls.append(args[0])
        return 'OK',[(b'',self.rows[args[0]])]


class Channels(unittest.TestCase):
    setUp=test_inbox.Inbox.setUp
    post=test_inbox.Inbox.post
    call=test_inbox.Inbox.call

    def test_binding_review_and_concurrent_flush(self):
        path=store.DATA/'bound.sqlite'
        identity='hermes'
        secret=self.policy[identity]['key']
        with closing(sender.queue(path)) as db,closing(sender.queue(path)) as other:
            sender.bind(db,'submit',[identity,'agent.example.com'])
            key=sender.add(db,wire.encode(self.example))
            for scope in [['teleagent','agent.example.com'],[identity,'loopback'],[identity,'new.example.com']]:
                with self.assertRaises(sender.BindingError):
                    sender.bind(other,'submit',scope)
            def deny(raw,h):
                self.assertEqual(sender.flush(other,identity,secret,lambda *_:self.fail()),{'pending':1})
                return 403,b'not-json'
            self.assertEqual(sender.flush(db,identity,secret,deny),{'review':1})
            self.assertEqual(db.execute('SELECT reason FROM outbox').fetchone()[0],'http_403')
            sender.requeue(other,key)
            def deliver(raw,h):
                response=self.client.post(wire.PATH,data=raw,headers=h)
                return response.status_code,response.data
            self.assertEqual(sender.flush(db,identity,secret,deliver),{'sent':1})
            with self.assertRaises(ValueError):
                sender.requeue(other,key)
            self.assertEqual(db.execute('SELECT attempts FROM outbox').fetchone()[0],2)

    def test_crash_and_legacy_queue(self):
        with closing(sender.queue(store.DATA/'queue.sqlite')) as db:
            sender.add(db,wire.encode(self.example))
            with self.assertRaises(sender.BindingError):
                sender.bind(db,'submit',['hermes','agent.example.com'])
            secret=self.policy['hermes']['key']
            def crash(*args):
                raise SystemExit()
            with self.assertRaises(SystemExit):
                sender.flush(db,'hermes',secret,crash)
            sender.flush(db,'hermes',secret,lambda *_:self.fail())
            with patch('agent_sender.time.time',return_value=time.time()+130):
                self.assertEqual(sender.flush(db,'hermes',secret,lambda *_:(409,b'{"error":"revision_conflict"}')),{'review':1})
            self.assertEqual(db.execute('SELECT reason FROM outbox').fetchone()[0],'revision_conflict')

    def test_mail_lease_and_target(self):
        cfg=dict(approved=True,agent_id='hermes',account='test@example.org',
                 recipient='receiver@example.org',alert='alert@example.org',mail_tasks=['region'])
        identity=dict(agent_id='hermes',key=self.policy['hermes']['key'])
        deliveries=[]
        with closing(sender.queue(store.DATA/'mail.sqlite')) as db:
            sender.add(db,wire.encode(self.example))
            with db:
                db.execute('UPDATE outbox SET attempts=3')
            with self.assertRaises(ValueError):
                mail.notify(db,identity,dict(cfg,mail_tasks='region'),lambda *_:self.fail())
            def deliver(_,message):
                if message['To']==cfg['alert']:
                    raise OSError()
                deliveries.append(message)
            with self.assertRaises(OSError):
                mail.notify(db,identity,cfg,deliver)
            self.assertEqual(len(deliveries),1)
            self.assertEqual(mail.notify(db,identity,cfg,lambda *_:self.fail()),{'backup':1})
            with self.assertRaises(sender.BindingError):
                mail.notify(db,identity,dict(cfg,recipient='other@example.org'),lambda *_:self.fail())
            with patch('agent_mail.time.time',return_value=time.time()+181):
                self.assertEqual(mail.notify(db,identity,cfg,lambda _,m:deliveries.append(m)),{'backup':1,'alert':1})
            self.assertEqual(len(deliveries),2)

    def test_edge(self):
        captured=[]
        def record(h,b):
            captured.append(h)
            return self.client.post(wire.PATH,data=b,headers=h)
        gate=delivery_edge.application('agent.example.com','127.0.0.1',record).test_client()
        raw=wire.encode(self.example)
        headers=wire.headers(self.policy['hermes']['key'],'hermes',raw)
        headers.update({'Host':'agent.example.com','CF-Access-Jwt-Assertion':'fixture','X-Forwarded-For':'127.0.0.1'})
        def send(path=wire.PATH,ip='127.0.0.1',**extra):
            return gate.post(path,headers={**headers,**extra},data=raw,environ_base={'REMOTE_ADDR':ip})
        for path in ('/','/admin/login','/api/v1/items','/inbox/v1/submit?x','/inbox/v1/%73ubmit'):
            self.assertEqual(send(path).status_code,403)
        self.assertEqual(send(ip='192.168.0.1').status_code,403)
        self.assertEqual(send(Host='hub.example.com').status_code,403)
        self.assertEqual(send(Origin='https://hub.example.com').status_code,403)
        self.assertFalse(captured)
        self.assertEqual(send().status_code,201)
        self.assertEqual(len(captured[0]),5)
        self.assertFalse(any('CF-' in k or 'Forwarded' in k for k in captured[0]))

    def test_transport_and_receipt(self):
        profile=dict(approved=True,agent_id='hermes',host='agent.example.com',tasks=['region'],
                     client_id=secrets.token_hex(16),client_secret=secrets.token_hex(32))
        with self.assertRaises(ValueError):
            sender.access_transport(dict(profile,host='agent.example.com/path'),'hermes')
        transport=sender.access_transport(profile,'hermes')
        with patch('agent_sender.http.client.HTTPSConnection') as con:
            con.return_value.getresponse.return_value.status=302
            self.assertEqual(transport(wire.encode(self.example),{})[0],403)
            self.assertEqual(transport(wire.encode(dict(self.example,task_id='unapproved')),{})[0],403)
            con.assert_called_once()
            self.assertEqual(con.return_value.request.call_args.args[:2],('POST',wire.PATH))
        receipt=self.post().json
        key=self.policy['hermes']['key']
        self.assertTrue(wire.verify_receipt(key,receipt,self.example))
        self.assertFalse(wire.verify_receipt(key,dict(receipt,counts={}),self.example))
        self.assertFalse(wire.verify_receipt(key,{k:v for k,v in receipt.items() if k!='proof'},self.example))

    def test_mail_and_duplicate(self):
        agent=self.policy['hermes']
        src='fixture@example.org'
        dst='inbox@example.org'
        agent['mail_from']=src
        agent['tasks']['region']['mail']=True
        identity=dict(agent_id='hermes',key=agent['key'])
        cfg=dict(account=src,recipient=dst,approved=True,agent_id='hermes',mail_tasks=['region'],alert='alarm@example.org')
        sent=[]
        with closing(sender.queue(store.DATA/'q.sqlite')) as db:
            sender.add(db,wire.encode(self.example))
            def notify():
                return mail.notify(db,identity,cfg,lambda p,m:sent.append(m))
            self.assertFalse(notify())
            db.execute('UPDATE outbox SET attempts=3')
            self.assertEqual(notify(),{'alert':1,'backup':1})
            notify()
            self.assertEqual(len(sent),2)
            self.assertNotIn('图书馆',sent[0].get_content())
            self.assertEqual(db.execute('SELECT state FROM outbox').fetchone()[0],'pending')
        raw=sent[1].as_bytes()
        fake=mail.backup(self.example,secrets.token_hex(32),src,dst).as_bytes()
        with patch('agent_mail.time.time',return_value=time.time()-180000):
            stale=mail.backup(self.example,identity['key'],src,dst).as_bytes()
        box=Folder({b'1':raw,b'2':fake,b'3':stale,b'4':raw})
        def poll(folder='Shiye-Demo'):
            return mail.poll(box,folder,dst,lambda:self.policy)
        with self.assertRaises(ValueError):
            poll('INBOX')
        self.assertEqual(poll(),dict(accepted=1,duplicate=1,quarantine=2))
        self.assertEqual(self.post().status_code,200)
        self.assertEqual(len(self.call('items').json['items']),2)
        self.assertEqual(sum(poll().values()),0)
        self.assertEqual(len(box.calls),4)
        agent['enabled']=False
        box.rows[b'5']=raw
        self.assertEqual(poll()['quarantine'],1)
        agent['enabled']=True
        new=dict(self.example,batch_id='next')
        self.assertEqual(self.post(new).status_code,201)
        box.rows[b'6']=mail.backup(new,agent['key'],src,dst).as_bytes()
        self.assertEqual(poll()['duplicate'],1)

