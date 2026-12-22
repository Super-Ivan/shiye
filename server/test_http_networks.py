"""HTTP 私网名单只扩展指定的本地明文入口，使用临时目录和模拟套接字。"""
import ipaddress
import os
import unittest
from unittest.mock import patch
from flask import Flask
import mobile_gateway
import test_governance as base
from test_hub import hub, store

URL='/admin/accounts/http-networks'
LOCAL='192.168.80.12'
OTHER='192.168.81.5'
EXTRA='192.168.81.0/24'


class Socket:
    def __init__(self,peer,port):
        self.peer=peer
        self.port=port
    def getsockname(self):
        return ('0.0.0.0',self.port)
    def getpeername(self):
        return (self.peer,50001)


class Networks(unittest.TestCase):
    request=base.Governance.request
    device=base.Governance.device
    web=base.Governance.web

    def setUp(self):
        base.Governance.setUp(self)
        self.amend=dict(base='192.168.80.0/24',previous=[],networks=[EXTRA])
        self.enterContext(patch.dict(os.environ,HUB_SCHEDULE='1',HUB_NETWORK=self.amend['base'],
            HUB_WEB_HOST='192.168.80.1:18445',HUB_MOBILE_DIRECT='https://mobile.example.org',
            HUB_MOBILE_DIRECT_PEER='192.168.81.10',HUB_MOBILE_BACKUP=''))
        self.enterContext(patch.object(hub,'lan',ipaddress.ip_network(self.amend['base'])))
        self.enterContext(patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))))

        self.owner={'Authorization':'Admin '+self.call('/admin/login',LOCAL,data={'password':'owner-fixture'})['session']}
        self.member={'Authorization':'Admin '+self.call('/admin/login',LOCAL,data=base.MEMBER)['session']}

    def call(self,path='/api/v1/entry',client=OTHER,*,secure=False,user=None,data=None,status=200,extra=None):
        origin='https://192.168.80.1:18443' if secure else 'http://192.168.80.1:18445'
        headers=dict(user or {})
        if path.startswith('/api/') and not secure:
            headers['X-Shiye-LAN']='1'
        elif data:
            headers['Origin']=origin
        env={'REMOTE_ADDR':client,'gunicorn.socket':Socket(client,8443 if secure else 8445)}
        r=self.api.open(path,method='GET' if data is None else 'POST',base_url=origin,json=data,
                        headers=headers,environ_overrides={**env,**(extra or {})})
        self.assertEqual(r.status_code,status,path)
        return r.json if r.is_json else None

    def save(self,body,status=200):
        return self.call(URL,LOCAL,user=self.owner,data=body,status=status)

    def test_add_edit_remove(self):
        self.call(status=403)
        self.call(client=LOCAL)
        self.save(self.amend)
        self.assertEqual(self.call('/admin/accounts',LOCAL,user=self.owner)['http_networks']['networks'],[EXTRA])
        self.call()
        self.call('/api/v1/self/profile',user=self.phone)
        self.call('/api/v1/session',user=self.phone)
        self.call('/api/v1/login',data=base.MEMBER)
        self.call(secure=True,status=403)
        self.call(client='192.168.81.10',status=403)
        self.call(extra={'REMOTE_ADDR':LOCAL,'gunicorn.socket':Socket('192.168.82.1',8445)},status=403)
        self.call(extra={'HTTP_HOST':'other.example.org'},status=403)
        self.call(extra={'HTTP_X_FORWARDED_FOR':LOCAL},status=403)
        self.call('/api/v1/mobile-config',status=403)
        self.call('/inbox/v1/submit',user={'X-Shiye-Grant':'x'},data={},status=403)
        self.assertEqual(self.call('/api/v1/self/grants',user=self.phone)['delivery_mode'],'unavailable')
        self.call(URL,user=self.owner,data=self.amend,status=403)
        self.assertNotIn('http_networks',self.call('/admin/accounts',user=self.owner))
        self.call('/api/v1/self/grants',user=self.phone,
                  data=dict(agent='assistant',task='daily',name='example',password=base.MEMBER['password']),status=403)
        self.save(self.amend,409)
        self.save(dict(self.amend,previous=[EXTRA],networks=['192.168.81.4/32']))
        self.call(status=403)
        self.call(client='192.168.81.4')
        self.save(dict(self.amend,previous=['192.168.81.4/32'],networks=[]))
        self.call(client='192.168.81.4',status=403)
        self.call(client=LOCAL)

    def test_invalid_or_unauthorized(self):
        self.call(URL,LOCAL,user=self.member,data=self.amend,status=403)
        self.call(URL,LOCAL,data=self.amend,status=401)
        for values in [['0.0.0.0/0'],['8.8.8.8/32'],[EXTRA,EXTRA],['192.168.81.4/24'],[LOCAL],
                       ['192.168.80.0/25'],['192.168.81.0/24','192.168.81.4/32'],['127.0.0.1/32'],
                       ['fd00::/64'],[None],None]:
            self.save(dict(self.amend,networks=values),400)
        self.call(status=403)
        self.save(self.amend)
        path=store.account_root()/'http-networks.json'
        self.assertTrue(path.exists())
        path.write_text('not-json')
        self.call(status=403)
        self.call(client=LOCAL)

    def test_metadata_and_access_survive_restart_and_revert(self):
        self.save(self.amend)
        with patch.object(hub.app,'wsgi_app',mobile_gateway.wrap(Flask.wsgi_app.__get__(hub.app))):
            self.call()
            path=store.account_root()/'http-networks.json'
            path.rename(store.account_root()/'http-networks.json.bak')
            self.call(status=403)
            self.call(client=LOCAL)
