"""公开 X 获取与旧订阅兼容。所有上游响应均为合成数据。"""
import unittest
from unittest.mock import patch
import test_governance as setup
from test_hub import hub, store, feeds, xml
import fxembed
import x_sources
import fetch_control
import source_health
import personal_data


class PublicX(unittest.TestCase):
    request=setup.Governance.request
    device=setup.Governance.device
    web=setup.Governance.web
    path='/api/v1/sources'
    url='https://x.com/author/status/1234567890'

    def setUp(self):
        setup.Governance.setUp(self)
        self.fx=self.enterContext(patch.object(fxembed,'fetch',return_value=('名字',[self.row()])))
        self.payload=dict(name='Custom',kind='x',url='Author',label='')
        self.feed.return_value=xml('old',guid='rsshub-old').replace(b'2026',b'2020').replace(b'https://example.org/a',
            b'https://twitter.com/Author/status/1234567890?from=feed')

    def row(self):
        return fxembed._row(dict(text='public text',created_timestamp=1700000000),self.url,False)

    def add(self,**fields):
        return self.request(self.path,self.phone,{**self.payload,**fields},status=201)['id']

    def catalog(self):
        return self.request(self.path,self.phone)['sources']

    def test_preview_cache_and_preference_scope(self):
        result=self.request(self.path+'/resolve',self.phone,dict(kind='x',url='@Author'))
        self.assertTrue(result['supports_x_filters'])
        self.assertEqual(result['name'],'名字')
        sid=self.add()
        self.fx.assert_called_once()
        self.feed.assert_not_called()
        row=self.catalog()[0]
        self.assertFalse(row['include_replies'] or row['include_reposts'])
        self.assertEqual(row['name'],'Custom')
        edit='/admin/sources/'+str(sid)+'/edit'
        self.request(edit,self.member,dict(self.payload,version=0,include_replies='1'),status=400)
        self.request(edit,self.member,dict(self.payload,version=0,include_replies=True))
        self.request(edit,self.member,dict(self.payload,version=0,include_reposts=True),status=412)
        self.request(edit,self.member,dict(self.payload,version=1))
        self.assertTrue(self.catalog()[0]['include_replies'])
        with store.use('alice'):
            hub.run(True)
            with store.db() as c:
                self.assertTrue(personal_data.catalog(c)['sources'][0]['include_replies'])
        self.assertEqual(self.fx.call_count,2)
        self.assertTrue(self.fx.call_args.kwargs['replies'])
        self.assertFalse(self.fx.call_args.kwargs['reposts'])
        self.assertEqual(self.catalog()[0]['count'],1)
        self.assertEqual(fetch_control.snapshot()['x']['provider'],'FxEmbed')

    def test_switch_provider_preserves_legacy_identity(self):
        self.fx.side_effect=TimeoutError()
        sid=self.add()
        with store.use('alice'):
            with store.db(True) as c:
                c.execute('DELETE FROM items WHERE source=?',(sid,))
                original=c.execute('SELECT * FROM sources WHERE id=?',(sid,)).fetchone()
                store.ingest(c,original,feeds.parse(self.feed.return_value,original['url']))
                key=c.execute('SELECT id FROM items WHERE source=?',(sid,)).fetchone()[0]
                c.execute('INSERT INTO state VALUES(?,1,1)',(key,))
            self.fx.side_effect=None
            hub.run(True)
            self.fx.side_effect=ValueError('http_503')
            hub.run(True)
            with store.db() as c:
                rows=c.execute('SELECT id,read,starred,body FROM items JOIN state USING(id) WHERE source=?',(sid,)).fetchall()
                self.assertEqual([tuple(i) for i in rows],[(key,1,1,'public text')])
        self.assertEqual(self.catalog()[0]['count'],1)
        with patch.object(source_health,'_healthy',return_value=False):
            summary=self.request('/admin/source-health',self.owner)
        self.assertEqual(next(i['provider'] for i in summary['platforms'] if i['kind']=='x'),'RSSHub')
        self.assertNotIn(self.url,repr(summary))

    def test_return_to_original_after_different_source(self):
        sid=self.add(pending=True)
        edit=self.path+'/'+str(sid)+'/edit'
        self.request(edit,self.phone,dict(kind='rss',url='https://example.org/feed',name='Other',label='',version=0))
        with store.use('alice'),store.db(True) as c:
            c.execute('INSERT INTO state SELECT id,1,1 FROM items WHERE source=?',(sid,))
        self.request(edit,self.phone,dict(self.payload,version=1))
        with store.use('alice'),store.db() as c:
            rows=c.execute('SELECT body,starred FROM items LEFT JOIN state USING(id) WHERE source=? ORDER BY seq',(sid,)).fetchall()
            self.assertEqual([tuple(i) for i in rows],[('old',1),('public text',None)])

    def test_filter_empty_and_retry(self):
        self.fx.side_effect=fxembed.FilteredEmpty('Sample')
        self.assertEqual(self.request(self.path+'/resolve',self.phone,dict(kind='x',url='author'))['name'],'Sample')
        sid=self.add(pending=True)
        with store.use('alice'):
            hub.run(False)
        self.feed.assert_not_called()
        self.assertEqual(self.catalog()[0]['status'],'empty_feed')
        self.fx.side_effect=None
        self.request(self.path+'/'+str(sid)+'/edit',self.phone,dict(self.payload,version=0,include_replies=True))
        with store.use('alice'):
            hub.run(False)
        self.assertEqual(self.catalog()[0]['status'],'ok')

    def test_existing_dynamic_is_preserved(self):
        payload=dict(name='Legacy',url='234',kind='bili_dynamic',label='')
        self.request(self.path,self.phone,payload,status=400)
        self.request(self.path,self.phone,dict(payload,pending=True),status=400)
        with store.use('alice'),store.db(True) as c:
            sid=c.execute("INSERT INTO sources(name,url,category) VALUES(?,?,'subscription')",
                          ('Old',feeds.subscription('bili_dynamic','234'))).lastrowid
        self.request(self.path+'/'+str(sid)+'/edit',self.phone,dict(payload,version=0))
        self.assertEqual(self.catalog()[0]['kind'],'bili_dynamic')
        self.request(self.path+'/'+str(sid)+'/edit',self.phone,dict(payload,url='345',version=1),status=400)
        self.feed.assert_not_called()
    def test_partial_persists_until_complete(self):
        self.fx.return_value=('author',fxembed.Rows([self.row()],'standard',True))
        sid=self.add(include_replies=True)
        self.assertTrue(self.catalog()[0]['x_partial'])
        with patch.object(source_health,'_healthy',return_value=False):
            health=next(row for row in source_health.report()['platforms'] if row['kind']=='x')
        self.assertEqual((health['path'],health['partial']),('standard',True))
        with store.use('alice'):
            self.fx.return_value=('author',fxembed.Rows([self.row()],'with_replies',False))
            hub.run(True)
        self.assertFalse(self.catalog()[0]['x_partial'])
        self.fx.side_effect=TimeoutError()
        with store.use('alice'):
            hub.run(True)
        self.assertTrue(self.catalog()[0]['x_partial'])
        self.assertEqual(self.catalog()[0]['count'],1)

    def test_limits_and_204_keep_content(self):
        sid=self.add()
        with store.use('alice'):
            self.fx.side_effect=fxembed.NoUpdates()
            hub.run(True)
        before=self.catalog()[0]
        self.assertEqual((before['count'],before['status']),(1,'ok'))
        with store.use('alice'):
            self.fx.side_effect=fxembed.RouteLimited(3601)
            hub.run(True)
        self.feed.assert_not_called()
        row=self.catalog()[0]
        self.assertGreaterEqual(row['next_retry'],store.now()+3599)
        self.assertEqual((row['status'],row['count']),('rate_limited',1))
        self.request(self.path+'/'+str(sid)+'/edit',self.phone,dict(self.payload,version=0,include_replies=True))
        self.assertEqual(self.catalog()[0]['next_retry'],row['next_retry'])

    def test_no_switch_on_denial(self):
        for code in ('http_401','http_403','http_429'):
            self.fx.side_effect=ValueError(code)
            self.request(self.path,self.phone,self.payload,status=422)
        self.feed.assert_not_called()

    def test_both_sources_fail_and_recover(self):
        sid=self.add()
        self.fx.side_effect=ValueError('http_500')
        self.feed.side_effect=ValueError('guest_unavailable')
        with store.use('alice'):
            hub.run(True)
            hub.run(True)
        row=self.catalog()[0]
        self.assertEqual((row['status'],row['count']),('guest_unavailable',1))
        self.assertEqual(self.feed.call_count,1)
        self.fx.side_effect=None
        with store.use('alice'):
            with store.db(True) as c:
                c.execute('UPDATE sources SET due=0 WHERE id=?',(sid,))
            hub.run(False)
        self.assertEqual(self.catalog()[0]['status'],'ok')
