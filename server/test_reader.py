"""仅在临时数据库上验证来源授权、同步和撤销。"""
from pathlib import Path
import json
import tempfile
import unittest
from unittest.mock import patch

import feeds
import reader_export
import reader_site
import reader_grant
import store


class Projection(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        base=Path(tmp.name)
        self.addCleanup(setattr,store,'DATA',store.DATA)
        store.DATA=base/'hub'
        store.init()
        self.db=store.DATA/'hub.sqlite'
        self.policy=base/'sources.json'
        self.grants=base/'grants'
        self.snapshots=base/'snapshots'
        self.grants.mkdir()
        self.snapshots.mkdir()
        self.artifact=self.snapshots/'reader.json'
        with store.db(True) as c:
            s=c.execute('SELECT * FROM sources WHERE id=2').fetchone()
            self.allow={'2':s['url']}
            xml=b'<rss><channel><item><guid>1</guid><title>one</title><description>demo</description></item></channel></rss>'
            store.ingest(c,s,feeds.parse(xml,s['url']))
        self.policy.write_text(json.dumps(self.allow))
        self.client=reader_site.application(self.grants,'localhost',snapshots=self.snapshots).test_client()
        self.key=reader_grant.update(self.grants,'demo',5)

    def publish(self):
        return reader_export.refresh(self.db,self.policy,self.snapshots,ttl=30)

    def read(self,path='/api/v1/items',**args):
        return self.client.get(path,headers={'Authorization':'Bearer '+self.key},**args)

    def test_suspend_and_change(self):
        self.assertEqual(self.publish(),1)
        first=self.read().json
        self.assertTrue(0<first['ttl']<=30)
        path='/api/v1/items/'+first['items'][0]['id']
        self.assertEqual(self.read(path).json['body'],'demo')
        with store.db(True) as c:
            c.execute('UPDATE sources SET enabled=0 WHERE id=2')
        self.assertEqual(self.publish(),0)
        self.assertEqual(self.read().json['items'],[])
        self.assertEqual(self.read(path).status_code,404)
        with store.db(True) as c:
            c.execute("UPDATE sources SET enabled=1,url='https://example.org/changed' WHERE id=2")
        with self.assertRaises(ValueError):
            self.publish()
        self.assertEqual(self.read().status_code,503)

    def test_fail_closed_and_recover(self):
        for raw in ['{}','{','{"2":"x","2":"y"}','{"1":"local:feedbridge"}']:
            self.policy.write_text(json.dumps(self.allow))
            self.publish()
            self.policy.write_text(raw)
            with self.assertRaises(ValueError):
                self.publish()
            self.assertFalse(self.artifact.exists())
            self.assertEqual(self.read().status_code,503)
        self.policy.write_text(json.dumps(self.allow))
        self.publish()
        with patch('reader_export.os.replace',side_effect=OSError):
            with self.assertRaises(OSError):
                self.publish()
        self.assertFalse(self.artifact.exists())
        self.assertEqual(self.publish(),1)
        self.policy.unlink()
        with self.assertRaises(FileNotFoundError):
            self.publish()
        self.assertEqual(self.read().status_code,503)

    def test_expiry_peer_and_revocation(self):
        self.publish()
        self.assertEqual(self.read(environ_base={'REMOTE_ADDR':'10.0.0.5'}).status_code,403)
        self.assertEqual(self.read('/api/v1/items?include=all').status_code,403)
        self.assertEqual(self.read('/api/v1/sources').status_code,404)
        with patch('reader_site.time.time',return_value=self.read().json['expires']):
            self.assertEqual(self.read().status_code,503)
        reader_grant.update(self.grants,'demo',0)
        self.assertEqual(self.read().status_code,401)
        self.assertFalse((self.snapshots/'access.json').exists())
        self.assertFalse((self.grants/'reader.json').exists())

