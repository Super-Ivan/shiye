"""公开目录的端到端权限、预算与去重，使用隔离数据库和虚构网络。"""
import unittest
from collections import deque, OrderedDict
from unittest.mock import patch
from threading import Event

import discovery
import discovery_catalog
import fetch_control
import mobile_access
import quota
import test_accounts
import test_account_reading as reading
import throttle
from test_hub import hub, store

PATH='/api/v1/discover'
ADMIN='/admin/accounts/discovery/catalog'
ARTICLE=b'<rss><channel><title>Public</title><item><title>News</title></item></channel></rss>'


class CatalogAPI(unittest.TestCase):
    request=test_accounts.Accounts.request
    web=test_accounts.Accounts.web
    device=test_accounts.Accounts.device

    def setUp(self):
        test_accounts.Accounts.setUp(self)
        self.enterContext(patch.object(throttle,'_recent',{}))
        self.enterContext(patch.multiple(discovery,_cache={},_starts=deque(),_running={}))
        self.enterContext(patch.multiple(fetch_control,_cache=OrderedDict(),_active={}))
        self.download=self.enterContext(patch.object(hub.feeds,'download',return_value=ARTICLE))
        self.phone=self.device()
        self.admin=dict(self.owner,Origin=test_accounts.BASE)
        self.form=dict(action='subscribe',id='sspai',label='周末阅读')

    def test_catalog_is_explicit_and_account_local(self):
        self.request(PATH,None,{},status=401)
        self.request(PATH,self.owner,{},status=401)
        self.request(PATH,self.phone,method='GET',status=405)
        self.assertTrue(self.request('/api/v1/sources',self.phone)['supports_discovery'])
        catalog=self.request(PATH,self.phone,{})['entries']
        self.assertGreaterEqual(len(catalog),20)
        self.assertEqual(len(catalog),len(discovery_catalog.ENTRIES))
        self.assertEqual(len(catalog),len({r['id'] for r in catalog}))
        for row in catalog:
            self.assertRegex(row['id'],r'^[a-z0-9-]{1,48}$')
            self.assertTrue(row['site'].startswith('https://'))
            self.assertNotIn('?',row['value'])
            self.assertFalse(row['subscribed'])
        for body in ({'id':'x'},dict(self.form,id='not-listed')):
            self.request(PATH,self.phone,body,status=404)
        for body in (dict(id=None),dict(id=['sspai']),dict(id='private/path'),dict(self.form,url='https://example.org'),
                     dict(self.form,label='bad\nname'),dict(self.form,action='delete')):
            self.request(PATH,self.phone,body,status=400)
        self.download.assert_not_called()
        self.assertEqual(self.request('/api/v1/sources',self.phone)['sources'],[])

    def test_subscribe_pending_and_revive_one_source(self):
        with patch.object(hub,'automatic_fetch',return_value=True),patch.object(hub,'start',return_value=True) as start:
            result=self.request(PATH,self.phone,self.form,status=201)
            self.assertTrue(result['queued'] and result['pending'])
            start.assert_called_once_with(verify=[result['id']])
        self.download.assert_not_called()
        def entry(user):
            return next(r for r in self.request(PATH,user,{})['entries'] if r['id']=='sspai')
        self.assertTrue(entry(self.phone)['subscribed'])
        self.assertEqual(entry(self.phone)['source_id'],result['id'])
        self.assertNotIn('source_id',entry(self.headers))
        self.assertFalse(entry(self.headers)['subscribed'])
        self.assertNotIn('周末阅读',repr(entry(self.phone)))
        self.request(PATH,self.phone,self.form,status=409)
        row,=self.request('/api/v1/sources',self.phone)['sources']
        self.assertEqual((row['label'],row['name'],row['status']),('周末阅读','少数派','pending'))
        with store.use('alice'),store.db(True) as c:
            c.execute('UPDATE source_options SET archived=1')
        self.assertTrue(entry(self.phone)['archived'])
        self.request(PATH,self.phone,self.form,status=409)
        with store.use('alice'),store.db(True) as c:
            c.execute('UPDATE source_options SET archived=2')
        self.assertFalse(entry(self.phone)['subscribed'])
        again=self.request(PATH,self.phone,dict(self.form,label='新组'),status=201)
        self.assertEqual(again['id'],result['id'])
        with store.use('alice'),store.db(True) as c:
            quota.set_limits(c,{'sources':1})
        self.request(PATH,self.phone,dict(self.form,id='nasa',label='Quota'),status=429)
        self.assertNotIn('Quota',self.request('/api/v1/sources',self.phone)['groups'])

    def test_allowed_preview_shared_then_background_charges_each_reader(self):
        self.assertEqual(self.request(PATH,self.headers,dict(id='sspai'))['samples'],['News'])
        self.assertEqual(self.request(PATH,self.phone,dict(id='sspai'))['samples'],['News'])
        charge=[]
        for account in ('alice','second'):
            with store.use(account):
                rows=fetch_control.rows(discovery.entry('sspai')['value'],lambda:charge.append(account),background=True)
                self.assertEqual(rows[0]['title'],'News')
        self.assertEqual(charge,['alice','second'])
        self.assertEqual(self.download.call_count,1)

    def test_preview_to_first_read_uses_one_public_fetch(self):
        finished=Event()
        def run(*args):
            try:
                original(*args)
            finally:
                finished.set()
        original=hub.run_for
        self.request(PATH,self.phone,dict(id='sspai'))
        with patch.object(hub,'run_for',run),patch.object(hub,'automatic_fetch',return_value=True),patch.object(hub,'member_jobs',{}):
            result=self.request(PATH,self.phone,self.form,status=201)
            self.assertTrue(result['queued'])
            self.assertTrue(finished.wait(8))
        self.assertEqual(self.download.call_count,1)
        items=self.request('/api/v1/items?filter=following',self.phone)['items']
        self.assertEqual([(i['title'],i['source']) for i in items],[('News',result['id'])])
        sources=self.request('/api/v1/sources',self.phone)['sources']
        self.assertEqual(sources[0]['status'],'ok')

    def test_administrator_scopes_revision_and_takedown(self):
        admin=self.request(test_accounts.ACCOUNTS,self.owner)['discovery']
        edit=dict(ids=['nasa','v2ex'],revision=admin['revision'])
        self.request(ADMIN,self.owner,edit,status=403)
        self.request(ADMIN,dict(self.web(),Origin=test_accounts.BASE),edit,status=403)
        self.request(ADMIN,self.phone,edit,status=401)
        for ids in (['nasa','nasa'],['untrusted'],[{}],1):
            self.request(ADMIN,self.admin,dict(edit,ids=ids),status=400)
        self.request(PATH,self.phone,dict(id='sspai'))
        new=self.request(ADMIN,self.admin,edit)
        self.assertEqual(new['ids'],edit['ids'])
        self.assertEqual([e['id'] for e in self.request(PATH,self.phone,{})['entries']],edit['ids'])
        self.request(PATH,self.phone,dict(id='sspai'),status=404)
        self.request(PATH,self.phone,self.form,status=404)
        self.request(ADMIN,self.admin,edit,status=409)
        self.request(ADMIN,self.admin,dict(ids=[],revision=new['revision']))
        self.assertEqual(self.request(PATH,self.phone,{}),dict(entries=[]))

    def test_preview_rechecks_device_before_response(self):
        def revoke(*args,**kw):
            with store.use('alice'),store.db(True) as c:
                c.execute('DELETE FROM devices')
            return ARTICLE
        self.download.side_effect=revoke
        self.request(PATH,self.phone,dict(id='sspai'),status=401)


