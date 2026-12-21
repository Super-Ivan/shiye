"""只解析合成配置。无需 Docker 引擎、网络连接或真实 TLS 目录。"""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


def config(envfile, compose='compose.yaml', *overlays):
    env = {k:v for k,v in os.environ.items()
           if not k.startswith(('GUIDE_', 'HUB_', 'COMPOSE_', 'RADIO_', 'BRIDGE_', 'HERMES_', 'LAN_AGENT_', 'MODE', 'INBOX_'))}
    output = subprocess.check_output(
        ['docker','compose','--env-file',str(envfile),'-f',compose,
         *(arg for file in overlays for arg in ('-f',file)), 'config','--format','json'],
        cwd=ROOT,env=env)
    return json.loads(output)['services']


class Compose(unittest.TestCase):
    def test_mobile_opt_in(self):
        with tempfile.TemporaryDirectory() as tmp:
            env = Path(tmp) / 'fixture.env'
            env.write_text('HUB_BIND=10.47.0.9\nHUB_MOBILE_DIRECT=https://read.example.org:19093\n'
                           'HUB_MOBILE_DIRECT_PEER=10.47.0.1\n', encoding='utf-8')
            base = config(env)['hub']
            self.assertEqual([p['target'] for p in base['ports']], [8443])
            self.assertNotIn('HUB_MOBILE_DIRECT', base['environment'])
            hub = config(env,'compose.yaml','compose.mobile.yaml')['hub']
            self.assertEqual({(p['host_ip'],str(p['published']),p['target']) for p in hub['ports']},
                             {('10.47.0.9','18443',8443),('10.47.0.9','18444',8444)})
            self.assertEqual(hub['environment']['HUB_MOBILE_DIRECT_PEER'],'10.47.0.1')
            self.assertEqual(hub['environment']['HUB_MOBILE_BACKUP'],'')
            self.assertEqual(hub['environment']['HUB_MOBILE_HTTP'],'0')
            self.assertEqual(hub['environment']['HUB_PUBLIC_LOGIN'],'0')
            self.assertEqual(hub['environment']['HUB_MOBILE_SELF'],'off')
            for capability in ('HUB_PUBLIC_DELIVERY','HUB_PUBLIC_CONSOLE','HUB_PUBLIC_ONLY'):
                self.assertEqual(hub['environment'][capability],'0')
            self.assertEqual(hub['environment']['HUB_LOGIN_LAN'],'')
            self.assertIn('mobile_worker.MobileWorker',hub['command'])
            with env.open('a') as f:
                f.write('HUB_MOBILE_HTTP=1\n')
            plain=config(env,'compose.yaml','compose.mobile.yaml')['hub']
            self.assertEqual(plain['environment']['HUB_MOBILE_HTTP'],'1')
            self.assertEqual(plain['ports'],hub['ports'])
            self.assertIn('--certfile',plain['command'])
            self.assertEqual(hub['command'].count('--bind'),2)
            self.assertEqual(hub['command'][hub['command'].index('--workers')+1],'1')
            self.assertEqual(hub['volumes'],base['volumes'])
            web=config(env,'compose.yaml','compose.mobile.yaml','compose.web.yaml')['hub']
            self.assertEqual(web['environment']['HUB_WEB_HOST'],'10.47.0.9:18445')
            self.assertEqual(web['environment']['HUB_MOBILE_HTTP'],'1')
            self.assertEqual({p['target'] for p in web['ports']},{8443,8444,8445})
            self.assertNotIn('HUB_WEB_HOST',base['environment'])
            local=config(env,'compose.yaml','compose.web.yaml')['hub']
            self.assertEqual({p['target'] for p in local['ports']},{8443,8445})

    def test_defaults(self):
        services = config(ROOT / '.env.example')
        self.assertEqual(set(services),{'hub','routes'})
        self.assertEqual(services['hub']['ports'][0]['host_ip'],'127.0.0.1')
        self.assertEqual(services['hub']['environment']['HUB_NETWORK'],'127.0.0.1/32')
        self.assertNotIn('ports',services['routes'])
        self.assertEqual(services['hub']['environment']['HUB_ACCOUNTS_DIR'],'/accounts')
        self.assertEqual(services['hub']['environment']['HUB_REGISTRATION'],'closed')
        self.assertEqual(services['hub']['environment']['HUB_PRIMARY_USER'],'reader')
        account,=[v for v in services['hub']['volumes'] if v['target']=='/accounts']
        self.assertEqual(Path(account['source']).name,'accounts')
        self.assertFalse(any(v['target']=='/accounts' for v in services['routes'].get('volumes',[])))

    def test_hermes_isolation(self):
        path='server/hermes.compose.yaml'
        safe=config(ROOT/'server/hermes.env.example',path)
        self.assertEqual(safe['edge']['ports'][0]['host_ip'],'127.0.0.1')
        for service in ('edge','writer'):
            self.assertEqual(safe[service]['environment']['LAN_AGENT_MODE'],'hermes')
        with tempfile.TemporaryDirectory() as td:
            f=Path(td)/'hermes.local.env'
            f.write_text('HERMES_BIND=10.47.0.20\nHERMES_NETWORK=10.47.0.0/24\nHERMES_PORT=27546\nLAN_AGENT_MODE=policy\n',encoding='ascii')
            configured=config(f,path)
        writer,edge=configured['writer'],configured['edge']
        for service in (writer,edge):
            self.assertNotIn('HUB_ACCOUNTS_DIR',service['environment'])
            self.assertFalse(any(v['target']=='/accounts' for v in service['volumes']))
        self.assertEqual(writer['environment']['HERMES_ONLY'],'1')
        for service in (edge,writer):
            self.assertEqual(service['environment']['LAN_AGENT_MODE'],'policy')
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
        self.assertEqual(set(services),{'hub','routes'})
        hub=services['hub']
        routes=services['routes']
        self.assertEqual(routes['command'],['node','dist/index.mjs'])
        self.assertEqual(int(routes['mem_limit']),768*1024**2)
        self.assertIn('--max-old-space-size=448',routes['environment']['NODE_OPTIONS'])
        self.assertIn('--max-http-header-size=32768',routes['environment']['NODE_OPTIONS'])
        self.assertEqual(routes['environment']['MEMORY_MAX'],'128')
        self.assertFalse(routes.get('ports'))
        self.assertTrue(next(v for v in hub['volumes'] if v['target']=='/run/routes-status')['read_only'])
        self.assertEqual(hub['ports'][0]['host_ip'],'10.47.0.20')
        self.assertEqual(str(hub['ports'][0]['published']),'27443')
        self.assertEqual(hub['environment']['HUB_NETWORK'],'10.47.0.0/24')
        self.assertEqual(hub['image'],'shiye/reader-hub:live-0.33.0')
        tls=next(v for v in hub['volumes'] if v['target']=='/tls')
        self.assertTrue(tls['read_only'])
        self.assertEqual(Path(tls['source']).name,'fixture-tls')


if __name__=='__main__':
    unittest.main()
