"""整理页账号、分页、阅后撤销与其他终端写入的隔离测试。"""
import unittest
from unittest.mock import patch

import test_accounts
import test_account_reading as reading
from test_hub import hub,store
import throttle
import mobile_access

PATH='/api/v1/unread'


class Desk(unittest.TestCase):
    request=test_accounts.Accounts.request
    web=test_accounts.Accounts.web
    device=test_accounts.Accounts.device

    def setUp(self):
        test_accounts.Accounts.setUp(self)
        self.enterContext(patch.object(throttle,'_recent',{}))
        self.reader=self.device()
        self.other=self.device()
        with store.use('alice'),store.db(True) as c:
            for sid,label,kind in [(1,'资讯','subscription'),(2,'','agent'),(3,'','hot'),(4,'','subscription')]:
                c.execute('INSERT INTO sources(id,url,name,category,enabled) VALUES(?,?,?,?,?)',
                          (sid,f'https://example.org/{sid}',f'来源{sid}',kind,sid!=4))
                c.execute('INSERT INTO source_options(id,label) VALUES(?,?)',(sid,label))
            hub.register_labels(c,'资讯')
            self.group=c.execute("SELECT gid FROM source_group_ids WHERE label='资讯'").fetchone()[0]
            for i in range(1,67):
                c.execute('INSERT INTO items(id,source,title,published,active) VALUES(?,?,?,?,?)',
                          (f'{i:032x}',min(4,max(1,i-60)),'article',1700000000,i!=66))
            c.execute("UPDATE items SET active=0 WHERE id=?", (f'{61:032x}',))
            c.execute("UPDATE items SET source=1 WHERE id=?", (f'{66:032x}',))
            c.execute('INSERT INTO state(id,starred) VALUES(?,1)',(f'{1:032x}',))

    def desk(self,body=None,who=None,status=200):
        return self.request(PATH,who or self.reader,{} if body is None else body,status=status)

    def test_summary_filter_and_pagination(self):
        page=self.desk()
        self.assertEqual(page['count'],61)
        self.assertEqual(self.request('/api/v1/items?filter=unread',self.reader)['unread_total'],61)
        self.assertEqual(self.desk({'group_id':self.group})['count'],60)
        self.assertEqual(self.desk({'group_id':'ungrouped'})['count'],1)
        self.assertEqual(self.desk({'source':3})['count'],0)
        with store.use('alice'),store.db(True) as c:
            c.execute('INSERT INTO items(id,source,title,published) VALUES(?,1,?,1)',('d'*32,'later'))
        ids=[]
        while True:
            ids.extend(i['id'] for i in page['items'])
            self.assertNotIn('body',repr(page))
            if not page['next']:break
            page=self.desk({'cursor':page['next']})
        self.assertEqual(len(set(ids)),61)
        self.assertNotIn('d'*32,ids)
        self.assertEqual(self.desk()['total'],62)

    def test_selection_undo_and_races(self):
        keys=[f'{i:032x}' for i in [1,2,3,4,63,64,66]]
        marked=self.desk(dict(action='mark',ids=keys))
        self.assertEqual(marked['changed'],4)
        self.assertEqual(self.desk()['total'],57)
        undo=dict(action='undo',undo=marked['undo'])
        self.assertEqual(self.desk(undo,self.other)['changed'],0)
        self.assertEqual(self.desk(undo,self.headers)['changed'],0)
        self.assertEqual(self.desk(dict(action='mark',ids=keys))['changed'],0)
        for k,change in [(keys[1],dict(read=True)),(keys[2],dict(read=False)),(keys[3],dict(starred=True))]:
            self.request('/api/v1/items/'+k+'/state',self.other,change,method='PATCH')
        self.assertEqual(self.desk(undo)['changed'],2)
        self.assertEqual(self.desk(undo)['changed'],0)
        self.assertEqual(self.desk()['total'],60)
        with store.use('alice'),store.db() as c:
            self.assertEqual(c.execute('SELECT sum(starred) FROM state').fetchone()[0],2)
            self.assertEqual(c.execute('SELECT count(*) FROM unread_undo').fetchone()[0],0)

    def test_lost_response_recovery_is_per_device_and_latest_only(self):
        old=self.desk(dict(action='mark',ids=[f'{1:032x}']))
        second=self.desk(dict(action='mark',ids=[f'{2:032x}',f'{3:032x}']))
        self.assertIsNone(self.desk(who=self.other)['latest'])
        self.assertEqual(self.desk(dict(action='undo',undo=old['undo']))['changed'],0)
        with patch.object(store,'now',return_value=store.now()+10):
            latest=self.desk()['latest']
            self.assertEqual(latest['undo'],second['undo'])
            self.assertEqual(latest['changed'],2)
            self.assertLessEqual(latest['expires_in'],50)
            self.request('/api/v1/items/'+f'{2:032x}'+'/state',self.other,dict(read=True),method='PATCH')
            self.assertEqual(self.desk()['latest']['changed'],1)
            self.assertEqual(self.desk(dict(action='undo',undo=latest['undo']))['changed'],1)
        self.assertIsNone(self.desk()['latest'])

    def test_limits_expiry_and_revocation(self):
        self.request(PATH,None,{},status=401)
        ids=[f'{i:032x}' for i in range(1,62)]
        for data in [dict(action='mark',ids=bad) for bad in ([],ids,['x'],ids[:1]*2,True,[1])]+[
                dict(group_id=self.group,source=1),dict(cursor='1.2'),dict(source=True),
                dict(action='mark',ids=ids[:1],owner='alice'),dict(action='undo',undo=123)]:
            self.desk(data,status=400)
        result=self.desk(dict(action='mark',ids=ids[:60]))
        self.assertEqual(result['changed'],60)
        with patch.object(store,'now',return_value=store.now()+61):
            self.assertEqual(self.desk(dict(action='undo',undo=result['undo']))['changed'],0)
        self.assertEqual(self.desk()['total'],1)
        self.request('/api/v1/session',self.reader,method='DELETE')
        self.desk(status=401)


class RemoteDesk(unittest.TestCase):
    setUp=reading.AccountReading.setUp
    login=reading.AccountReading.login
    upload=reading.AccountReading.upload
    deliver=reading.AccountReading.deliver
    inner=reading.AccountReading.inner
    signed=reading.AccountReading.signed

    def test_inner_only(self):
        self.assertEqual(self.signed('unread').status_code,403)
        page=self.inner('unread','POST',{})
        self.assertEqual(page['total'],self.inner('items?filter=unread')['unread_total'])
        item=page['items'][0]
        result=self.inner('unread','POST',dict(action='mark',ids=[item['id']]))
        self.assertEqual(result['changed'],1)
        self.assertEqual(self.inner('unread','POST',dict(action='undo',undo=result['undo']),
                                  origin=reading.BACKUP,credential=self.routes['backup_token'])['changed'],1)
        with store.use(reading.USER),store.db(True) as c:
            device=store.digest(self.user['token'])
            mobile_access.authorize(c,device,[2])
            limited=mobile_access.config(c,device,self.user['token'])
        self.inner('unread','POST',{},credential=limited['direct_token'],expected=(401,))