class RemoteCatalog(unittest.TestCase):
    setUp=reading.AccountReading.setUp
    login=reading.AccountReading.login
    upload=reading.AccountReading.upload
    deliver=reading.AccountReading.deliver

    def test_only_authenticated_management(self):
        def call(credential,body,path='discover'):
            with hub.app.test_request_context('/api/v1/connect',method='POST',
                    environ_overrides={'shiye.origin':reading.DIRECT,'shiye.connect':True}):
                return hub.remote_request(dict(path=path,method='POST',credential=credential,body=body))
        self.assertEqual(call(self.user['token'],{})['status'],401)
        self.assertTrue(call(self.first,{},'account/discover')['entries'])
        self.assertTrue(call(self.first,{})['entries'])
        self.assertEqual(call(self.first,dict(action='subscribe',id='sspai',label='专栏'))['status'],403)
        with patch.object(hub,'automatic_fetch',return_value=False):
            self.assertTrue(call(self.first,dict(action='subscribe',id='sspai',label='专栏'),'account/discover')['pending'])
        with store.use(reading.USER),store.db(True) as c:
            device=store.digest(self.user['token'])
            mobile_access.authorize(c,device,[2])
            restricted=mobile_access.config(c,device,self.user['token'])
        self.assertEqual(call(restricted['direct_token'],{})['status'],401)
        self.assertEqual(call(restricted['direct_token'],{},'account/discover')['status'],401)
