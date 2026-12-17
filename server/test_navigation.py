"""仅使用测试客户端与虚构网络，不访问真实局域网。"""
import unittest
from unittest.mock import patch

import lan_guide as guide
import test_hub


class Navigation(unittest.TestCase):
    def setUp(self):
        self.settings = dict(GUIDE_LAN='1', GUIDE_HOST='10.47.0.20',
                             GUIDE_NETWORK='10.47.0.0/24', GUIDE_PORT='21545',
                             HUB_PORT='21443', RADIO_PORT='21080', BRIDGE_PORT='21481')

    def test_loopback_does_not_inherit_lan(self):
        env = {**self.settings, 'GUIDE_LAN':'0'}
        network, host, links = guide.settings(env)
        self.assertEqual(str(network), '127.0.0.1/32')
        self.assertEqual(host, '127.0.0.1:21545')
        self.assertEqual(links['/reader/'][1], 'https://127.0.0.1:21443/')

    def test_lan_is_explicit(self):
        for key in ['GUIDE_HOST', 'GUIDE_NETWORK']:
            incomplete=self.settings.copy()
            del incomplete[key]
            with self.assertRaises(KeyError):
                guide.settings(incomplete)
        for change in [
            dict(GUIDE_LAN='yes'), dict(GUIDE_NETWORK='0.0.0.0/0'),
            dict(GUIDE_HOST='10.47.1.5'), dict(GUIDE_HOST='10.47.0.255'),
            dict(GUIDE_HOST='10.47.0.20@other.invalid'), dict(GUIDE_HOST='example.org'),
            dict(GUIDE_NETWORK='8.8.8.0/24', GUIDE_HOST='8.8.8.8'),
            dict(GUIDE_PORT='0'), dict(HUB_PORT='65536'), dict(BRIDGE_PORT='1/path'),
            dict(RADIO_PORT='21443'), dict(GUIDE_PORT='21545 '),
        ]:
            with self.subTest(change=change), self.assertRaises(ValueError):
                guide.settings({**self.settings, **change})

    def test_fixed_https_and_request_boundaries(self):
        network,host,links=guide.settings(self.settings)
        with patch.multiple(guide, NETWORK=network, HOST=host, LINKS=links):
            client=guide.app.test_client()
            def get(path, peer='10.47.0.12', authority=host, **kw):
                return client.get(path,base_url='http://'+authority,
                                  environ_base={'REMOTE_ADDR':peer},**kw)
            self.assertEqual(get('/').status_code,200)
            for path,port in [('/reader/',21443),('/radio/',21080),('/bridge/',21481)]:
                r=get(path)
                self.assertEqual(r.status_code,302)
                self.assertEqual(r.location, f'https://10.47.0.20:{port}/')
                self.assertEqual(r.headers['Cache-Control'],'no-store')
            for kwargs in [dict(peer='10.47.1.12'),dict(authority='else.invalid'),
                           dict(headers={'X-Forwarded-Host':'else.invalid'}),
                           dict(headers={'Authorization':'fixture'})]:
                self.assertEqual(get('/reader/',**kwargs).status_code,403)
            self.assertEqual(get('/reader/?next=https://else.invalid').status_code,403)

    def test_hub_policy(self):
        hub=test_hub.hub
        for cidr in ('0.0.0.0/0','10.0.0.0/7','10.0.0.1/24','8.8.8.8/32','::/0'):
            with self.assertRaises(ValueError):
                hub.allowed_network(cidr)
        network=hub.allowed_network('10.47.0.0/24')
        with patch.object(hub,'lan',network), patch.dict(hub.os.environ,HUB_SCHEDULE='1'):
            client=hub.app.test_client()
            def get(peer,headers=None):
                return client.get('/api/v1/session',headers=headers or {},
                                  environ_base={'REMOTE_ADDR':peer})
            self.assertEqual(get('10.47.0.18').status_code,401)
            self.assertEqual(get('10.47.1.18').status_code,403)
            self.assertEqual(get('10.47.0.18',{'Forwarded':'for=127.0.0.1'}).status_code,403)
