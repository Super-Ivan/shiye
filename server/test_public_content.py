"""多账号合并公开抓取与大正文，不合并个性化信息。"""
import sqlite3
import unittest
from contextlib import closing
from unittest.mock import patch

import accounts
import fetch_control
import public_content
import snapshots
import test_accounts
import test_article_links
from test_hub import hub,store,feeds


class Pool(unittest.TestCase):
    setUp=test_accounts.Accounts.setUp
    web=test_accounts.Accounts.web
    device=test_accounts.Accounts.device
    request=test_accounts.Accounts.request
    url='route:telegram/channel/fixture'
    text='公开内容与长文本 '*160

    def ingest(self,name,body,source=None):
        url=source or self.url
        raw=test_article_links.sample(body+' <a href="https://example.org/story">链接</a>')
        with store.use(name),store.db(True) as c:
            c.execute("INSERT OR IGNORE INTO sources(name,url,category) VALUES(?,?,'subscription')",(name,url))
            row=c.execute('SELECT * FROM sources WHERE url=?',(url,)).fetchone()
            store.ingest(c,row,feeds.parse(raw,url))
            return c.execute('SELECT id FROM items WHERE source=?',(row['id'],)).fetchone()[0]

    def test_read_search_revisions_and_restore(self):
        self.assertIsNone(accounts.create('bob',test_accounts.MEMBER['password']))
        key=self.ingest('alice',self.text)
        self.ingest('bob',self.text)
        with closing(sqlite3.connect(public_content._file())) as shared:
            self.assertEqual(shared.execute('SELECT count(*) FROM objects').fetchone()[0],2)
        self.assertNotIn('public-content.sqlite',[p.name for p in store.DATA.iterdir()])
        self.assertNotIn('public-content',accounts.members())
        device=self.device()
        one='/api/v1/items/'+key
        self.assertIn('公开内容',self.request(one,device)['body'])
        self.assertIn('layout',self.request(one,device))
        self.assertEqual(self.request('/api/v1/items?q=公开',device)['items'][0]['source_name'],'alice')
        self.request(one+'/state',device,dict(starred=True),method='PATCH')
        self.ingest('bob','只属于另一版')
        with store.use('bob'),store.db() as c:
            self.assertEqual(store.query(c,dict(filter='starred'))['items'],[])
            self.assertIn('另一版',store.query(c,{})['items'][0]['excerpt'])
        self.assertIn('公开内容',self.request(one,device)['body'])
        dest=store.DATA/'test.sqlite'
        with store.use('alice'):
            snapshots.snapshot(dest)
            with store.db(True) as c:
                self.assertIsNone(c.execute('SELECT body FROM items').fetchone()[0])
                public_content.expand(c)
                self.assertFalse(public_content.present(c))
        with closing(sqlite3.connect(dest)) as c:
            self.assertIn('公开内容',c.execute('SELECT body FROM items').fetchone()[0])
            self.assertTrue(c.execute('SELECT layout FROM rss_layouts').fetchone()[0])
            self.assertFalse(public_content.present(c))

    def test_older_writer_and_materialized_export(self):
        key=self.ingest('alice',self.text)
        with store.use('alice'),store.db(True) as c:
            c.execute("UPDATE items SET body='已更新' WHERE id=?",(key,))
            c.execute('DELETE FROM rss_layouts')
            public_content.expand(c)
            self.assertEqual(c.execute('SELECT body FROM items').fetchone()[0],'已更新')
            self.assertFalse(public_content.present(c))

    def test_no_private_or_custom_source(self):
        self.ingest('alice',self.text,'https://example.org/feed?k=private')
        self.assertFalse(public_content._file().exists())
        with store.use('alice'),store.db() as c:
            self.assertFalse(public_content.present(c))

    def test_background_only(self):
        data=test_article_links.sample('example')
        charges=[]
        with patch.object(feeds,'download',return_value=data) as fetch:
            for url in (self.url,'https://example.org/feed?private=1'):
                for user in ('alice','bob'):
                    with store.use(user):
                        fetch_control.rows(url,lambda:charges.append(user),background=True)
            with store.use('alice'):
                fetch_control.rows(self.url,lambda:None,background=True)
        self.assertEqual(fetch.call_count,4)
        self.assertEqual(charges,['alice','bob']*2)
