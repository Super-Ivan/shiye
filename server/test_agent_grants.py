"""隔离的双账号、重复投递和旧任务兼容测试。"""
import os
import secrets
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch

import accounts
import agent_grants as grants
import inbox
import inbox_protocol as wire
import quota
import store


def sample():
    return dict(version=1,agent_id='demo',task_id='daily',batch_id='batch',
                published_at='2026-12-19T01:00:00Z',title='每日摘要',
                items=[dict(id='a',revision=1,title='私有文章',body='虚构正文',widget=True)])


class PersonalDelivery(unittest.TestCase):
    def setUp(self):
        root=Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.root=root/'users'
        self.root.mkdir()
        self.enterContext(patch.object(store,'DATA',root/'legacy'))
        self.enterContext(patch.dict(os.environ,HUB_PRIMARY_USER='main_reader',
                                    HUB_ACCOUNTS_DIR=str(self.root),HUB_BROWSER_DIR=str(root/'web')))
        self.enterContext(store.use('admin'))
        store.init()
        for name in ('alice','bobby'):
            self.assertIsNone(accounts.create(name,secrets.token_urlsafe()))

    def issue(self,name='alice',agent='demo',task='daily'):
        with store.use(name),store.db(True) as c:
            return grants.create(c,agent,task,'我的日报')

    def update(self,grant,action):
        with store.use('alice'),store.db(True) as c:
            return grants.change(c,grant['id'],action)

    def deliver(self,grant,data=None,status=201,headers=None):
        data=sample() if data is None else data
        raw=wire.encode(data)
        h=headers or wire.headers(grant['key'],grant['agent'],raw)
        result,code=grants.submit(grant['id'],h,raw)
        self.assertEqual(code,status)
        if code in (200,201):
            self.assertTrue(wire.verify_receipt(grant['key'],result,data))
        return result

    def test_idempotence_and_isolation(self):
        a,b=self.issue(),self.issue('bobby')
        receipt=self.deliver(a)
        self.assertEqual(self.deliver(a,status=200),receipt)
        self.assertNotEqual(self.deliver(b)['proof'],receipt['proof'])
        self.assertFalse(wire.verify_receipt(b['key'],receipt,sample()))
        self.deliver(dict(a,id=b['id']),status=401)
        self.deliver(a,dict(sample(),task_id='other'),403)
        self.deliver(a,dict(sample(),username='bobby'),400)
        self.deliver(a,dict(sample(),title='冲突'),409)
        with store.use('bobby'),store.db(True) as c:
            with self.assertRaises(ValueError):
                grants.change(c,a['id'],'rotate')
        later=sample()
        later.update(batch_id='other')
        later['items'][0].update(body='新正文',revision=2)
        self.assertEqual(self.deliver(a,later)['counts']['updated'],1)
        reports,items=set(),set()
        for who,rev in [('alice',2),('bobby',1)]:
            with store.use(who),store.db() as c:
                key,version=c.execute('SELECT id,revision FROM items').fetchone()
                items.add(key)
                self.assertEqual(version,rev)
                reports.add(c.execute('SELECT id FROM inbox_reports WHERE batch=?',('batch',)).fetchone()[0])
                self.assertFalse(c.execute('SELECT 1 FROM inbox_allowed').fetchone())
                self.assertNotIn('key',grants.list_grants(c)[0])
        self.assertEqual((len(reports),len(items)),(2,2))
        with store.db() as c:
            self.assertFalse(c.execute('SELECT 1 FROM inbox_reports').fetchone())

    def test_rotate_replay_and_desktop(self):
        a=self.issue()
        raw=wire.encode(sample())
        h=wire.headers(a['key'],a['agent'],raw)
        with ThreadPoolExecutor(2) as pool:
            codes=list(pool.map(lambda _:grants.submit(a['id'],h,raw)[1],range(2)))
        self.assertEqual(sorted(codes),[201,409])
        self.update(a,'widget_on')
        with store.use('alice'),store.db() as c:
            self.assertTrue(c.execute('SELECT 1 FROM inbox_allowed').fetchone())
        rotated=self.update(a,'rotate')
        self.deliver(a,status=401)
        self.deliver(rotated,status=200)
        self.update(a,'widget_off')
        self.update(a,'revoke')
        self.deliver(rotated,status=401)
        with self.assertRaises(ValueError):
            self.update(a,'rotate')
        again=self.issue()
        self.deliver(again)
        with store.use('alice'),store.db() as c:
            self.assertEqual(c.execute('SELECT count(*) FROM items').fetchone()[0],2)
            self.assertFalse(c.execute('SELECT 1 FROM inbox_allowed').fetchone())

    def test_primary_does_not_share_secret_or_receipts(self):
        legacy=inbox.receive(sample(),{'name':'原任务'},wire.validate(sample()))
        a=self.issue('main_reader')
        self.deliver(a)
        with store.db() as c:
            self.assertEqual(c.execute('SELECT count(*) FROM inbox_reports').fetchone()[0],2)
            self.assertNotIn(a['key'],repr([dict(r) for r in c.execute('SELECT * FROM agent_grants')]))
        self.assertEqual(inbox.receive(sample(),{'name':'原任务'},wire.validate(sample())),(legacy[0],200))
        for f in store.DATA.glob('hub.sqlite*'):
            self.assertNotIn(a['key'].encode(),f.read_bytes())

    def test_pause_disable_and_quota(self):
        a=self.issue()
        self.deliver(a)
        with store.use('alice'),store.db(True) as c:
            c.execute('UPDATE sources SET enabled=0')
        later=dict(sample(),batch_id='second')
        later['items'][0]['id']='next'
        self.deliver(a,later,409)
        with store.use('alice'),store.db(True) as c:
            c.execute('UPDATE sources SET enabled=1')
            quota.set_limits(c,{'items':1})
        self.deliver(a,later,429)
        with store.use('alice'),store.db(True) as c:
            self.assertEqual(c.execute('SELECT count(*) FROM items').fetchone()[0],1)
            c.execute('UPDATE profile SET enabled=0')
        self.deliver(a,status=401)
        with store.use('alice'),store.db(True) as c:
            grants.revoke_all(c)
            c.execute('UPDATE profile SET enabled=1')
        self.deliver(a,status=401)

    def test_invalid_and_missing_master(self):
        with self.assertRaises(ValueError):
            self.issue(agent='../invalid')
        a=self.issue()
        with self.assertRaises(inbox.Conflict):
            self.issue()
        self.deliver(dict(a,id='bogus'),status=401)
        self.deliver(a,headers=wire.headers(a['key'],'demo',wire.encode(sample()),store.now()-400),status=401)
        (self.root/'.agent-master').unlink()
        self.deliver(a,status=401)
        self.assertFalse((self.root/'.agent-master').exists())
        rotated=self.update(a,'rotate')
        self.deliver(a,status=401)
        self.deliver(rotated)

    def test_revoke_between_lookup_and_transaction(self):
        a=self.issue()
        def revoke(gid):
            self.update(a,'revoke')
            return 'alice'
        with patch.object(grants,'_locate',side_effect=revoke):
            self.deliver(a,status=401)
        with store.use('alice'),store.db() as c:
            self.assertFalse(c.execute('SELECT 1 FROM items').fetchone())

    def test_revisions_desktop_and_atomic_rejection(self):
        a=self.issue()
        self.deliver(a)
        self.update(a,'widget_on')
        changed=sample()
        changed['items'][0].update(widget=False,body='新内容',revision=2)
        changed['batch_id']='second'
        self.deliver(a,changed)
        conflict=sample()
        conflict['items'][0].update(revision=2)
        conflict['items'].append(dict(id='test',revision=1,title='中途失败',body='不能保留'))
        conflict['batch_id']='third'
        headers=wire.headers(a['key'],a['agent'],wire.encode(conflict))
        self.assertEqual(self.deliver(a,conflict,409,headers)['error'],'revision_conflict')
        self.assertEqual(self.deliver(a,conflict,409,headers)['error'],'replay')
        with store.use('alice'),store.db(True) as c:
            self.assertEqual(c.execute('SELECT count(*) FROM items').fetchone()[0],1)
            self.assertEqual(c.execute('SELECT count(*) FROM inbox_reports').fetchone()[0],2)
            self.assertEqual(c.execute('SELECT count(*) FROM inbox_allowed').fetchone()[0],1)
            grants.revoke_all(c)
            self.assertFalse(c.execute('SELECT 1 FROM inbox_allowed').fetchone())
            grants.purge(c)
            self.assertFalse(grants.list_grants(c))
            self.assertFalse(c.execute('SELECT 1 FROM agent_owner').fetchone())

    def test_per_grant_quota_and_nonce(self):
        a=self.issue()
        b=self.issue('bobby')
        raw=wire.encode(sample())
        nonce=secrets.token_hex(16)
        for grant in (a,b):
            h=wire.headers(grant['key'],'demo',raw,nonce=nonce)
            self.deliver(grant,headers=h)
        with store.use('alice'),store.db(True) as c:
            c.executemany('INSERT INTO inbox_nonces VALUES(?,?,?)',[
                ('personal:'+a['id'],secrets.token_hex(16),store.now()) for _ in range(29)])
        self.deliver(a,status=429)
        self.deliver(b,status=200)
        self.assertEqual(grants.submit(a['id'],{},b'x'*(wire.LIMIT+1))[1],413)
        self.deliver(a,headers=wire.headers(a['key'],'demo',raw+b' '),status=401)
        with store.db(True) as c:
            with self.assertRaises(ValueError):
                grants.create(c,'demo','daily','虚构日报')
