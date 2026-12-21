import os
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path
import feeds
import store
import sqlite3
import snapshots
from contextlib import closing

sandbox = tempfile.TemporaryDirectory()
store.DATA = Path(sandbox.name)
os.environ.pop('HUB_SCHEDULE',None)
import hub


def xml(text='中文 &amp; 新闻',guid='a'):
    return f"""<rss><channel><item><title>标题</title><guid>{guid}</guid>
    <link>https://example.org/a</link><description>{text}</description>
    <pubDate>Sat, 12 Dec 2026 10:00:00 GMT</pubDate></item></channel></rss>""".encode()


class Contract(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        store.DATA=Path(folder.name)
        # 延续 0.33 既有库合同，包括旧笔记和 B 站动态的固定 ID。
        existing=[('本地手册',feeds.BRIDGE,'knowledge'),*feeds.DEFAULTS]
        existing.insert(5,('B 站 · 动态','route:bilibili/user/dynamic/2267573','subscription'))
        with patch.object(store,'DEFAULTS',existing):
            store.init()
        self.api=hub.app.test_client()
        with store.db(True) as c:
            c.execute('INSERT INTO pairing VALUES(?,?,5)',(feeds.digest('12345678'),store.now()+60))
        token=self.api.post('/api/v1/pair',json={'code':'12345678'}).json['token']
        self.headers={'Authorization':'Bearer '+token}

    def call(self,path,method='GET',data=None):
        return self.api.open('/api/v1/'+path,method=method,json=data,headers=self.headers)

    def ingest(self,content,sid=2):
        with store.db(True) as c:
            row=c.execute('SELECT * FROM sources WHERE id=?',(sid,)).fetchone()
            store.ingest(c,row,feeds.parse(content,row['url']))

    def test_cache_check(self):
        self.ingest(xml())
        key=self.call('items').json['items'][0]['id']
        path='cache/check'
        self.assertEqual(self.api.post('/api/v1/'+path,json={'ids':[key]}).status_code,401)
        for invalid in (None,[],[key]*201,['bad'],[None],[123]):
            self.assertEqual(self.call(path,'POST',{'ids':invalid}).status_code,400)
        self.call('items/'+key+'/state','PATCH',{'read':True})
        self.ingest(xml('新正文'))
        missing='f'*32
        result=self.call(path,'POST',{'ids':[key,missing]*100})
        self.assertEqual(result.json['states'],{key:dict(read=True,starred=False,revision=2,widget=True),missing:None})
        with store.db(True) as c:
            c.execute('UPDATE items SET active=0 WHERE id=?',(key,))
        self.assertEqual(self.call(path,'POST',{'ids':[key]}).json['states'],{key:None})

    def test_widget_scroll_limit(self):
        for i in range(36):
            self.ingest(xml(guid=str(i)))
        for mode in ('picks','latest'):
            for size,expected in ((1,1),(18,18),(100,30)):
                data=self.call(f'widget/highlights?mode={mode}&limit={size}').json
                self.assertEqual(data['limit'],expected)
                self.assertEqual(len({row['id'] for row in data['items']}),expected)
                self.assertFalse(any('body' in row or 'url' in row for row in data['items']))
        self.assertEqual(self.call('widget/highlights?limit=no').status_code,400)

    def test_widget_group_identity_and_membership(self):
        def sources():
            return self.call('sources').json
        def edit(action,before,after,members=None):
            data=dict(action=action,before=before,after=after,version=sources()['group_version'])
            if members is not None:
                data['members']=members
            self.assertEqual(self.call('source-groups/edit','POST',data).status_code,200)
        self.ingest(xml())
        for i in range(32):
            self.ingest(xml(guid=str(i)),sid=3)
        edit('create','','早餐 & 速读',[2])
        gid=sources()['group_ids']['早餐 & 速读']
        path='widget/highlights?mode=group&limit=30&group_id='+gid
        def rows():
            data=self.call(path).json
            self.assertEqual(data['group_id'],gid)
            return [r['source'] for r in data['items']]
        self.assertEqual(rows(),[2])
        edit('save','早餐 & 速读','午间',[2,3])
        store.init()
        self.assertEqual(self.call(path).json['group_name'],'午间')
        self.assertEqual(rows(),[3]*30)
        self.call('sources/3','PATCH',dict(enabled=False))
        self.assertEqual(rows(),[2])
        edit('save','午间','午间',[3])
        self.assertEqual(rows(),[])
        self.call('sources/3','PATCH',dict(enabled=True))
        self.assertEqual(rows(),[3]*30)
        edit('delete','午间','')
        edit('create','','午间',[2])
        self.assertNotEqual(sources()['group_ids']['午间'],gid)
        self.assertEqual(rows(),[])
        self.assertEqual(self.call(path).json['group_name'],'')
        for query in ('mode=group','mode=group&group_id=x','group_id='+gid,
                      'mode=group&group_id='+gid+'&group_id='+gid):
            self.assertEqual(self.call('widget/highlights?'+query).status_code,400)

    def test_group_widget_privacy_and_legacy(self):
        with store.db(True) as c:
            c.executemany("INSERT INTO source_options(id,label) VALUES(?,'资料')",[(2,),(3,)])
            c.execute("UPDATE sources SET category='agent' WHERE id=2")
            c.execute("UPDATE sources SET url='local:manual:test' WHERE id=3")
        store.init()
        gid=self.call('sources').json['group_ids']['资料']
        path='widget/highlights?mode=group&group_id='+gid
        self.ingest(xml())
        self.ingest(xml(),sid=3)
        cards=self.call(path).json['items']
        self.assertEqual([r['source'] for r in cards],[2])
        self.assertTrue(all(not {'body','url','excerpt','image'}.intersection(r) for r in cards))
        self.call('sources/2','PATCH',dict(enabled=False))
        self.assertFalse(self.call(path).json['items'])
        self.call('sources/2','PATCH',dict(enabled=True))
        self.assertEqual(self.call(path).json['items'],cards)
        self.call('source-groups/rename','POST',dict(before='资料',after='新闻'))
        self.assertEqual(self.call(path).json['group_name'],'新闻')
        version=self.call('sources').json['group_version']
        self.call('source-groups/edit','POST',dict(action='create',after='目标',members=[],version=version))
        version=self.call('sources').json['group_version']
        self.call('source-groups/edit','POST',dict(action='merge',before='新闻',after='目标',version=version))
        self.assertFalse(self.call(path).json['items'])

    def test_widget_revision_and_disabled_source(self):
        self.ingest(xml())
        first=self.call('widget/highlights').json['items'][0]
        self.assertEqual(first['source'],2)
        self.assertEqual(first['revision'],1)
        self.ingest(xml('修订后的正文'))
        for mode in ['latest','picks']:
            row=self.call('widget/highlights?mode='+mode).json['items'][0]
            self.assertEqual((row['id'],row['revision']),(first['id'],2))
        with store.db(True) as c:
            c.execute('UPDATE sources SET enabled=0 WHERE id=2')
        key=first['id']
        state=self.call('cache/check','POST',{'ids':[key]}).json['states'][key]
        self.assertFalse(state['widget'])
        self.assertEqual(state['revision'],2)
        self.assertFalse(self.call('widget/highlights').json['items'])

    def test_portal(self):
        for path in ('/','/app.js','/users.js','/app.css'):
            with self.api.get(path) as r:
                self.assertEqual(r.status_code,200)
        self.assertEqual(self.api.post('/admin/code',headers=self.headers).status_code,401)
        self.assertEqual(self.api.post('/admin/login',json={'password':'wrong'}).status_code,401)
        (store.DATA/'admin').write_text('fake-password')
        self.assertEqual(self.api.post('/admin/login',json={'password':'wrong'}).status_code,401)
        key=self.api.post('/admin/login',json={'password':'fake-password'}).json['session']
        auth={'Authorization':'Admin '+key}
        self.assertEqual(self.api.get('/api/v1/sources',headers=auth).status_code,200)
        self.assertEqual(self.api.post('/api/v1/refresh',headers=auth).status_code,401)
        code=self.api.post('/admin/code',headers=auth).json
        self.assertEqual(self.api.post('/api/v1/pair',json=code).status_code,200)
        self.assertEqual(self.api.post('/api/v1/pair',json=code).status_code,401)
        self.api.post('/admin/logout',headers=auth)
        self.assertEqual(self.api.post('/admin/code',headers=auth).status_code,401)

    def test_pairing_ticket(self):
        (store.DATA/'admin').write_text('example')
        def login():
            key=self.api.post('/admin/login',json={'password':'example'}).json['session']
            return {'Authorization':'Admin '+key}
        auth=login()
        def issue():
            return self.api.post('/admin/code',headers=auth).json
        def call(data,action='status',headers=auth):
            return self.api.post('/admin/code/'+action,headers=headers,json={'ticket':data['ticket']})
        old=issue()
        self.assertEqual(call(old,headers=self.headers).status_code,401)
        self.assertEqual(call(old,'cancel',{}).status_code,401)
        self.assertEqual(call(old,'cancel',login()).json['cancelled'],False)
        self.assertEqual(call({'ticket':'bad'}).status_code,400)
        with patch('secrets.randbelow',return_value=int(old['code'])):
            code=issue()
        self.assertEqual(code['code'],old['code'])
        self.assertNotEqual(code['ticket'],old['ticket'])
        self.assertFalse(call(old,'cancel').json['cancelled'])
        self.assertGreater(call(code).json['remaining'],0)
        self.assertTrue(call(code,'cancel').json['cancelled'])
        self.assertEqual(self.api.post('/api/v1/pair',json=code).status_code,401)
        for field in ('expires','tries'):
            code=issue()
            with store.db(True) as c:
                c.execute('UPDATE pairing SET '+field+'=0')
            self.assertEqual(call(code).json['remaining'],0)
        code=issue()
        self.assertEqual(self.api.post('/api/v1/pair',json=code).status_code,200)
        self.assertEqual(call(code).json['remaining'],0)
        self.assertFalse(call(code,'cancel').json['cancelled'])

    def test_admin_limits(self):
        with patch.dict(hub.attempts,{},clear=True),patch.dict(os.environ,{'HUB_SCHEDULE':'1'}), \
                patch.object(hub,'lan',hub.allowed_network('192.168.0.0/24')):
            self.assertEqual(self.api.get('/',environ_base={'REMOTE_ADDR':'203.0.113.1'}).status_code,403)
            local={'REMOTE_ADDR':'192.168.0.17'}
            for i in range(9):
                r=self.api.post('/admin/login',json={'password':'wrong'},environ_base=local)
                self.assertEqual(r.status_code,401 if i<8 else 429)

    def test_admin_sources(self):
        (store.DATA/'admin').write_text('example')
        session=self.api.post('/admin/login',json={'password':'example'}).json['session']
        auth={'Authorization':'Admin '+session}
        for path in ('/admin/sources','/admin/sources/2','/admin/refresh','/admin/sync'):
            method='GET' if path.endswith('sync') else 'POST'
            for headers in ({},self.headers):
                self.assertEqual(self.api.open(path,method=method,headers=headers,json={}).status_code,401)
        def post(path,data):
            return self.api.post('/admin/'+path,json=data,headers=auth)
        data={'name':'样例','kind':'rss','url':'https://example.org/feed'}
        with patch('feeds.download',return_value=xml()) as download:
            self.assertEqual(post('sources',dict(data,url='local:feedbridge')).status_code,400)
            sid=post('sources',data).json['id']
            self.assertEqual(post('sources',data).status_code,409)
            download.assert_called_once()
        path=f'sources/{sid}'
        self.assertEqual(post(path,{'enabled':'false'}).status_code,400)
        self.assertFalse(post(path,{'enabled':False}).json['enabled'])
        self.assertEqual(post('refresh',{'source':sid}).status_code,404)
        self.assertTrue(post(path,{'enabled':True}).json['enabled'])
        with patch('hub.start',return_value=True) as start:
            self.assertEqual(post('refresh',{}).status_code,400)
            self.assertEqual(post('refresh',{'source':sid}).status_code,202)
            start.assert_called_once_with(True,sid)
        self.assertEqual(self.api.get('/admin/sync',headers=auth).status_code,200)
        self.api.post('/admin/logout',headers=auth)
        self.assertEqual(post(path,{'enabled':False}).status_code,401)

    def test_devices(self):
        (store.DATA/'admin').write_text('example')
        key=self.api.post('/admin/login',json={'password':'example'}).json['session']
        auth={'Authorization':'Admin '+key}
        code=self.api.post('/admin/code',headers=auth).json
        other=self.api.post('/api/v1/pair',json=code).json['token']
        path='/admin/devices'
        self.assertEqual(self.api.get(path,headers=self.headers).status_code,401)
        devices=self.api.get(path,headers=auth).json['devices']
        self.assertEqual(len(devices),2)
        self.assertEqual(set(devices[0]),{'id','created','name'})
        identifier=self.call('session').json['id']
        target=path+'/'+identifier
        for invalid in ({'revoke':1},{'name':' '},{'name':'x'*33},{'name':'x','revoke':True}):
            self.assertEqual(self.api.post(target,headers=auth,json=invalid).status_code,400)
        self.assertEqual(self.api.post(target,headers=auth,json={'name':'测试手机'}).status_code,200)
        self.assertIn('测试手机',[r['name'] for r in self.api.get(path,headers=auth).json['devices']])
        self.assertEqual(self.api.post(target,headers=self.headers,json={'revoke':True}).status_code,401)
        self.assertEqual(self.api.post(target,headers=auth,json={'revoke':True}).status_code,200)
        self.assertEqual(self.call('session').status_code,401)
        self.assertEqual(self.api.get('/api/v1/session',headers={'Authorization':'Bearer '+other}).status_code,200)
        with store.db() as c:
            self.assertEqual(c.execute('SELECT count(*) FROM device_names').fetchone()[0],0)

    def test_public_certificate(self):
        file=store.DATA/'test.crt'
        file.write_text(hub.ssl.DER_cert_to_PEM_cert(b'public')+
                        hub.ssl.DER_cert_to_PEM_cert(b'other')+'not part of public certificate')
        (store.DATA/'admin').write_text('example')
        key=self.api.post('/admin/login',json={'password':'example'}).json['session']
        path='/admin/connection'
        self.assertEqual(self.api.get(path).status_code,401)
        self.assertEqual(self.api.get(path,headers=self.headers).status_code,401)
        with patch.object(hub,'public_cert',file):
            auth={'Authorization':'Admin '+key}
            self.assertEqual(self.api.get(path,headers=auth).json,
                dict(format='shiye-1',certificate='cHVibGlj',sha256=feeds.digest('public')))
            file.write_text('invalid')
            self.assertEqual(self.api.get(path,headers=auth).status_code,503)

    def test_downloads(self):
        (store.DATA/'admin').write_text('example')
        key=self.api.post('/admin/login',json={'password':'example'}).json['session']
        auth={'Authorization':'Admin '+key}
        path='/admin/releases/'
        name='Shiye-1.0.0.apk'
        with patch.object(hub,'releases',store.DATA):
            (store.DATA/name).write_bytes(b'fixture')
            self.assertEqual(self.api.get(path+name).status_code,401)
            self.assertEqual(self.api.get(path+name,headers=self.headers).status_code,401)
            files=self.api.get(path[:-1],headers=auth).json['files']
            self.assertEqual([f['name'] for f in files],[name])
            self.assertEqual(files[0]['sha256'],feeds.digest('fixture'))
            with self.api.get(path+name,headers=auth) as response:
                self.assertEqual(response.data,b'fixture')
                self.assertIn('attachment',response.headers['Content-Disposition'])
            lab='Shiye-Lab-0.6.0.apk'
            (store.DATA/lab).write_bytes(b'lab')
            self.assertEqual(self.api.get(path+lab,headers=self.headers).status_code,401)
            self.assertIsNone(hub.package_label(lab))
            self.assertEqual(self.api.get(path+lab,headers=auth).status_code,404)
            window='FeedBridge-1.1.4-window-x86.fpk'
            (store.DATA/window).write_bytes(b'window')
            self.assertEqual(self.api.get(path+window,headers=self.headers).status_code,401)
            with self.api.get(path+window,headers=auth) as response:
                self.assertEqual(response.status_code,404)
            for file in ('admin','hub.sqlite','Shiye-1.0.0.apk.bak','secret.fpk',
                         window+'.part','FeedBridge-1.1.4-other-x86.fpk'):
                (store.DATA/file).touch()
                self.assertEqual(self.api.get(path+file,headers=auth).status_code,404)
            listed=self.api.get(path[:-1],headers=auth).json['files']
            self.assertEqual({f['name'] for f in listed},{name})

    def test_mobile_source_management(self):
        self.ingest(xml())
        key=self.call('items').json['items'][0]['id']
        with store.db(True) as c:
            c.execute('INSERT INTO state VALUES(?,1,1)',(key,))
        sources=lambda:{x['id']:x for x in self.call('sources').json['sources']}
        row=sources()[2]
        self.assertEqual(row['kind'],'rss')
        path='sources/2/edit'
        update=dict(name='新名字',label='资讯',kind='rss',url=row['value'],version=0)
        self.assertEqual(self.api.post('/api/v1/'+path,json=update).status_code,401)
        with patch('feeds.download') as fetch:
            self.assertEqual(self.call(path,'POST',update).status_code,200)
            self.assertEqual(self.call(path,'POST',update).status_code,412)
            fetch.assert_not_called()
        self.assertEqual(self.call('items?group=资讯').json['items'][0]['source_name'],'新名字')
        self.assertEqual(self.call('source-groups/rename','POST',dict(before='资讯',after='新闻')).json['count'],1)
        self.assertFalse(self.call('items?group=资讯').json['items'])
        self.assertEqual(self.call('items?group=新闻').json['items'][0]['id'],key)
        for enabled in (False,True):
            self.assertEqual(self.call('sources/2','PATCH',dict(enabled=enabled,archived=not enabled)).status_code,200)
            self.assertEqual(sources()[2]['archived'],not enabled)
            self.assertEqual(bool(self.call('items?group=新闻').json['items']),enabled)
            self.assertTrue(self.call('items?filter=starred').json['items'][0]['read'])
        self.assertEqual(self.call('sources/1/edit','POST',update).status_code,400)
        self.assertEqual(self.call('sources/1/edit','POST',dict(name='手册',label='资料',version=0)).status_code,200)

    def test_group_lifecycle_and_compatibility(self):
        def fetch():
            return self.call('sources').json
        def change(action,before='',after='',ids=None,version=None):
            data=dict(action=action,before=before,after=after,version=version or fetch()['group_version'])
            if ids is not None:
                data['members']=ids
            return self.call('source-groups/edit','POST',data)
        self.ingest(xml())
        key=self.call('items').json['items'][0]['id']
        self.call('items/'+key+'/state','PATCH',dict(read=True,starred=True))
        with store.db(True) as db:
            db.execute("INSERT INTO source_options(id,label) VALUES(2,'旧分组')")
        old=fetch()
        self.assertEqual(old['groups'],['旧分组'])
        self.assertEqual(change('create',after='新组',ids=[]).status_code,200)
        store.init()
        self.assertIn('新组',fetch()['groups'])
        self.assertEqual(change('save','新组','新组',[2],old['group_version']).status_code,412)
        self.assertEqual(change('save','新组','跨平台',[2,4,6]).json['changed'],3)
        self.assertEqual(self.call('items?group=跨平台').json['items'][0]['id'],key)
        self.assertIn('旧分组',fetch()['groups'])
        self.assertEqual(change('save','跨平台','跨平台',[2,6]).json['changed'],1)
        self.assertEqual(change('merge','跨平台','旧分组').json['changed'],2)
        self.assertEqual(change('delete','旧分组').json['changed'],2)
        self.assertEqual(fetch()['groups'],[])
        self.assertEqual(self.call('items?filter=starred').json['items'][0]['id'],key)
        self.assertTrue(self.call('items/'+key).json['read'])

    def test_group_two_devices_and_restart(self):
        # 两台独立配对的设备同时打开空组编辑器，后保存者必须重新获取成员版本。
        self.ingest(xml())
        second=hub.app.test_client()
        auth={'Authorization':'Bearer '+second.post('/api/v1/pair',json={'code':hub.make_code()}).json['token']}
        stale=second.get('/api/v1/sources',headers=auth).json
        change={'action':'create','after':'科技动态','version':stale['group_version'],'members':[2,4,6]}
        self.assertEqual(self.call('source-groups/edit','POST',change).status_code,200)
        conflict=second.post('/api/v1/source-groups/edit',headers=auth,json=dict(change,after='另一组'))
        self.assertEqual(conflict.status_code,412)
        store.init()
        other=second.get('/api/v1/sources',headers=auth).json
        self.assertEqual(other['groups'],['科技动态'])
        self.assertEqual([r['id'] for r in other['sources'] if r['label']=='科技动态'],[2,4,6])
        rename={'action':'save','before':'科技动态','after':'今日精选','version':other['group_version'],'members':[2]}
        self.assertEqual(second.post('/api/v1/source-groups/edit',headers=auth,json=rename).status_code,200)
        self.assertEqual(self.call('sources').json['groups'],['今日精选'])
        self.assertEqual(len(self.call('items?group=今日精选').json['items']),1)
        self.assertEqual(self.call('items?group=科技动态').json['items'],[])

    def test_group_input_and_archived(self):
        endpoint='source-groups/edit'
        def edit(**overrides):
            data={'action':'create','after':'关注','members':[2,4],
                  'version':self.call('sources').json['group_version']}
            return self.call(endpoint,'POST',{**data,**overrides})
        self.assertEqual(self.api.post('/api/v1/'+endpoint,json={}).status_code,401)
        for invalid in ['',' '*5,'z'*31,'a\nb']:
            self.assertEqual(edit(after=invalid).status_code,400)
        for invalid in [[2,2],[2,999],[True],'all',None]:
            self.assertEqual(edit(members=invalid).status_code,400)
        self.assertEqual(self.call('sources').json['groups'],[])
        self.assertEqual(edit().status_code,200)
        self.assertEqual(edit().status_code,409)
        self.call('sources/2','PATCH',dict(enabled=False,archived=True))
        self.assertEqual(edit(action='save',before='关注',after='资料').status_code,400)
        self.assertEqual(edit(action='save',before='关注',after='资料',members=[4]).status_code,200)
        self.call('sources/2','PATCH',dict(enabled=True))
        source=next(x for x in self.call('sources').json['sources'] if x['id']==2)
        self.assertEqual(source['label'],'资料')
        self.assertEqual(source['kind'],'rss')

    def test_replace_address_is_atomic(self):
        self.ingest(xml())
        key=self.call('items').json['items'][0]['id']
        with store.db(True) as c:
            previous=c.execute('SELECT * FROM sources WHERE id=2').fetchone()
            c.execute('INSERT INTO state VALUES(?,1,1)',(key,))
        def edit(**kw):
            data=dict(name='新频道',label='视频',kind='bili_video',url='12345',version=0)
            return self.call('sources/2/edit','POST',{**data,**kw})
        self.assertEqual(edit(kind='x',url='@_RSSHUB').status_code,409)
        self.assertEqual(edit(kind='rss',url='local:feedbridge').status_code,400)
        with patch('feeds.download',side_effect=TimeoutError):
            self.assertEqual(edit().status_code,422)
        with store.db() as c:
            self.assertEqual(c.execute('SELECT * FROM sources WHERE id=2').fetchone(),previous)
        with patch('feeds.download',return_value=xml('另一来源，同 GUID')):
            self.assertEqual(edit().status_code,200)
        with patch('feeds.download',return_value=xml('过期请求',guid='late')):
            hub.refresh(previous)
        store.init()
        rows=self.call('items?group=视频').json['items']
        self.assertEqual(len(rows),2)
        self.assertFalse(rows[0]['starred'])
        self.assertEqual(rows[1]['id'],key)
        self.assertTrue(rows[1]['starred'])
        with store.db() as c:
            self.assertFalse(c.execute('SELECT 1 FROM sources WHERE url=?',(previous['url'],)).fetchone())

    def test_pair(self):
        self.assertEqual(self.api.get('/api/v1/items').status_code,401)
        self.assertEqual(self.api.post('/api/v1/pair',json={'code':'12345678'}).status_code,401)
        self.assertEqual(self.call('session','DELETE').status_code,200)
        self.assertEqual(self.call('sources').status_code,401)

    def test_snapshot(self):
        self.ingest(xml())
        with patch.object(snapshots,'BACKUPS',store.DATA):
            path=store.DATA / snapshots.daily()
            self.assertIsNone(snapshots.daily())
            self.ingest(xml('第二版'))
            with closing(sqlite3.connect(path)) as restored:
                self.assertEqual(restored.execute('pragma integrity_check').fetchone()[0],'ok')
                self.assertEqual(restored.execute('select revision from items').fetchone()[0],1)
            with patch('snapshots.os.replace',side_effect=OSError):
                self.assertRaises(OSError,snapshots.snapshot,path)
            with closing(sqlite3.connect(path)) as restored:
                self.assertEqual(restored.execute('select revision from items').fetchone()[0],1)

    def test_browser_and_device_share_state(self):
        self.ingest(xml())
        (store.DATA/'admin').write_text('temporary')
        session=self.api.post('/admin/login',json={'password':'temporary'}).json['session']
        auth={'Authorization':'Admin '+session}
        item=self.call('items').json['items'][0]
        key=item['id']
        path='/admin/items/'+key+'/state'
        for headers in ({},self.headers):
            self.assertEqual(self.api.post(path,headers=headers,json={'read':True}).status_code,401)
        self.assertEqual(self.api.post(path,headers=auth,json={'read':'true'}).status_code,400)
        for _ in range(2):
            result=self.api.post(path,headers=auth,json={'starred':True})
            self.assertEqual(result.json,dict(id=key,read=False,starred=True))
        self.assertEqual(self.call('items?filter=starred').json['items'][0]['id'],key)
        self.call('items/'+key+'/state','PATCH',{'read':True})
        self.assertFalse(self.api.get('/api/v1/items?filter=unread',headers=auth).json['items'])
        self.assertTrue(self.api.get('/api/v1/items/'+key,headers=auth).json['read'])
        self.api.post(path,headers=auth,json={'starred':False})
        state=self.call('cache/check','POST',{'ids':[key]}).json['states'][key]
        self.assertTrue(state['read'])
        self.assertFalse(state['starred'])
        with store.db(True) as db:
            db.execute('UPDATE items SET active=0 WHERE id=?',(key,))
        self.assertEqual(self.api.post(path,headers=auth,json={'read':False}).status_code,404)

    def test_state_and_revision(self):
        self.ingest(xml())
        item=self.call('items').json['items'][0]
        path='items/'+item['id']
        for flag in ['read','starred','starred']:
            self.assertEqual(self.call(path+'/state','PATCH',{flag:True}).status_code,200)
        self.ingest(xml())
        self.ingest(xml('新文'))
        detail=self.call(path).json
        self.assertEqual(detail['body'],'新文')
        self.assertEqual(detail['revision'],2)
        self.assertTrue(detail['read'] and detail['starred'])
        self.assertEqual(len(self.call('items?filter=starred&q=新文').json['items']),1)
        self.assertFalse(self.call('items?filter=unread').json['items'])
        self.assertEqual(self.call(path+'/state','PATCH',{'read':1}).status_code,400)

    def test_cursor_and_sources(self):
        for n in range(7):
            self.ingest(xml(guid=str(n)))
        self.ingest(xml(guid='1'),3)
        page=self.call('items?limit=3').json
        self.ingest(xml(guid='later'))
        ids=[]
        while True:
            ids.extend(i['id'] for i in page['items'])
            if not page['next']:
                break
            page=self.call('items?limit=3&cursor='+page['next']).json
        self.assertEqual(len(set(ids)),8)
        self.assertEqual(len(ids),8)
        self.assertEqual(self.call('items?cursor=bad').status_code,400)
        widget=self.call('widget/highlights').json
        self.assertEqual(len(widget['items']),5)
        self.assertEqual(len(set(i['source_name'] for i in widget['items'][:2])),2)
        self.assertNotIn('body',widget['items'][0])

    def test_withdraw(self):
        self.ingest(xml(),1)
        item=self.call('items?filter=knowledge').json['items'][0]
        self.assertEqual(item['url'],'')
        self.ingest(b'<rss><channel/></rss>',1)
        self.assertEqual(self.call('items/'+item['id']).status_code,404)
        self.assertFalse(self.call('widget/highlights').json['items'])

    def test_source(self):
        with patch('feeds.download',return_value=xml()):
            data={'url':'https://example.org/test','name':'Test'}
            result=self.call('sources','POST',data)
            self.assertEqual(result.status_code,201)
            self.assertEqual(self.call('sources','POST',data).status_code,409)
            self.assertEqual(self.call('sources/'+str(result.json['id']),'PATCH',{'enabled':False}).status_code,200)
            self.assertFalse(self.call('items').json['items'])

    def test_channels(self):
        for kind, value in [('x','@reader'),('telegram','@Newsfeed'),('bili_video','45'),
                            ('bili_dynamic','45'),('weibo','23456')]:
            self.assertTrue(feeds.permitted_route(feeds.subscription(kind,value)))
        self.assertTrue(feeds.subscription('youtube','UC'+'x'*22).startswith('https://'))
        for value in ['../x','a?key=123','2/../../x','1#4','127.0.0.1']:
            self.assertRaises(ValueError,feeds.subscription,'bili_video',value)
            self.assertFalse(feeds.permitted_route('route:bilibili/user/video/'+value))
        self.assertEqual(self.call('sources','POST',{'kind':'x','name':'重复','url':'@_rsshub'}).status_code,409)
        with patch('feeds.download',return_value=xml()) as fetch:
            result=self.call('sources','POST',{'kind':'bili_video','name':'视频','url':'123'})
            self.assertEqual(result.status_code,201)
            fetch.assert_called_once_with('route:bilibili/user/video/123')
        self.assertEqual(len(self.call('items?filter=video').json['items']),1)

    def test_hot_and_regular_are_separate(self):
        self.ingest(xml(),8)
        self.ingest(xml(guid='replacement'),8)
        self.assertEqual(len(self.call('items?filter=hot').json['items']),1)
        self.assertFalse(self.call('items?filter=following').json['items'])
        self.assertFalse(self.call('widget/highlights?mode=latest').json['items'])

    def test_bad_fetch_keeps_snapshot(self):
        self.ingest(xml())
        with store.db() as c:
            source=c.execute('SELECT * FROM sources WHERE id=2').fetchone()
        with patch('feeds.download',side_effect=TimeoutError):
            hub.refresh(source)
        self.assertEqual(next(x['error'] for x in self.call('sources').json['sources'] if x['id']==2),'TimeoutError')
        self.assertEqual(len(self.call('items').json['items']),1)

    def test_inputs(self):
        for url in ['https://user@x.org','http://example.com','https://e.com:123/','file:///etc','local:feedbridge']:
            self.assertRaises(ValueError,feeds.public_url,url)
        self.assertRaises(ValueError,feeds.download,'https://127.0.0.1/')
        self.assertRaises(ValueError,feeds.parse,b'<!DOCTYPE rss><rss/>','')
        atom=b'<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>abc</id><title>x</title><link href="https://example.com/a"/><summary>ok</summary></entry></feed>'
        self.assertEqual(feeds.parse(atom,'')[0]['url'],'https://example.com/a')
        self.assertEqual(feeds.parse(xml('<![CDATA[<script>bad</script>safe]]>'),'')[0]['body'],'safe')

    def test_source_failure_recovery(self):
        self.ingest(xml(),6)
        with patch('feeds.download',side_effect=ValueError('http_503')):
            hub.run(True,6)
        page=self.call('items?source=6').json
        info=page['source_status']
        self.assertTrue(info['platform_url'].endswith('/2267573/dynamic'))
        self.assertNotIn('url',info)
        self.assertEqual(len(page['items']),1)
        self.assertEqual(info['failures'],1)
        self.assertGreater(info['due'],store.now())
        for active in [False,True]:
            self.call('sources/6','PATCH',{'enabled':active})
        self.assertEqual(self.call('refresh','POST',{'source':6}).status_code,429)
        with patch('feeds.download',return_value=xml('恢复后')) as read:
            hub.run(True,6)
            read.assert_not_called()
            with store.db(True) as c:
                c.execute('UPDATE sources SET due=0 WHERE id=6')
            hub.run(False,6)
            read.assert_called_once()
        current=self.call('items?source=6').json
        self.assertEqual(current['source_status']['failures'],0)
        self.assertEqual(current['items'][0]['revision'],2)
        self.assertEqual(feeds.platform_url('local:feedbridge'),'')
        self.assertEqual(feeds.platform_url('route:telegram/channel/x?token=hidden'),'')


if __name__=='__main__':
    unittest.main()

