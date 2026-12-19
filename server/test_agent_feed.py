"""虚构报告生成 RSS，再交给拾页自己的读取器验收。"""
from copy import deepcopy
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree as ET

import agent_feed
import feeds
import inbox_protocol as wire


SITE = 'https://example.org/updates/'


def sample():
    return dict(version=1, agent_id='fixture-agent', task_id='fixture-job',
                title='内部报表', batch_id='fixture-batch', published_at='2020-01-01T00:00:00Z',
                markdown='内部备注', items=[dict(id='internal-1', revision=1, title='甲 & 乙',
                    summary='摘要', body='原样保留 <img src="injected.jpg"> & 中文',
                    url=SITE+'1', tags=['内部标签'], metrics={'内部指标':2})])


def export(*reports):
    return agent_feed.render(reports, '示例频道', SITE)


class AgentFeed(unittest.TestCase):
    def test_roundtrip(self):
        data = sample()
        raw = export(data)
        rss = ET.fromstring(raw)
        self.assertEqual((rss.tag, rss.get('version')), ('rss','2.0'))
        self.assertEqual(rss.findtext('channel/title'), '示例频道')
        self.assertEqual(rss.findtext('channel/link'), SITE)
        self.assertTrue(rss.findtext('channel/description'))
        self.assertEqual(rss.find('channel/item/guid').get('isPermaLink'), 'false')
        for private in ('fixture-agent','fixture-job','fixture-batch','internal-1','内部'):
            self.assertNotIn(private, raw.decode('utf8'))
        item, = feeds.parse(raw, SITE)
        self.assertEqual(item['title'], '甲 & 乙')
        self.assertEqual(item['url'], SITE+'1')
        self.assertEqual(item['published'], 1577836800)
        self.assertEqual(item['body'], '摘要\n'+data['items'][0]['body'])
        self.assertFalse(item['image'])
        self.assertFalse(item['layout'])

    def test_reimport_and_clock_rollback(self):
        import test_hub
        import store
        test_hub.Contract.setUp(self)
        old=sample()
        current=deepcopy(old)
        current.update(batch_id='b2',published_at='2019-12-31T00:00:00Z')
        current['items'][0].update(revision=2,body='更新')
        with self.assertRaises(ValueError):
            export(current,old)
        current['published_at']='2020-01-02T00:00:00Z'
        test_hub.Contract.ingest(self,export(old))
        with store.db(True) as db:
            key=db.execute('SELECT id FROM items').fetchone()[0]
            db.execute('INSERT INTO state(id,read,starred) VALUES(?,1,1)',(key,))
        for _ in range(2):
            test_hub.Contract.ingest(self,export(current,old))
        with store.db() as db:
            row,=db.execute('SELECT id,body,revision,read,starred FROM items JOIN state USING(id)')
            self.assertEqual(tuple(row),(key,'摘要\n更新',2,1,1))

    def test_stable_identity_and_revision(self):
        old = sample()
        latest = deepcopy(old)
        latest.update(batch_id='next', published_at='2020-01-02T00:00:00Z')
        latest['items'][0].update(revision=2, title='新标题', body='更新', url=SITE+'2')
        latest['items'].append(dict(id='second', title='新标题', body='另一篇', revision=1))
        original, = feeds.parse(export(old), SITE)
        raw = export(old, latest, latest)
        self.assertEqual(raw, export(latest, old))
        rows = feeds.parse(raw, SITE)
        self.assertEqual(len(rows), 2)
        keyed = {row['native_id']:row for row in rows}
        self.assertEqual(len(keyed), 2)
        self.assertEqual(keyed[original['native_id']]['body'], '摘要\n更新')
        other, = feeds.parse(export(dict(old, agent_id='other')), SITE)
        self.assertNotEqual(other['native_id'], original['native_id'])

    def test_reject_conflicts_invalid_or_oversized(self):
        old = sample()
        newer = deepcopy(old)
        newer['items'][0]['revision'] = 2
        conflict = deepcopy(old)
        conflict.update(batch_id='other')
        conflict['items'][0]['body'] = '同修订内容不一致'
        for reports in [(),(old,dict(old,task_id='other')),(old,dict(old,agent_id='other')),
                        (old,newer),(old,conflict),(dict(old,items=[]),),(dict(old,version=2),)]:
            with self.subTest(count=len(reports)), self.assertRaises(ValueError):
                export(*reports)
        for link in ('http://example.org/', 'https://user@example.org/', 'javascript:bad'):
            with self.assertRaises(ValueError):
                agent_feed.render([old], '示例', link)
        with patch.object(agent_feed, 'MAX_BYTES', 200), self.assertRaises(ValueError):
            export(old)

    def test_cli_creates_only_new_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            report = base/'report.json'
            report.write_bytes(wire.encode(sample()))
            output = base/'rss.xml'
            def run(dest):
                return subprocess.run([sys.executable,'-B',agent_feed.__file__,'--title','示例频道',
                    '--link',SITE,'--output',str(dest),str(report)], cwd=tmp, capture_output=True)
            self.assertEqual(run(output).returncode, 0)
            self.assertEqual(output.read_bytes(), export(sample()))
            self.assertNotEqual(run(output).returncode, 0)
            self.assertNotEqual(run(report).returncode, 0)
            self.assertEqual(report.read_bytes(), wire.encode(sample()))
            report.write_bytes(b'{bad-report')
            rejected = run(base/'rejected.xml')
            self.assertNotEqual(rejected.returncode,0)
            self.assertNotIn(b'bad-report', rejected.stderr)
            self.assertFalse((base/'rejected.xml').exists())
