"""个人数据、资源上限和状态变化的跨接口回归，全部为临时库。"""
import io
import json
import os
import secrets
import unittest
import zipfile
from unittest.mock import patch
from xml.etree import ElementTree

import test_accounts
import test_hub
from test_hub import hub,store
import accounts
import lifecycle
import throttle

PROFILE='/admin/profile'
PERSON='/admin/accounts/alice'
SOURCES='/api/v1/sources'
MEMBER=test_accounts.MEMBER


class Governance(unittest.TestCase):
    request=test_accounts.Accounts.request
    device=test_accounts.Accounts.device
    web=test_accounts.Accounts.web

    def setUp(self):
        self.enterContext(patch.dict(os.environ,HUB_PRIMARY_USER=''))
        self.enterContext(patch.object(throttle,'_recent',{}))
        self.enterContext(patch.object(hub,'_export_slot',hub.threading.BoundedSemaphore(1)))
        test_accounts.Accounts.setUp(self)
        os.environ['HUB_PRIMARY_USER']='original'
        self.member=self.web()
        self.phone=self.device()
        self.raw=test_hub.xml('个人正文')
        self.feed=self.enterContext(patch.object(hub.feeds,'download',return_value=self.raw))

    def add(self,name='sample',status=201):
        return self.request(SOURCES,self.phone,dict(name=name,url='https://example.org/'+name,
                            label='分类 & 测试'),status=status)

    def test_quota_front_and_back(self):
        self.request(PERSON,self.owner,{'limits':{'sources':1,'items':1}})
        key=self.add()['id']
        self.assertEqual(self.add('blocked',429)['resource'],'sources')
        self.assertEqual(self.feed.call_count,1)
        self.request(SOURCES+'/'+str(key),self.phone,dict(enabled=False),method='PATCH')
        self.assertEqual(self.add('other',429)['resource'],'items')
        self.assertEqual(len(self.request(SOURCES,self.phone)['sources']),1)
        self.request(PERSON,self.owner,{'limits':{'items':5}})
        self.add('other')
        self.request(SOURCES+'/'+str(key),self.phone,dict(enabled=True),method='PATCH',status=429)
        self.assertFalse(self.request(SOURCES,self.phone)['sources'][0]['enabled'])
        self.assertEqual(self.request(PROFILE,self.member)['quota']['used']['fetches'],3)
        self.request(PERSON,self.member,{'limits':{'sources':2}},status=403)

    def test_budget_failed_edit_refresh_and_history(self):
        self.request(PERSON,self.owner,{'limits':{'fetches':2}})
        key=self.add()['id']
        self.feed.side_effect=TimeoutError()
        self.request(SOURCES+'/'+str(key)+'/edit',self.phone,
                     dict(name='changed',label='',version=0,kind='rss',url='https://example.org/b'),status=422)
        with store.use('alice'),store.db() as c:
            row=c.execute('SELECT * FROM sources').fetchone()
        with store.use('alice'):
            hub.refresh(row)
        with patch.object(hub,'member_jobs',{}):
            self.request('/admin/history',self.member,dict(source=key),status=429)
        self.assertEqual(self.feed.call_count,2)
        self.assertTrue(self.request('/api/v1/session',self.phone)['quota']['blocked'])
        self.assertEqual(self.request(SOURCES,self.phone)['sources'][0]['name'],'sample')

    def test_overflow_defers_same_batch(self):
        self.request(PERSON,self.owner,{'limits':{'items':1}})
        self.add()
        self.feed.return_value=test_hub.xml('later','different')
        with store.use('alice'),patch.object(hub,'member_jobs',{}):
            with store.db(True) as c:
                c.execute('UPDATE sources SET due=0')
            hub.run(False)
            hub.run(False)
            self.assertEqual(self.feed.call_count,2)
            with store.db() as c:
                row=c.execute('SELECT * FROM sources').fetchone()
                self.assertGreater(row['due'],store.now()+1700)
                self.assertEqual(row['failures'],0)
                self.assertEqual(row['error'],'quota_exceeded')
                self.assertEqual(c.execute('SELECT count(*) FROM items').fetchone()[0],1)

    def test_private_data(self):
        self.add()
        item=self.request('/api/v1/items',self.phone)['items'][0]['id']
        self.request('/api/v1/items/'+item+'/state',self.phone,dict(read=True,starred=True),method='PATCH')
        path=PROFILE+'/export'
        data=dict(password=MEMBER['password'])
        self.request(path,self.owner,data,status=403)
        self.request(path,self.phone,data,status=401)
        self.request(path,self.member,dict(password='wrong'),status=400)
        self.request(path,self.member,dict(**data,username='original'),status=400)
        with self.api.post(path,headers=self.member,json=data,base_url=test_accounts.BASE) as response:
            self.assertEqual(response.status_code,200)
            self.assertEqual(response.headers['Cache-Control'],'no-store')
            with zipfile.ZipFile(io.BytesIO(response.data)) as z:
                self.assertIsNone(z.testzip())
                self.assertEqual(set(z.namelist()),{'subscriptions.json','subscriptions.opml','articles.jsonl'})
                catalog=json.loads(z.read('subscriptions.json'))
                self.assertEqual(catalog['user'],'alice')
                self.assertEqual(len(catalog['sources']),1)
                opml=ElementTree.fromstring(z.read('subscriptions.opml'))
                self.assertEqual(opml.find('.//outline[@xmlUrl]').get('xmlUrl'),'https://example.org/sample')
                article=json.loads(z.read('articles.jsonl'))
                self.assertEqual((article['id'],article['read'],article['starred']),(item,1,1))
                self.assertIn('个人正文',article['body'])
                for secret in [MEMBER['password'],self.phone['Authorization'][7:],'native_id','owner-fixture']:
                    self.assertNotIn(secret.encode(),b''.join(z.read(k) for k in z.namelist()))
        self.assertTrue(hub._export_slot.acquire(False))
        hub._export_slot.release()

    def test_close_and_restore(self):
        self.add()
        path=PROFILE+'/close'
        self.request(path,self.owner,MEMBER,status=403)
        self.request(path,self.member,dict(MEMBER,username='original'),status=400)
        self.request(path,self.member,dict(MEMBER,password='incorrect'),status=400)
        result=self.request(path,self.member,MEMBER)
        self.request(SOURCES,self.phone,status=401)
        self.request(PROFILE,self.member,status=401)
        self.request(PERSON,self.owner,dict(enabled=True),status=409)
        self.request(PERSON,self.owner,dict(password=secrets.token_urlsafe()),status=409)
        self.request(PERSON,self.owner,dict(limits=dict(items=9)),status=409)
        self.assertEqual(self.request('/admin/accounts',self.owner)['accounts'][1]['closure']['expires'],result['expires'])
        new=dict(MEMBER,password=secrets.token_urlsafe())
        self.request(PERSON,self.owner,dict(restore=True,password=new['password']))
        self.request('/admin/login',body=MEMBER,status=401)
        self.request(SOURCES,self.phone,status=401)
        self.assertEqual(len(self.request(SOURCES,self.device(new))['sources']),1)

    def test_owner_protected_and_purge(self):
        original=dict(username='original',password=secrets.token_urlsafe())
        self.request('/admin/accounts/original',self.owner,dict(initial=True,password=original['password']))
        self.request(PROFILE+'/close',self.web(original),original,status=403)
        self.assertEqual(accounts.occupied(),1)
        end=self.request(PROFILE+'/close',self.member,MEMBER)['expires']
        with patch.object(store,'now',return_value=end):
            self.assertTrue(lifecycle.purge_due('alice'))
        self.assertEqual(accounts.occupied(),0)
        self.request('/admin/accounts',self.owner,MEMBER,status=409)
        self.request(PERSON,self.owner,dict(restore=True,password=secrets.token_urlsafe()),status=400)

    def test_limit_devices_and_confirmations(self):
        with store.use('alice'),store.db(True) as c:
            for _ in range(31):
                accounts.new_device(c)
        self.request('/api/v1/login',body=MEMBER,status=429)
        for _ in range(8):
            self.request(PROFILE+'/export',self.member,dict(password='wrong'),status=400)
        self.request(PROFILE+'/close',self.member,MEMBER,status=429)
        self.assertEqual(self.request(PROFILE,self.member)['username'],'alice')
