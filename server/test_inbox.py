"""只用虚构 Agent、临时库和临时密钥。"""
import copy
from contextlib import closing
import secrets
import os
import unittest
from unittest.mock import patch

import test_hub
from test_hub import hub,store
import inbox_protocol as wire
import inbox
import lan_guide
import agent_sender


def sample(agent='hermes',task='region'):
    return dict(version=1,agent_id=agent,task_id=task,batch_id='daily-001',
                title='虚构日报 · 晨间',published_at='2026-12-14T01:00:00Z',markdown='## 今日摘要\n两条虚构消息',
                items=[dict(id='item-1',revision=1,title='示例图书馆',body='**周末**开放。',tags=['文化'],
                            summary='城市简讯',metrics={'时长':2},url='https://example.org/a',widget=True),
                       dict(id='item-2',revision=1,title='虚构公园',body='试运行 <script>bad()</script>')])


class Inbox(unittest.TestCase):
    def setUp(self):
        test_hub.Contract.setUp(self)
        self.policy={a:dict(key=secrets.token_hex(32),enabled=True,tasks={t:dict(name=t,widget=a=='teleagent')})
                     for a,t in [('hermes','region'),('teleagent','github')]}
        self.client=inbox.application(lambda:self.policy,'localhost').test_client()
        self.example=sample()

    def post(self,data=None,agent='hermes',stamp=None):
        raw=wire.encode(self.example if data is None else data)
        headers=wire.headers(self.policy[agent]['key'],agent,raw,stamp)
        return self.client.post(wire.PATH,headers=headers,data=raw)

    call=test_hub.Contract.call

    def test_boundaries(self):
        for path in ('/','/admin/login','/api/v1/items','/inbox/v1/submit?test','/inbox//v1/submit','/inbox/v1/%73ubmit'):
            self.assertEqual(self.client.post(path).status_code,403,path)
        for method in ('GET','HEAD','OPTIONS','PUT','DELETE'):
            self.assertEqual(self.client.open(wire.PATH,method=method).status_code,403)
        self.assertEqual(self.client.post(wire.PATH,json={},headers=self.headers).status_code,403)
        self.assertEqual(self.client.post(wire.PATH,json={},headers={'X-Forwarded-For':'127.0.0.1'}).status_code,403)
        self.assertEqual(self.client.post(wire.PATH,json={},environ_base={'REMOTE_ADDR':'192.168.0.42'}).status_code,403)
        self.assertEqual(self.client.post(wire.PATH,json={},headers={'Host':'example.org'}).status_code,403)
        self.assertEqual(self.api.post(wire.PATH,json={},headers=self.headers).status_code,404)
        self.assertEqual(self.api.get('/api/v1/items',headers={**self.headers,'Forwarded':'for=127.0.0.1'}).status_code,403)
        self.assertEqual(self.client.post(wire.PATH,data=b'x'*(wire.LIMIT+1),content_type='application/json').status_code,413)
        self.assertEqual(self.client.post(wire.PATH,json={}).status_code,401)
        self.assertEqual(self.post(stamp=store.now()-301).status_code,401)
        self.assertEqual(self.post(stamp=store.now()+301).status_code,401)
        self.assertEqual(self.post(agent='teleagent').status_code,403)
        self.assertEqual(self.post(dict(self.example,task_id='github')).status_code,403)
        raw=wire.encode(self.example)
        h=wire.headers(self.policy['hermes']['key'],'hermes',raw)
        self.assertEqual(self.client.post(wire.PATH,headers=h,data=raw+b' ').status_code,401)
        self.assertEqual(self.client.post(wire.PATH,headers=h,data=raw).status_code,201)
        restarted=inbox.application(lambda:self.policy,'localhost').test_client()
        self.assertEqual(restarted.post(wire.PATH,headers=h,data=raw).status_code,409)
        self.policy['hermes']['enabled']=False
        self.assertEqual(self.post().status_code,401)
        self.assertEqual(self.post(sample('teleagent','github'),'teleagent').status_code,201)

    def test_invalid(self):
        for change in [dict(items=[]),dict(items=self.example['items']*2),dict(version=True),
                       dict(extra=True),dict(published_at='yesterday'),dict(task_id='../bad')]:
            self.assertEqual(self.post(dict(self.example,**change)).status_code,400)
        for change in [dict(revision=True),dict(revision=0),dict(body=' '),dict(url='file:///x'),dict(url='https://a:b@example.org'),
                       dict(widget=1),dict(metrics={'a':'b'}),dict(tags=['a']*13)]:
            self.assertEqual(self.post(dict(self.example,items=[dict(self.example['items'][0],**change)])).status_code,400)
        self.assertEqual(self.call('items').json['items'],[])

    def test_report_and_revision(self):
        receipt=self.post()
        self.assertEqual(receipt.status_code,201)
        self.assertEqual(self.post().json,receipt.json)
        self.assertEqual(self.post(dict(self.example,title='冲突')).status_code,409)
        items=self.call('items?filter=following').json['items']
        self.assertEqual(len(items),2)
        key=items[0]['id']
        entry=self.call('items/'+key).json
        report='reports/'+entry['reports'][0]['id']
        self.assertEqual(self.api.get('/api/v1/'+report).status_code,401)
        self.assertEqual(len(self.call(report).json['items']),2)
        self.assertEqual(self.call('items?q=开放').json['items'][0]['id'],key)
        self.call('items/'+key+'/state','PATCH',dict(read=True,starred=True))
        update=copy.deepcopy(self.example)
        update['batch_id']='daily-002'
        update['items'][0].update(revision=2,body='改版')
        update['items'][1]['body']='同版冲突'
        self.assertEqual(self.post(update).status_code,409)
        self.assertEqual(self.call('items/'+key).json['revision'],1)
        update['items'].pop()
        self.assertEqual(self.post(update).json['counts']['updated'],1)
        self.assertEqual(self.post(dict(self.example,batch_id='daily-003')).json['counts']['older'],1)
        current=self.call('items/'+key).json
        self.assertTrue(current['read'] and current['starred'])
        self.assertIn('改版',current['body'])
        self.assertEqual(len(current['reports']),3)
        self.assertEqual(len(self.call('widget/highlights').json['items']),2)
        self.assertTrue(self.call('cache/check','POST',dict(ids=[key])).json['states'][key]['widget'])
        self.post(sample('teleagent','github'),'teleagent')
        for mode in ('latest','picks'):
            cards=self.call('widget/highlights?mode='+mode).json['items']
            self.assertEqual(len(cards),4)
            self.assertEqual(sum(row['source']==entry['source'] for row in cards),2)
        sid=entry['source']
        with patch('feeds.download') as read:
            hub.run(True,sid)
            read.assert_not_called()
        self.assertEqual(self.call('refresh','POST',dict(source=sid)).json.get('agent_inbox'),True)
        self.call('sources/'+str(sid),'PATCH',dict(enabled=False))
        self.assertFalse(self.call('cache/check','POST',dict(ids=[key])).json['states'][key]['widget'])
        self.assertTrue(all(r['source']!=sid for r in self.call('widget/highlights').json['items']))
        self.assertEqual(self.post(dict(self.example,batch_id='new')).status_code,409)

    def test_lost_receipt(self):
        path=store.DATA/'queue.sqlite'
        key=self.policy['hermes']['key']
        def send(raw,headers):
            r=self.client.post(wire.PATH,data=raw,headers=headers)
            return r.status_code,r.data
        def interrupt(raw,headers):
            self.assertEqual(send(raw,headers)[0],201)
            raise ConnectionResetError()
        with closing(agent_sender.queue(path)) as db:
            agent_sender.add(db,wire.encode(self.example))
            self.assertEqual(agent_sender.flush(db,'hermes',key,interrupt),{'pending':1})
            self.assertEqual(agent_sender.flush(db,'hermes',key,send),{'pending':1})
        store.init()
        with closing(agent_sender.queue(path)) as db,patch('agent_sender.time.time',return_value=store.now()+40):
            self.assertEqual(agent_sender.flush(db,'hermes',key,send),{'sent':1})
        self.assertEqual(len(self.call('items').json['items']),2)

    def test_rate(self):
        for _ in range(30):
            self.assertIn(self.post().status_code,(200,201))
        self.assertEqual(self.post().status_code,429)

    def test_capacity(self):
        task=self.policy['hermes']['tasks']['region']
        task.update(max_items=1,max_reports=2)
        self.assertEqual(self.post().json['error'],'item_limit')
        with store.db() as db:
            self.assertFalse(db.execute("SELECT 1 FROM sources WHERE category='agent'").fetchone())
        task['max_items']=2
        first=self.post()
        self.assertEqual(first.status_code,201)
        edited=copy.deepcopy(self.example)
        edited['batch_id']='updated'
        edited['items'][0].update(body='变更',revision=2)
        with patch('inbox.shutil.disk_usage') as disk:
            disk.return_value.free=1
            self.assertEqual(self.post(edited).json['error'],'storage_low')
            self.assertEqual(self.post().json,first.json)
        rejected=copy.deepcopy(edited)
        rejected['items'][1]['id']='additional'
        self.assertEqual(self.post(rejected).json['error'],'item_limit')
        self.assertEqual(self.post(edited).json['counts']['updated'],1)
        self.assertEqual(self.post(dict(self.example,batch_id='new')).json['error'],'report_limit')
        self.assertEqual(self.post().json,first.json)
        self.assertEqual(self.post(sample('teleagent','github'),'teleagent').status_code,201)

    def test_writer_requires_mask(self):
        with patch.dict(os.environ,{'INBOX_STORAGE':'shared'}):
            with self.assertRaises(RuntimeError):
                inbox.check_writer_data(store.DATA)
            admin=store.DATA/'admin'
            admin.write_text('fixture')
            with self.assertRaises(RuntimeError):
                inbox.check_writer_data(store.DATA)
            admin.write_bytes(b'')
            with patch('inbox.os.access',return_value=False):
                inbox.check_writer_data(store.DATA)
                (store.DATA/'other').touch()
                with self.assertRaises(RuntimeError):
                    inbox.check_writer_data(store.DATA)
        for bad in (None,-1,0,'many',True,1.5,1000001):
            with self.assertRaises(ValueError):
                inbox.limits({'max_items':bad})

    def test_bad_receipt_and_review(self):
        with closing(agent_sender.queue(store.DATA/'retry.sqlite')) as db:
            agent_sender.add(db,wire.encode(self.example))
            secret=self.policy['hermes']['key']
            self.assertEqual(agent_sender.flush(db,'hermes',secret,lambda *_:(201,b'{}')),{'pending':1})
            db.execute('UPDATE outbox SET due=0')
            self.assertEqual(agent_sender.flush(db,'hermes',secret,lambda *_:(403,b'{}')),{'review':1})
            self.assertEqual(agent_sender.flush(db,'hermes',secret,lambda *_:self.fail()),{'review':1})

    def test_personal_widget_ignores_legacy_sender_flags(self):
        data=sample('teleagent','github')
        self.post(data,'teleagent')
        before=self.call('widget/highlights').json['items']
        self.assertEqual(len(before),2)
        data['items'][0].update(revision=2,widget=False)
        data['batch_id']='daily-002'
        self.assertEqual(self.post(data,'teleagent').status_code,201)
        after=self.call('widget/highlights').json['items']
        self.assertEqual({i['id'] for i in before},{i['id'] for i in after})
        self.assertEqual(sorted(i['revision'] for i in after),[1,2])

    def test_guide(self):
        client=lan_guide.app.test_client()
        def get(path='/',**params):
            return client.get(path,base_url='http://127.0.0.1:19545',**params)
        self.assertEqual(get().status_code,200)
        clean=get().data
        client.set_cookie('guide_fixture','dummy',domain='127.0.0.1')
        self.assertEqual(get().data,clean)
        self.assertNotIn('Set-Cookie',get().headers)
        for path,(_,url,_) in lan_guide.LINKS.items():
            self.assertEqual(get(path).location,url)
        for path in ('/api/v1/items','/sender/','/inbox/v1/submit','/admin/login','/?next=/admin','/radio/%2e%2e/'):
            self.assertIn(get(path).status_code,(403,404))
        self.assertEqual(get(headers={'Authorization':'fake'}).status_code,403)
        self.assertEqual(get(headers={'X-Real-IP':'127.0.0.1'}).status_code,403)
        self.assertEqual(get(environ_base={'REMOTE_ADDR':'192.168.0.42'}).status_code,403)

