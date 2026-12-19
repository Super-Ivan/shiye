"""以虚构监听套接字检查远程入口。无网络、无家庭配置、无需设备身份。"""
import os
from pathlib import Path
import unittest
from unittest.mock import patch

from werkzeug.test import Client
from werkzeug.wrappers import Response

import mobile_gateway


DIRECT = 'https://reader.example.org'
BACKUP = 'https://backup.example.org:9443'
TOKEN = 'Bearer ' + 'x'*43
ITEM = 'a'*32
PREFIX = '/api/v1/'


class Listener:
    def __init__(self, port):
        self.port = port

    def getsockname(self):
        return ('0.0.0.0', self.port)

    def getpeername(self):
        return ('127.0.0.1',50000)


class MobileGateway(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, HUB_MOBILE_DIRECT=DIRECT, HUB_MOBILE_BACKUP=BACKUP))
        self.calls = []

        def downstream(env, start):
            self.calls.append(env.copy())
            return Response('ok', headers={'Set-Cookie':'test=1', 'Cache-Control':'public'})(env, start)

        self.client = Client(mobile_gateway.wrap(downstream), use_cookies=False)

    def call(self, path='session', method='GET', *, origin=DIRECT, port=8444,
             headers=None, env=None, **kwargs):
        extra = {} if port is None else {'gunicorn.socket':Listener(port)}
        return self.client.open(path if path.startswith('/') else PREFIX+path, method=method,
                                base_url=origin, headers={'Authorization':TOKEN, **(headers or {})},
                                environ_overrides={**extra, **(env or {})}, **kwargs)

    def test_backup_chunked(self):
        import io
        with patch.dict(os.environ,HUB_MOBILE_HTTP='1',HUB_PUBLIC_LOGIN='1',HUB_LOGIN_LAN='https://127.0.0.1:18443',
                        HUB_PAIRED_ROAM='1',HUB_PRIMARY_USER='fixture'):
            def upstream(env,start):
                self.assertNotIn('HTTP_TRANSFER_ENCODING',env)
                self.assertEqual(int(env['CONTENT_LENGTH']),len(env['wsgi.input'].read()))
                return Response('ok')(env,start)
            client=Client(mobile_gateway.wrap(upstream),use_cookies=False)
            def call(body=b'',post=False,host=BACKUP,**extra):
                env={'gunicorn.socket':Listener(8444),'wsgi.input_terminated':True,
                     'HTTP_TRANSFER_ENCODING':'chunked','wsgi.input':io.BytesIO(body),**extra}
                return client.open(PREFIX+('connect' if post else 'entry'),method='POST' if post else 'GET',
                    base_url=host.replace('https:','http:'),content_type='application/json',
                    environ_overrides=env).status_code
            self.assertEqual(call(),200)
            self.assertEqual(call(b'x'),400)
            self.assertEqual(call(b'{}',True),200)
            self.assertEqual(call(b'x'*8193,True),413)
            self.assertEqual(call(host=DIRECT),403)
            self.assertEqual(call(CONTENT_LENGTH='0'),403)
            self.assertEqual(call(HTTP_TRANSFER_ENCODING='unknown'),403)
            self.assertEqual(call(HTTP_COOKIE='test'),403)
            self.assertEqual(call(**{'wsgi.input_terminated':False}),403)

    def test_reason_only_once(self):
        with self.assertLogs(level='WARNING') as logs:
            for _ in range(2):
                r=self.call(origin=BACKUP,headers={'Cookie':'private_fixture'})
                self.assertEqual(r.status_code,403)
                self.assertEqual(r.json,{'error':'mobile_denied'})
        self.assertEqual(len(logs.output),1)
        self.assertTrue(logs.output[0].endswith('category=cookie'))
        self.assertNotIn('private_fixture',repr(logs.output))
        self.assertNotIn(BACKUP,repr(logs.output))

    def test_config(self):
        self.assertEqual(mobile_gateway.origins(), (DIRECT, BACKUP))
        with patch.dict(os.environ, HUB_MOBILE_DIRECT='', HUB_MOBILE_BACKUP=''):
            self.assertEqual(mobile_gateway.origins(), ('', ''))
        for bad in ('', 'http://example.org', 'https://a.example.org/', 'https://example.org?q=x',
                    'https://u@example.org', 'https://example.org:0', 'https://example.org:90000',
                    'https://example.org#x', 'https://127.0.0.1', 'https://*.example.org', BACKUP):
            with self.subTest(bad=bad), patch.dict(os.environ, HUB_MOBILE_DIRECT=bad):
                with self.assertRaises(ValueError):
                    mobile_gateway.origins()

    def test_shared_android_routes(self):
        path=Path(__file__).resolve().parents[1]/'tests/mobile_routes.tsv'
        for line in path.read_text(encoding='utf8').splitlines():
            allowed,method,route=line.split()
            with self.subTest(route=route):
                options={} if method=='GET' else dict(json={'read':True})
                resp=self.call(route,method,**options)
                self.assertEqual(resp.status_code==200,allowed=='1')

    def test_listener_is_the_only_boundary(self):
        with patch.object(Listener,'getpeername',return_value=('10.0.0.7',42101)):
            self.assertEqual(self.call(headers={'X-Forwarded-For':'127.0.0.1'}).status_code,403)
        fake = {'shiye.mobile':True, 'shiye.origin':DIRECT, 'SERVER_PORT':'8444'}
        self.assertEqual(self.call('/admin/releases', port=8443, origin='https://lan.example.org',
                                   env=fake).status_code, 200)
        self.assertNotIn('shiye.mobile', self.calls[-1])
        self.assertNotIn('shiye.origin', self.calls[-1])
        self.assertEqual(self.call('/admin/releases', env={'SERVER_PORT':'8443'}).status_code, 403)
        for port in (None, 443, 8080):
            self.assertEqual(self.call(port=port, env=fake).status_code, 403)
        with patch.dict(os.environ, HUB_MOBILE_DIRECT='', HUB_MOBILE_BACKUP=''):
            local = Client(mobile_gateway.wrap(Response('lan')))
            self.assertEqual(local.get('/').status_code, 200)
            self.assertEqual(local.get('/', environ_overrides={'gunicorn.socket':Listener(8444)}).status_code, 403)

    def test_host_https_and_headers(self):
        for origin in ('http://reader.example.org', 'https://backup.example.org',
                       'https://reader.example.org.invalid', 'https://reader.example.org:8444'):
            self.assertEqual(self.call(origin=origin).status_code, 403)
        for header in ('Origin','Proxy-Authorization','X-HTTP-Method-Override','X-Original-URL',
                       'X-Forwarded-Authorization','Transfer-Encoding'):
            with self.subTest(header=header):
                self.assertEqual(self.call(headers={header:'test'}).status_code, 403)
        self.assertEqual(self.call(env={'HTTP_COOKIE':'test=1'}).status_code, 403)
        self.assertFalse(self.calls)
        for origin in (DIRECT,BACKUP):
            response = self.call(origin=origin, headers={'X-Forwarded-For':'198.51.100.1',
                'X-Real-IP':'192.0.2.1', 'Forwarded':'host=bogus', 'X-Forwarded-Host':'other.invalid',
                'CF-Connecting-IP':'203.0.113.1'})
            self.assertEqual(response.status_code, 200)
            env = self.calls[-1]
            self.assertIs(env['shiye.mobile'], True)
            self.assertEqual(env['shiye.origin'], origin)
            self.assertEqual(env['HTTP_AUTHORIZATION'], TOKEN)
            self.assertEqual({k for k in env if k.startswith('HTTP_')}, {'HTTP_AUTHORIZATION','HTTP_HOST'})
            self.assertNotIn('Set-Cookie', response.headers)
            self.assertIn('no-store', response.headers['Cache-Control'])

    def test_routes(self):
        for path in ('session', 'sources', 'items', 'items/'+ITEM, 'items/'+ITEM+'/images/1/0',
                     'items?source=2&filter=all&cursor=40.0.12&limit=30&q=%E6%96%87',
                     'items?filter=all&group=%E7%BB%84', 'widget/highlights?mode=picks&limit=30',
                     'widget/highlights?mode=group&group_id='+ITEM):
            with self.subTest(path=path):
                self.assertEqual(self.call(path).status_code, 200)
        self.assertEqual(self.call('items/'+ITEM+'/state','PATCH',json={'read':True}).status_code, 200)
        self.assertEqual(self.call('cache/check','POST',json={'ids':[ITEM]}).status_code, 200)

    def test_no_other_paths_or_methods(self):
        for path, method in [('/','GET'),('/admin/history','POST'),('/health','GET'),('session','DELETE'),
                             ('items','CONNECT'),
                             ('session','OPTIONS'),('items','HEAD'),('refresh','POST'),('sources','POST'),
                             ('sources/1','PATCH'),('pair','POST'),('/inbox/v1/submit','POST'),
                             ('reports/'+ITEM,'GET'),('items/'+ITEM+'/state','POST'),
                             ('items/'+ITEM+'/images/1/0?src=x','GET'),('items/','GET')]:
            with self.subTest(path=path,method=method):
                self.assertGreaterEqual(self.call(path,method).status_code, 400)
        for raw in ('/api/v1/%69tems','/api/v1//items','/admin/../api/v1/items',
                    '/api/v1/items?ignored','https://reader.example.org/api/v1/items'):
            self.assertEqual(self.call('items',env={'RAW_URI':raw}).status_code, 403)
        self.assertFalse(self.calls)

    def test_no_redirect(self):
        target = 'https://outside.example.org'
        self.client = Client(mobile_gateway.wrap(Response(target,status=307,headers={'Location':target})))
        response = self.call('items')
        self.assertEqual(response.status_code,502)
        self.assertNotIn('Location',response.headers)
        self.assertNotIn(target.encode(),response.data)

    def test_input_limits(self):
        for path in ('items?source=1&source=2', 'items?filter=bogus', 'items?source=-1',
                     'items?q=%ff', 'items?q=%00', 'items?cursor=x', 'items?q='+'a'*101,
                     'widget/highlights?mode=latest&group_id='+ITEM, 'sources?source=1'):
            self.assertGreaterEqual(self.call(path).status_code,400)
        for value in ('', 'Admin test', TOKEN+',other', 'Basic test'):
            self.assertEqual(self.call(headers={'Authorization':value}).status_code,401)
        self.assertGreaterEqual(self.call('items',data='a').status_code,400)
        self.assertEqual(self.call('cache/check','POST',data='a'*8193,
                                   content_type='application/json').status_code,413)
        self.assertGreaterEqual(self.call('cache/check','POST',data='{}',content_type='text/plain').status_code,400)
        self.assertFalse(self.calls)

    def test_rate_limit(self):
        with patch('mobile_gateway.time.monotonic', return_value=10):
            for _ in range(mobile_gateway.PER_MINUTE):
                self.assertEqual(self.call().status_code, 200)
            self.assertEqual(self.call(headers={'X-Real-IP':'192.0.2.123'}).status_code,429)
            self.assertEqual(self.call(port=8443,origin='https://lan.example.org').status_code,200)
        with patch('mobile_gateway.time.monotonic', return_value=71):
            self.assertEqual(self.call().status_code,200)
