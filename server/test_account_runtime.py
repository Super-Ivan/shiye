"""单 worker 多账号联调。目录、设备、文章和口令均为一次性样本。"""
import os
import sqlite3
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

from flask import Flask
import test_hub
from test_hub import store,hub
import accounts
import snapshots
import mobile_gateway
from test_mobile_gateway import DIRECT,BACKUP,Listener


class Runtime(unittest.TestCase):
    def setUp(self):
        root=Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.root=root
        self.enterContext(patch.object(store,'DATA',root/'legacy'))
        self.enterContext(patch.object(snapshots,'BACKUPS',root/'backup'))
        snapshots.BACKUPS.mkdir()
        (root/'members').mkdir()
        self.enterContext(patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(root/'members'),
            HUB_BROWSER_DIR=str(root/'browser'),HUB_SCHEDULE='0',
            HUB_MOBILE_DIRECT=DIRECT,HUB_MOBILE_BACKUP=BACKUP,HUB_PAIRED_ROAM='1',HUB_MOBILE_HTTP='0'))
        self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))
        self.enterContext(patch.object(hub,'member_jobs',{}))
        self.enterContext(patch.object(hub,'attempts',{}))
        store.init()
        (store.DATA/'admin').write_text('family-test',encoding='utf8')
        self.phones={}
        self.users=('alice','bobby')
        self.enterContext(patch('hot_boards.DEFAULT_SOURCES', ()))  # 0.36 空成员库
        for who in self.users:
            self.assertIsNone(accounts.create(who,'test-'+who))
            with store.use(who):
                store.init()
                with store.db(True) as c:
                    self.assertEqual(c.execute('SELECT count(*) FROM sources').fetchone()[0],0)
                    c.execute("INSERT INTO sources(id,name,url,category) VALUES(2,?,?,'subscription')",
                              (who,'https://example.org/rss'))
                    self.phones[who]='Bearer '+accounts.new_device(c)['token']
        self.assertEqual(store.space.get(),'admin')

    def call(self,path,token,*,remote=None,method='GET',data=None):
        return hub.app.test_client().open('/api/v1/'+path,method=method,json=data,
            base_url=remote or 'https://localhost',
            headers={'Authorization':token,'X-Shiye-Mobile':'1','X-Shiye-Roam':'1'},
            environ_overrides={'gunicorn.socket':Listener(8444 if remote else 8443)})

    def test_concurrent_refresh_and_request_reuse(self):
        barrier=threading.Barrier(2)
        def pull(_):
            barrier.wait(6)
            return test_hub.xml(store.space.get())
        def worker(who):
            with store.use(who):
                # 同主机的后台请求已改为串行。直接并发进入刷新，继续验证同地址的私有内容隔离。
                with store.db() as c:
                    source=dict(c.execute("SELECT * FROM sources WHERE id=2").fetchone())
                hub.refresh(source)
        with patch('feeds.download',side_effect=pull), ThreadPoolExecutor(2) as pool:
            list(pool.map(worker,self.users))
        with store.db() as c:
            self.assertFalse(c.execute('SELECT 1 FROM items').fetchone())
        for who in self.users*2:
            phone=self.phones[who]
            item,=self.call('items',phone).json['items']
            self.assertEqual(self.call('items/'+item['id'],phone).json['body'],who)
            self.assertEqual(store.space.get(),'admin')

    def test_maintenance_sweeps_expired_only(self):
        stamp=store.now()
        jobs=hub.member_jobs
        jobs.update(cold=dict(running=False,finished=0,manual=0),
                    hot=dict(running=True,finished=0,manual=0),
                    just=dict(running=False,finished=stamp,manual=stamp))
        hub.attempts.update(old=[(stamp-61,'alice')],recent=[(stamp,'bobby')])
        with patch.object(hub,'pair_attempts',dict(old=[stamp-61],recent=[stamp])), \
                patch.object(hub,'admins',dict(old=(stamp-1,),recent=(stamp+90,))):
            hub._expire_runtime()
            for bucket in (hub.attempts,hub.pair_attempts,hub.admins):
                self.assertEqual(set(bucket),{'recent'})
            self.assertEqual(set(jobs),{'hot','just'})

    def test_maintenance_continues_after_failed_backup(self):
        calls=[]
        def daily():
            calls.append(store.space.get())
            if store.space.get()=='alice':
                raise OSError()
        metrics=hub.service_metrics
        with patch.object(hub,'start'),patch.object(snapshots,'daily',daily), \
                patch.object(hub.threading,'Timer') as timer, \
                patch.object(metrics,'_maintenance',dict(metrics._maintenance,consecutive_failures=0)):
            with self.assertLogs(level='ERROR'):
                hub.schedule()
            self.assertIn('bobby',calls)
            self.assertEqual(metrics.summary(hub.fetch_pool)['maintenance']['consecutive_failures'],1)
            with patch.object(snapshots,'daily'):
                hub.schedule()
            self.assertEqual(metrics.summary(hub.fetch_pool)['maintenance']['consecutive_failures'],0)
            self.assertEqual(timer.return_value.start.call_count,2)

    def test_remote_space_and_revocation(self):
        creds={}
        for who in self.users:
            with store.use(who),store.db(True) as c:
                source=c.execute('SELECT * FROM sources').fetchone()
                store.ingest(c,source,hub.feeds.parse(test_hub.xml(who),source['url']))
            grant=self.call('mobile-config',self.phones[who]).json
            creds[who]=['Bearer '+grant[k+'_token'] for k in ('direct','backup')]
        for who in self.users:
            for origin,token in zip((DIRECT,BACKUP),creds[who]):
                self.assertEqual(self.call('session',token,remote=origin).json['account'],who)
                item,=self.call('items',token,remote=origin).json['items']
                path='items/'+item['id']
                self.assertEqual(self.call(path,token,remote=origin).json['body'],who)
                self.assertEqual(self.call('login',token,remote=origin,method='POST',data={}).status_code,403)
                self.assertEqual(self.call('mobile-config',token,remote=origin).status_code,403)
        self.call(path+'/state',creds['alice'][0],remote=DIRECT,method='PATCH',data={'read':True})
        self.assertTrue(self.call(path,self.phones['alice']).json['read'])
        self.assertFalse(self.call(path,self.phones['bobby']).json['read'])
        accounts.update('alice',{'enabled':False})
        for origin,token in zip((DIRECT,BACKUP),creds['alice']):
            self.assertEqual(self.call(path,token,remote=origin).status_code,401)
        self.assertEqual(self.call(path,creds['bobby'][0],remote=DIRECT).status_code,200)

    def test_snapshots_and_restore(self):
        for who in accounts.names():
            with store.use(who):
                snapshots.daily()
                store.init()
        self.assertEqual(len(list(snapshots.BACKUPS.rglob('auto-*.sqlite'))),3)
        bundle=snapshots.BACKUPS/snapshots.household()
        dest=self.root/'restore'
        self.assertEqual(snapshots.prepare(bundle,dest),3)
        for who in self.users:
            with closing(sqlite3.connect(dest/'accounts'/(who+'.sqlite'))) as c:
                self.assertEqual(c.execute('SELECT username,enabled,password FROM profile').fetchone(),(who,0,''))
                self.assertEqual(c.execute('SELECT name FROM sources').fetchone()[0],who)
                self.assertIsNone(c.execute('SELECT 1 FROM devices').fetchone())
        self.assertEqual(self.call('session',self.phones['alice']).status_code,200)
        (bundle/'alice.sqlite').write_bytes(b'tampered')
        with self.assertRaises(ValueError):
            snapshots.prepare(bundle,self.root/'bad')
        self.assertFalse((self.root/'bad').exists())

    def test_missing_or_invalid_member_never_creates_a_database(self):
        with store.use('missing'),self.assertRaises(sqlite3.OperationalError):
            with store.db():
                self.fail('fell back')
        self.assertFalse(store.member_path('missing').exists())
        with patch.dict(os.environ,HUB_ACCOUNTS_DIR=str(store.DATA)):
            with self.assertRaises(RuntimeError):
                accounts.members()
