"""虚构 RSS 与授权手机测试。所有图片下载均拦截，不真实连接上游。"""
import os
import unittest
from unittest.mock import patch

from flask import Flask

import mobile_access
import mobile_gateway
import rss_media
import test_account_reading as reading
import feeds
import test_hub
import test_login_transport as login
from test_hub import store,hub


IMAGE='https://images.example.org/small.jpg'
BODY='https://images.example.org/part.webp'


class Cover(unittest.TestCase):
    inner=reading.AccountReading.inner
    lan=reading.AccountReading.lan
    signed=reading.AccountReading.signed
    login=login.Split.login
    ingest=test_hub.Contract.ingest
    call=test_hub.Contract.call

    def setUp(self):
        self.enterContext(patch.object(store,'DATA',store.DATA))
        login.Split.setUp(self)
        login.Split.activate(self)
        os.environ['HUB_MOBILE_HTTP']='1'
        self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))
        with hub.app.test_request_context():
            self.user=hub.reader_login(dict(username=login.USER,password=self.password),True)
        self.first=self.user['routes']['direct_token']
        self.fetch=self.enterContext(patch.object(rss_media,'download',return_value=(b'fixture','image/webp')))

    def article(self,sid=2,*,image=IMAGE,body='text'):
        raw=test_hub.xml('<![CDATA['+body+']]>')
        if image:
            raw=raw.replace(b'</item>',f'<enclosure type="image/jpeg" url="{image}"/></item>'.encode())
        self.ingest(raw,sid)
        local,=self.lan(f'items?source={sid}')['items']
        remote,=self.inner(f'items?source={sid}')['items']
        self.assertEqual(local['id'],remote['id'])
        self.assertNotIn('image',remote)
        self.assertNotIn('images.example.org',repr(remote))
        self.assertTrue(local['cover'] and remote['cover'])
        key=local['id']
        path=f'items/{key}/images/{local["revision"]}/9999'
        return key,path

    def test_enclosure_only_video_and_inline(self):
        key,path=self.article(body='<img src="'+BODY+'">')
        detail=self.inner('items/'+key)
        self.assertTrue(detail['cover'])
        self.assertNotIn('images.example.org',repr(detail))
        first=detail['layout']['parts'][0]
        self.assertFalse(first.get('cover'))
        self.assertEqual(self.call(path).data,b'fixture')
        self.fetch.assert_called_once_with(IMAGE)
        self.assertEqual(self.signed(path).data,b'fixture')
        self.assertEqual(self.signed(path[:-4]+str(first['image'])).data,b'fixture')
        self.fetch.assert_called_with(BODY)
        for sid in (7,6):
            with self.subTest(sid=sid):
                key,path=self.article(sid=sid)
                self.assertEqual(self.inner('items/'+key)['kind'],'video' if sid==7 else 'article')
                self.assertEqual(self.signed(path).data,b'fixture')

    def test_shared_cover_and_inline(self):
        key,path=self.article(image=None,body='<p>Intro</p><img src="'+IMAGE+'">')
        for reader in (self.lan,self.inner):
            item=reader('items/'+key)
            part=next(p for p in item['layout']['parts'] if 'image' in p)
            self.assertTrue(item['cover'] and part['cover'])
        self.assertEqual(self.signed(path).data,b'fixture')

    def test_lazy_image_and_legacy_invalid_cover(self):
        key,path=self.article(image=None,body='<img data-src="'+BODY+'">')
        self.assertTrue(self.inner('items/'+key)['layout']['parts'][0]['cover'])
        self.assertEqual(self.signed(path).data,b'fixture')
        self.fetch.assert_called_with(BODY)
        with store.db(True) as c:
            row=c.execute("SELECT i.title,i.body,i.url,r.layout FROM items i JOIN rss_layouts r ON r.item=i.id WHERE i.id=?",(key,)).fetchone()
            invalid='http://example.org/old.jpg'
            fp=feeds.content_fingerprint(row['title'],row['body'],row['url'],invalid,row['layout'])
            c.execute('UPDATE items SET image=?,fingerprint=?,revision=revision+1 WHERE id=?',(invalid,fp,key))
        self.assertTrue(self.inner('items/'+key)['layout']['parts'][0]['cover'])
        self.assertEqual(self.signed(path.replace('/1/','/2/')).data,b'fixture')
        self.fetch.assert_called_with(BODY)

    def test_image_never_uses_lan_or_local_routes(self):
        self.ingest(test_hub.xml('<![CDATA[<img src="https://127.0.0.1/blocked">]]>'))
        item,=self.inner('items')['items']
        self.assertFalse(item['cover'])
        base='items/'+item['id']+'/images/1/'
        for index in ('0','9999'):
            self.assertEqual(self.signed(base+index).status_code,404)
        with store.db(True) as c:
            c.execute("UPDATE sources SET url='local:manual:fixed' WHERE id=2")
        self.assertFalse(self.lan('items')['items'][0]['cover'])
        self.assertEqual(self.call(base+'9999').status_code,404)
        self.fetch.assert_not_called()

    def test_pause_archive_tamper_and_revision(self):
        key,path=self.article()
        self.assertEqual(self.call(path+'?src=other').status_code,400)
        self.assertEqual(self.call(path[:-4]+'9998').status_code,404)
        self.assertEqual(self.api.get('/api/v1/'+path).status_code,401)
        self.article(image=BODY)
        self.assertEqual(self.signed(path).status_code,404)
        path=path.replace('/1/','/2/')
        with store.db(True) as c:
            c.execute('UPDATE items SET image=? WHERE id=?',(IMAGE,key))
        self.assertEqual(self.signed(path).status_code,404)
        with store.db(True) as c:
            c.execute('UPDATE items SET image=? WHERE id=?',(BODY,key))
            c.execute('INSERT INTO source_options(id,archived) VALUES(2,1)')
        self.assertEqual(self.call(path).status_code,404)
        self.assertFalse(self.lan('items/'+key)['cover'])
        self.call('sources/2','PATCH',dict(enabled=False))
        self.assertFalse(self.inner('items/'+key)['cover'])
        self.fetch.assert_not_called()

    def test_recheck_during_download(self):
        _,path=self.article()
        def pause(url):
            with store.db(True) as c:
                c.execute('UPDATE sources SET enabled=0 WHERE id=2')
            return b'hidden','image/jpeg'
        self.fetch.side_effect=pause
        self.assertEqual(self.call(path).status_code,404)
        self.call('sources/2','PATCH',dict(enabled=True))
        def revoke(url):
            with store.db(True) as c:
                mobile_access.authorize(c,store.digest(self.user['token']),[])
            return b'hidden','image/jpeg'
        self.fetch.side_effect=revoke
        self.assertEqual(self.signed(path).status_code,401)
        self.assertEqual(self.fetch.call_count,2)

    def test_account_only_hot_and_fixed_grant(self):
        with store.db() as c:
            hot=c.execute("SELECT id FROM sources WHERE category='hot'").fetchone()[0]
        _,path=self.article(hot)
        self.assertEqual(self.signed(path).data,b'fixture')
        self.article(2)
        with store.db(True) as c:
            device=store.digest(self.user['token'])
            mobile_access.authorize(c,device,[2])
            self.first=mobile_access.config(c,device,self.user['token'])['direct_token']
        self.assertEqual(self.signed(path).status_code,404)
        self.assertEqual(self.fetch.call_count,1)
