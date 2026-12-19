import os, secrets, tempfile, unittest
from pathlib import Path
import inbox_protocol as wire


@unittest.skipUnless(os.name=='posix','NAS 管理工具使用 POSIX 文件锁，在 Linux 容器验证')
class Provision(unittest.TestCase):
    def test_preserve_all_entries(self):
        import hermes_admin as admin
        with tempfile.TemporaryDirectory() as td:
            base=Path(td)
            for p in ('policy','private'):
                (base/p).mkdir(mode=0o700)
            admin.manage(base,'init')
            path=base/'policy/agents.json'
            get=lambda: wire.loads(path.read_bytes())
            records=get()
            records['bookbot']=dict(key=secrets.token_hex(32),enabled=False,lan=True,tasks={})
            admin.save(path,records)
            admin.manage(base,'rotate')
            self.assertEqual(get()['bookbot'],records['bookbot'])
            self.assertFalse(get()['hermes']['enabled'])
            self.assertNotEqual(get()['hermes']['key'],records['hermes']['key'])

    def test_lifecycle_and_denied_names(self):
        import hermes_admin as admin
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as td:
            base=Path(td)
            for p in ('policy','private','tls'):
                (base/p).mkdir(mode=0o700)
            (base/'tls/lan.crt').write_text('-----BEGIN CERTIFICATE-----\nZmFrZQ==\n-----END CERTIFICATE-----\n')
            def manage(action,**opts):
                admin.manage(base,action,agent='bookbot',**opts)
            def read():
                return wire.loads((base/'policy/agents.json').read_bytes())
            admin.manage(base,'init')
            original=read()['hermes']
            manage('init')
            self.assertFalse(read()['bookbot']['enabled'])
            with self.assertRaises(ValueError):
                manage('enable')
            for agent in ['../bad','a:b','BookBot','bad/name']:
                with self.assertRaises(ValueError):
                    admin.manage(base,'init',agent=agent)
            with self.assertRaises(RuntimeError):
                manage('init')
            manage('allow',task='daily',name='书讯')
            records=read()
            records['bookbot']['tasks']['daily']['max_items']=20
            admin.save(base/'policy/agents.json',records)
            manage('allow',task='daily',name='书讯')
            self.assertEqual(read()['bookbot']['tasks']['daily']['max_items'],20)
            manage('profile',task='daily')
            profile=wire.loads((base/'private/profile-bookbot.daily.json').read_bytes())
            self.assertNotIn('key',profile)
            self.assertEqual(profile['tasks'],['daily'])
            manage('enable')
            self.assertTrue(read()['bookbot']['enabled'])
            before=read()['bookbot']['key']
            manage('rotate')
            self.assertNotEqual(read()['bookbot']['key'],before)
            self.assertFalse(read()['bookbot']['enabled'])
            manage('enable')
            manage('remove',task='daily')
            self.assertEqual(read()['bookbot']['tasks'],{})
            manage('disable')
            with patch.object(admin.secrets,'token_hex',return_value=original['key']):
                with self.assertRaises(ValueError):
                    admin.manage(base,'init',agent='another')
            self.assertEqual(read()['hermes'],original)
            self.assertEqual(set(read()),{'hermes','bookbot'})
            self.assertTrue(all(f.stat().st_mode&0o077==0 for f in (base/'private').iterdir()))
