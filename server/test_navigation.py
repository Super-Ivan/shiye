"""仅使用测试客户端与虚构网络，不访问真实局域网。"""
import unittest
from unittest.mock import patch

import test_hub


class HubNetwork(unittest.TestCase):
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
