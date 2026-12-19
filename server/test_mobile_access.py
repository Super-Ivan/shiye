"""双入口合同。虚构设备、临时数据库与模拟 Gunicorn 监听端口。"""
import os
import hashlib
import hmac
import secrets
import unittest
from unittest.mock import patch
from flask import Flask

import test_hub
from test_hub import hub,store
import mobile_gateway
from test_mobile_gateway import Listener,DIRECT,BACKUP


class MobileAccess(unittest.TestCase):
    ingest=test_hub.Contract.ingest
    call=test_hub.Contract.call

    def setUp(self):
        test_hub.Contract.setUp(self)
        (store.DATA/'admin').write_text('temporary')
        self.admin={'Authorization':'Admin '+self.api.post('/admin/login',json={'password':'temporary'}).json['session']}
        self.device=self.call('session').json['id']
        self.ingest(test_hub.xml('public'))
        self.ingest(test_hub.xml('private'),sid=3)
        self.keys={i['source']:i['id'] for i in self.call('items').json['items']}
        self.assertFalse(self.call('mobile-config').json['enabled'])
        self.enterContext(patch.dict(os.environ,HUB_MOBILE_DIRECT=DIRECT,HUB_MOBILE_BACKUP=BACKUP))
        self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))
        self.api.environ_base.update({'gunicorn.socket':Listener(8443)})

    def grant(self,ids):
        return self.api.post('/admin/devices/'+self.device,json={'mobile_sources':ids},headers=self.admin)

    def test_disable_before_enabling_roaming_is_persistent(self):
        self.config()
        with patch.dict(os.environ,HUB_PAIRED_ROAM='0'):
            self.assertEqual(self.grant([]).status_code,200)
        with patch.dict(os.environ,HUB_PAIRED_ROAM='1'):
            r=self.api.get('/api/v1/mobile-config',base_url='https://localhost',
                headers={**self.headers,'X-Shiye-Mobile':'1','X-Shiye-Roam':'1'})
            self.assertFalse(r.json['enabled'])
            self.assertIn(self.device,self.api.get('/admin/devices',headers=self.admin).json['remote']['blocked'])

    def test_existing_pair_auto_sync_and_explicit_close(self):
        url='/api/v1/mobile-config'
        headers={**self.headers,'X-Shiye-Mobile':'1','X-Shiye-Roam':'1'}
        def sync():
            return self.api.get(url,base_url='https://localhost',headers=headers).json
        self.assertFalse(sync()['enabled'])
        with patch.dict(os.environ,HUB_PAIRED_ROAM='1'):
            self.assertFalse(self.call('mobile-config').json['enabled'])
            self.assertFalse(self.api.get(url,headers=headers).json['enabled'])
            self.assertEqual(self.api.get(url,base_url='https://localhost').status_code,401)
            profile=sync()
            self.assertTrue(profile['follow'])
            self.assertEqual(profile['direct_token'],sync()['direct_token'])
            self.assertEqual(self.remote('session',profile['direct_token']).json['id'],self.device)
            self.grant([2])
            self.assertFalse(sync()['follow'])
            self.grant([])
            self.assertFalse(sync()['enabled'])
            self.assertFalse(sync()['enabled'])
            self.assertEqual(self.call('session').json['id'],self.device)
            self.assertEqual(self.call('session','DELETE').status_code,200)
            with store.db() as c:
                self.assertEqual(c.execute('SELECT count(*) FROM mobile_grants').fetchone()[0],0)

    def test_follow_current_and_future_subscriptions(self):
        endpoint='/admin/devices/'+self.device
        self.assertEqual(self.api.post(endpoint,headers=self.admin,json={'mobile_follow':True}).status_code,200)
        profile=self.call('mobile-config').json
        token=profile['direct_token']
        self.assertTrue(profile['follow'])
        with store.db(True) as c:
            sid=c.execute("INSERT INTO sources(name,url,category) VALUES('new','https://new.example.org/rss','subscription')").lastrowid
        self.ingest(test_hub.xml('new'),sid=sid)
        def check():
            feed='items?filter=following'
            expected=[x['id'] for x in self.call(feed).json['items'] if x['category']=='subscription']
            for name,origin in [('direct',DIRECT),('backup',BACKUP)]:
                result=self.remote(feed,profile[name+'_token'],origin=origin)
                self.assertEqual([x['id'] for x in result.json['items']],expected)
            return expected
        self.assertEqual(len(check()),3)
        with store.db(True) as c:
            c.execute('UPDATE sources SET enabled=0 WHERE id=?',(sid,))
        self.assertEqual(len(check()),2)
        with store.db(True) as c:
            c.execute("UPDATE sources SET enabled=1,url='https://changed.example.org/rss' WHERE id=?",(sid,))
            c.execute('UPDATE sources SET enabled=0 WHERE id IN (2,3)')
        self.assertEqual(len(check()),1)
        self.assertEqual(self.call('mobile-config').json['direct_token'],token)
        with store.db(True) as c:
            c.execute("UPDATE sources SET enabled=1 WHERE id IN (2,3)")
        self.grant([2])
        self.assertEqual(self.remote('session',token).status_code,401)
        self.assertFalse(self.call('mobile-config').json['follow'])
        self.grant([])
        self.assertFalse(self.call('mobile-config').json['enabled'])

    def config(self):
        self.assertEqual(self.grant([2]).status_code,200)
        profile=self.call('mobile-config').json
        self.assertTrue(profile['enabled'])
        return profile

    def remote(self,path,token,method='GET',data=None,origin=DIRECT):
        return self.api.open('/api/v1/'+path,method=method,base_url=origin,
            environ_overrides={'gunicorn.socket':Listener(8444)},json=data,
            headers={'Authorization':'Bearer '+token,'X-Forwarded-For':'203.0.113.7'})

    def test_proxy_http_is_opt_in_and_signed(self):
        def phone():
            return self.api.get('/api/v1/mobile-config',headers={**self.headers,'X-Shiye-Mobile':'1'}).json
        def send(path,auth,method='GET',body=b'',host=DIRECT[8:]):
            return self.api.open('/api/v1/'+path,base_url='http://'+host,method=method,data=body,
                content_type='application/json',environ_overrides={'gunicorn.socket':Listener(8444)},
                headers={'Authorization':auth,'X-Forwarded-Proto':'https'})
        self.assertEqual(send('session','Bearer test').status_code,403)
        with patch.dict(os.environ,HUB_MOBILE_HTTP='1'):
            self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))
            self.grant([2])
            self.assertFalse(self.call('mobile-config').json['enabled'])
            cfg=phone()
            self.assertTrue(cfg['signed'])
            key=hashlib.sha256(cfg['direct_token'].encode()).digest()
            def sign(path='session',method='GET',body=b'',offset=0):
                stamp=str(store.now()+offset)+'.'+secrets.token_hex(16)
                msg=f'{stamp}\n{DIRECT}\n{method}\n/api/v1/{path}\n'.encode()+body
                return 'Shiye1 '+stamp+'.'+hmac.digest(key,msg,'sha256').hex()
            auth=sign()
            self.assertEqual(send('session','Bearer '+cfg['direct_token']).status_code,401)
            self.assertEqual(send('session',sign(offset=-3600)).status_code,401)
            self.assertEqual(send('session',auth,host=BACKUP[8:]).status_code,401)
            self.assertEqual(send('items',auth).status_code,401)
            self.assertEqual(send('session',auth).status_code,200)
            self.assertEqual(send('session',auth).status_code,401)
            path='items/'+self.keys[2]+'/state'
            body=b'{"read":true}'
            proof=sign(path,'PATCH',body)
            self.assertEqual(send(path,proof,'PATCH',b'{"read":false}').status_code,401)
            self.assertEqual(send(path,proof,'PATCH',body).status_code,200)
            self.assertEqual(send('items?q=x',sign('items?q=y')).status_code,401)
            self.assertEqual(send('items?q=x',sign('items?q=x')).status_code,200)
            self.assertEqual(send('session',sign(),host='wrong.example.org').status_code,403)
            self.assertEqual(send('pair',sign('pair')).status_code,403)
            with patch.object(Listener,'getpeername',return_value=('10.0.0.7',1000)):
                self.assertEqual(send('session',sign()).status_code,403)
            self.grant([])
            self.assertEqual(send('session',sign()).status_code,401)

    def test_grants_and_revoke(self):
        self.assertFalse(self.call('mobile-config').json['enabled'])
        for ids in ([1],[2,2],[0],[True],'all',[777]):
            self.assertEqual(self.grant(ids).status_code,400)
        profile=self.config()
        a,b=profile['direct_token'],profile['backup_token']
        self.assertNotEqual(a,b)
        self.assertEqual(self.call('mobile-config').json,profile)
        self.assertEqual(self.remote('session',a).json['id'],self.device)
        self.assertEqual(self.remote('session',b,origin=BACKUP).json['id'],self.device)
        self.assertEqual(self.remote('session',b).status_code,401)
        self.assertEqual(self.remote('session',a,origin=BACKUP).status_code,401)
        self.assertEqual(self.remote('session',self.headers['Authorization'][7:]).status_code,401)
        self.assertEqual(self.remote('mobile-config',a).status_code,403)
        self.assertEqual(self.api.get('/api/v1/session',headers={'Authorization':'Bearer '+a}).status_code,401)
        self.assertEqual(self.api.get('/api/v1/mobile-config',headers=self.admin).status_code,401)
        self.assertEqual(self.grant([]).status_code,200)
        self.assertEqual(self.remote('session',a).status_code,401)
        self.assertEqual(self.call('session').status_code,200)
        fresh=self.config()['direct_token']
        self.assertNotEqual(a,fresh)
        self.call('session','DELETE')
        self.assertEqual(self.remote('session',fresh).status_code,401)
        with store.db() as c:
            self.assertEqual(c.execute('select count(*) from mobile_grants').fetchone()[0],0)

    def test_read_write_scope(self):
        a=self.config()['direct_token']
        allowed,other=self.keys[2],self.keys[3]
        for path in ['items','items?filter=following','widget/highlights']:
            item,=self.remote(path,a).json['items']
            self.assertEqual(item['id'],allowed)
            self.assertNotIn('native_id',item)
        row,=self.remote('sources',a).json['sources']
        self.assertEqual(row['id'],2)
        self.assertFalse({'value','url','platform_url'} & row.keys())
        self.assertNotIn('source_status',self.remote('items?source=3',a).json)
        self.assertEqual(self.remote('items/'+other,a).status_code,404)
        self.assertEqual(self.remote('items/'+other+'/state',a,'PATCH',{'starred':True}).status_code,404)
        self.assertEqual(self.remote('items/'+allowed+'/state',a,'PATCH',{'read':True,'starred':True}).status_code,200)
        self.assertTrue(self.call('items/'+allowed).json['starred'])
        self.assertFalse(self.call('items/'+other).json['starred'])
        self.assertEqual(set(self.remote('cache/check',a,'POST',{'ids':[allowed,other]}).json['states']),{allowed})
        self.assertEqual(self.remote('refresh',a,'POST',{}).status_code,403)
        self.assertEqual(self.remote('sources',a,'POST',{}).status_code,403)
        self.assertEqual(self.remote('session',a,'DELETE').status_code,403)
        self.assertEqual(self.remote('reports/'+other,a).status_code,403)

    def test_change_source_or_domain_invalidates(self):
        a=self.config()['direct_token']
        with patch.dict(os.environ,HUB_MOBILE_BACKUP='https://changed.example.org'):
            self.assertEqual(self.remote('session',a).status_code,401)
        with store.db(True) as c:
            c.execute('UPDATE sources SET enabled=0 WHERE id=2')
        self.assertEqual(self.remote('session',a).status_code,401)
        with store.db(True) as c:
            c.execute("UPDATE sources SET enabled=1,url='https://new.example.org/feed' WHERE id=2")
        self.assertEqual(self.remote('session',a).status_code,401)
        self.assertFalse(self.call('mobile-config').json['enabled'])

    def test_expiration_requires_lan_renewal(self):
        old=self.config()['direct_token']
        with store.db(True) as c:
            c.execute('UPDATE mobile_grants SET expires=1')
        self.assertEqual(self.remote('session',old).status_code,401)
        new=self.call('mobile-config').json['direct_token']
        self.assertNotEqual(old,new)
        self.assertEqual(self.remote('session',old).status_code,401)
        self.assertEqual(self.remote('session',new).status_code,200)

    def test_revocation_after_first_authorization(self):
        token=self.config()['direct_token']
        authorize=hub.mobile_access.authenticate
        def revoke(c,*args):
            grant=authorize(c,*args)
            if grant:
                with store.db(True) as other:
                    other.execute('DELETE FROM mobile_grants')
            return grant
        with patch.object(hub.mobile_access,'authenticate',side_effect=revoke):
            self.assertEqual(self.remote('items',token).status_code,401)

    def test_image_scope(self):
        raw=test_hub.xml('<![CDATA[<p>hello</p><img src="photo.png"/>]]>')
        self.ingest(raw)
        self.ingest(raw,sid=3)
        a=self.config()['direct_token']
        item=self.remote('items/'+self.keys[2],a).json
        self.assertNotIn('image',item)
        self.assertNotIn('native_id',item)
        self.assertNotIn('photo.png',str(item))
        index=next(x['image'] for x in item['layout']['parts'] if 'image' in x)
        path='/images/'+str(item['revision'])+'/'+str(index)
        with patch('rss_media.download',return_value=(b'fixture','image/png')) as download:
            self.assertEqual(self.remote('items/'+self.keys[3]+path,a).status_code,404)
            download.assert_not_called()
            self.assertEqual(self.remote('items/'+self.keys[2]+path,a).data,b'fixture')
        def revoke(_):
            with store.db(True) as c:
                c.execute('DELETE FROM mobile_grants')
            return b'withheld','image/png'
        with patch('rss_media.download',side_effect=revoke):
            denied=self.remote('items/'+self.keys[2]+path,a)
            self.assertEqual(denied.status_code,401)
            self.assertNotIn(b'withheld',denied.data)
