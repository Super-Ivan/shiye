"""按阅读空间删除订阅。所有账号、内容及设备只在临时库中生成。"""
import os
import unittest
import test_hub
import test_accounts
import test_account_reading as reading
import store


class Removed(unittest.TestCase):
    setUp=test_hub.Contract.setUp
    call=test_hub.Contract.call
    ingest=test_hub.Contract.ingest

    def sources(self):
        return {s['id']:s for s in self.call('sources').json['sources']}

    def remove(self,sid,version):
        return self.call(f'sources/{sid}/edit','POST',dict(delete=True,version=version))

    def test_removed(self):
        self.ingest(test_hub.xml())
        item=self.call('items').json['items'][0]['id']
        self.call('items/'+item+'/state','PATCH',dict(starred=True))
        old=self.sources()[2]
        self.assertEqual(self.remove(2,old['version']+1).status_code,412)
        self.assertEqual(self.remove(2,old['version']).status_code,200)
        store.init()
        self.assertNotIn(2,self.sources())
        self.assertEqual(self.call('items').json['items'],[])
        self.assertEqual(self.call('items?filter=starred').json['items'][0]['id'],item)
        self.assertEqual(self.call('sources/2','PATCH',dict(enabled=True)).status_code,404)
        added=self.call('sources','POST',dict(name='重新添加',url=old['url'],pending=True))
        self.assertEqual(added.status_code,201)
        self.assertEqual(added.json['id'],2)
        self.assertEqual(self.sources()[2]['name'],'重新添加')
        self.assertEqual(self.remove(2,old['version']).status_code,412)
        self.assertEqual(self.call('items?filter=starred').json['items'][0]['id'],item)

    def test_archived_and_protected(self):
        self.assertEqual(self.remove(1,0).status_code,404)
        self.call('sources/2','PATCH',dict(enabled=False,archived=True))
        self.assertEqual(self.remove(2,self.sources()[2]['version']).status_code,200)
        self.assertNotIn(2,self.sources())
        self.assertNotIn(1,self.sources())

    def test_explicit_grant_not_restored(self):
        with store.db(True) as c:
            c.execute("""INSERT INTO mobile_grants(device,salt,binding,sources)
                SELECT key,'','','{"2":"explicit"}' FROM devices""")
        self.assertEqual(self.remove(2,0).status_code,200)
        with store.db() as c:
            self.assertEqual(c.execute('SELECT sources FROM mobile_grants').fetchone()[0],'{}')


class IsolatedRemoved(unittest.TestCase):
    setUp=test_accounts.Accounts.setUp
    request=test_accounts.Accounts.request
    device=test_accounts.Accounts.device
    web=test_accounts.Accounts.web

    def test_same_id_different_accounts(self):
        alice=self.device()
        base='/api/v1/sources'
        user=dict(username='second',password=test_accounts.MEMBER['password'])
        self.request('/admin/accounts',self.owner,user)
        second=self.device(user)
        form=dict(name='相同订阅',url='https://example.org/news',pending=True)
        for auth in (alice,second):
            self.assertEqual(self.request(base,auth,form,status=201)['id'],1)
        remove=dict(delete=True,version=0)
        self.request(base+'/1/edit',alice,dict(remove,account='second'),status=400)
        self.request(base+'/1/edit',alice,remove)
        self.assertEqual(self.request(base,alice)['sources'],[])
        self.assertEqual(self.request(base,second)['sources'][0]['name'],form['name'])


class RemoteRemoved(unittest.TestCase):
    login=reading.AccountReading.login
    deliver=reading.AccountReading.deliver
    inner=reading.AccountReading.inner
    lan=reading.AccountReading.lan

    def setUp(self):
        reading.setup.Split.setUp(self)
        reading.setup.Split.activate(self)
        os.environ['HUB_MOBILE_HTTP']='1'
        with test_hub.hub.app.test_request_context():
            self.user=test_hub.hub.reader_login(dict(username=reading.USER,password=self.password),True)
        self.routes=self.user['routes']
        self.first=self.routes['direct_token']
        self.personal=self.deliver(reading.USER,'individual')
        test_hub.Contract.ingest(self,test_hub.xml('public article'))

    def test_both_routes_and_read_only(self):
        def delete(sid,version=0):
            with test_hub.hub.app.test_request_context(environ_overrides={'shiye.origin':reading.DIRECT}):
                return test_hub.hub.remote_request(dict(path=f'sources/{sid}/edit',method='POST',
                    body=dict(delete=True,version=version),credential=self.first))
        self.assertEqual(delete(self.personal['source'])['status'],404)
        rows={s['id']:s for s in self.lan('sources')['sources']}
        self.assertTrue(rows[2]['can_delete'])
        self.assertFalse(rows[self.personal['source']]['can_delete'])
        self.assertTrue(delete(2,rows[2]['version'])['deleted'])
        self.assertNotIn(2,[s['id'] for s in self.lan('sources')['sources']])
        self.assertNotIn(2,[s['id'] for s in self.inner('sources',origin=reading.BACKUP,
            credential=self.routes['backup_token'])['sources']])
        self.assertNotIn(2,[i['source'] for i in self.lan('widget/highlights')['items']])
