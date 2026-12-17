"""只解析合成配置。无需 Docker 引擎、网络连接或真实 TLS 目录。"""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


def config(envfile, compose='compose.yaml'):
    env = {k:v for k,v in os.environ.items()
           if not k.startswith(('GUIDE_', 'HUB_', 'COMPOSE_', 'RADIO_', 'BRIDGE_', 'HERMES_', 'MODE', 'INBOX_'))}
    output = subprocess.check_output(
        ['docker','compose','--env-file',str(envfile),'-f',compose,'config','--format','json'],
        cwd=ROOT,env=env)
    return json.loads(output)['services']


class Compose(unittest.TestCase):
    def test_defaults(self):
        services = config(ROOT / '.env.example')
        self.assertEqual(set(services),{'hub','routes'})
        self.assertEqual(services['hub']['ports'][0]['host_ip'],'127.0.0.1')
        self.assertEqual(services['hub']['environment']['HUB_NETWORK'],'127.0.0.1/32')
        self.assertNotIn('ports',services['routes'])

    def test_hermes_isolation(self):
        path='server/hermes.compose.yaml'
        safe=config(ROOT/'server/hermes.env.example',path)
        self.assertEqual(safe['edge']['ports'][0]['host_ip'],'127.0.0.1')
        with tempfile.TemporaryDirectory() as td:
            f=Path(td)/'hermes.local.env'
            f.write_text('HERMES_BIND=10.47.0.20\nHERMES_NETWORK=10.47.0.0/24\nHERMES_PORT=27546\n',encoding='ascii')
            configured=config(f,path)
        writer,edge=configured['writer'],configured['edge']
        self.assertEqual(writer['network_mode'],'none')
        self.assertNotIn('ports',writer)
        self.assertEqual(writer['environment']['INBOX_STORAGE'],'fixture')
        self.assertEqual(edge['ports'][0]['host_ip'],edge['environment']['HERMES_BIND'])
        self.assertEqual(str(edge['ports'][0]['published']),edge['environment']['HERMES_PORT'])
        self.assertEqual(edge['ports'][0]['target'],19546)
        self.assertEqual({v['target'] for v in edge['volumes']},{'/handoff','/tls'})
        self.assertTrue(all(v['read_only'] for v in edge['volumes']))

    def test_private_profile(self):
        with tempfile.TemporaryDirectory() as td:
            f = Path(td)/'settings'
            f.write_text('COMPOSE_PROFILES=guide\nHUB_BIND=10.47.0.20\nHUB_NETWORK=10.47.0.0/24\n'
                         'HUB_TLS_DIR=./fixture-tls\nHUB_PORT=27443\nGUIDE_PORT=27545\n'
                         'RADIO_PORT=27080\nBRIDGE_PORT=27481\n',encoding='ascii')
            services = config(f)
            solo = config(f,'server/guide.compose.yaml')['web']
        hub,guide=services['hub'],services['guide']
        self.assertEqual(guide['environment'],solo['environment'])
        self.assertEqual(guide['ports'],solo['ports'])
        for s,key in [(hub,'HUB_PORT'),(guide,'GUIDE_PORT')]:
            self.assertEqual(s['ports'][0]['host_ip'],guide['environment']['GUIDE_HOST'])
            self.assertEqual(str(s['ports'][0]['published']),guide['environment'][key])
        self.assertEqual(hub['environment']['HUB_NETWORK'],guide['environment']['GUIDE_NETWORK'])
        self.assertEqual(guide['environment']['RADIO_PORT'],'27080')
        self.assertEqual(guide['environment']['BRIDGE_PORT'],'27481')
        tls=next(v for v in hub['volumes'] if v['target']=='/tls')
        self.assertTrue(tls['read_only'])
        self.assertEqual(Path(tls['source']).name,'fixture-tls')
        self.assertEqual([v['target'] for v in guide['volumes']],['/app/lan_guide.py'])
        self.assertTrue(guide['volumes'][0]['read_only'])


if __name__=='__main__':
    unittest.main()
