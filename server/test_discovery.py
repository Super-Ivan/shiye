"""发现目录与预览，仅使用虚构目录、临时配置和内存库。"""
from collections import deque
from pathlib import Path
import sqlite3
import tempfile
from threading import Event
import unittest
from unittest.mock import patch

import discovery


XML = b'<rss><channel><item><title>Public</title><description>Body</description></item></channel></rss>'


class DiscoveryTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / 'discovery.json'
        self.items = [dict(id=str(i), kind='rss', value=f'https://example.org/rss/{i}', name='Public',
                           category='News', platform='RSS', description='', tags=[], site='https://example.org/')
                      for i in range(12)]
        self.items[1].update(kind='telegram', value='@Sample')
        self.enterContext(patch.object(discovery.store, 'DATA', self.path.parent))
        self.enterContext(patch.object(discovery.discovery_catalog, 'ENTRIES', self.items))
        self.enterContext(patch.multiple(discovery, _cache={}, _running={}, _starts=deque()))
        self.clock = self.enterContext(patch.object(discovery, 'monotonic', return_value=0))
        self.download = self.enterContext(patch.object(discovery.feeds, 'download', return_value=XML))

    def account(self):
        c = sqlite3.connect(':memory:')
        self.addCleanup(c.close)
        c.executescript("""
            CREATE TABLE sources(id INTEGER PRIMARY KEY,url TEXT,name TEXT);
            CREATE TABLE source_options(id INTEGER PRIMARY KEY,archived INTEGER,label TEXT);
        """)
        return c

    def test_subscription_identity_and_isolation(self):
        a, b = self.account(), self.account()
        a.executemany("INSERT INTO sources VALUES(?,?,'private')", [
            (1, self.items[0]['value']), (2, 'route:telegram/channel/SAMPLE'),
            (3, self.items[2]['value']), (4, 'https://example.org/private')])
        a.executemany("INSERT INTO source_options VALUES(?,?,'private')", [(2, 1), (3, 2)])
        self.items.extend([dict(self.items[1], id='repeat', value='sample'),
                           dict(self.items[0], id='excluded', kind='x', value='sample')])
        rows = discovery.listing(a)['entries']
        self.assertEqual(len(rows), 12)
        self.assertEqual(rows[:3], [dict(item, subscribed=i < 2, archived=i == 1,
                                        **({'source_id': i+1} if i<2 else {}))
                                    for i, item in enumerate(self.items[:3])])
        self.assertNotIn('private', str(rows))
        self.assertFalse(any(item['subscribed'] for item in discovery.listing(b)['entries']))
        self.download.assert_not_called()

    def test_allowlist_applies_to_cached_results_and_lookup(self):
        self.assertEqual(discovery.preview('0')['status'], 'ok')
        self.path.write_text('{"ids":["2","1","2","removed"]}', encoding='utf-8-sig')
        self.assertEqual([i['id'] for i in discovery.listing(self.account())['entries']], ['2', '1'])
        for key in ('0', 'removed', 'https://example.org/foo', 'http://127.0.0.1/'):
            self.assertRaises(KeyError, discovery.preview, key)
            self.assertRaises(KeyError, discovery.entry, key)
        self.assertEqual(self.download.call_count, 1)

    def test_invalid_config_fails_closed(self):
        c = self.account()
        for value in ('{', '[]', '{}', '{"ids":"0"}', '{"ids":[1]}', '{"ids":[]}',
                      '{"ids":["0"],"url":"https://example.org/"}', '{"ids":[' + '"0",' * 50 + '"0"]}'):
            self.path.write_text(value, encoding='utf-8')
            self.assertEqual(discovery.listing(c), {'entries': []})

    def test_titles_only_recent_unique_and_bounded(self):
        rows = [dict(title=t, published=i, body='secret') for i, t in enumerate(
            ['old', 'A' * 200, 'Two', 'Two', 'New\nTitle'])]
        with patch.object(discovery.feeds, 'parse', return_value=rows):
            response = discovery.preview('0')
        self.assertEqual(response['samples'], ['New Title', 'Two', 'A' * 160])
        self.assertEqual(set(response), {'id', 'status', 'checked_at', 'samples'})
        self.download.assert_called_once_with(self.items[0]['value'], redirects=0, timeout=6)
        response['samples'].clear()
        self.assertEqual(len(discovery.preview('0')['samples']), 3)
        self.assertEqual(self.download.call_count, 1)

    def test_stale_preview_uses_last_successful_time(self):
        with patch.object(discovery, 'time', return_value=10000):
            self.assertEqual(discovery.preview('0')['checked_at'],10000)
        self.clock.return_value=1801
        self.download.side_effect=TimeoutError()
        with patch.object(discovery, 'time', return_value=11801):
            stale=discovery.preview('0')
            self.assertEqual((stale['checked_at'],stale['status']),(10000,'stale'))

    def test_failure_cooldown_and_stale_expiry(self):
        self.assertEqual(discovery.preview('0')['samples'], ['Public'])
        self.download.side_effect = TimeoutError('private')
        for moment, status, calls in [(1799, 'ok', 1), (1800, 'stale', 2), (2099, 'stale', 2),
                                      (2100, 'stale', 3), (86399, 'stale', 4), (86400, 'unavailable', 4)]:
            self.clock.return_value = moment
            result = discovery.preview('0')
            self.assertEqual(result['status'], status)
            self.assertEqual(result['samples'], [] if moment == 86400 else ['Public'])
            self.assertEqual(self.download.call_count, calls)
            self.assertNotIn('private', str(result))

    def test_rolling_limit_includes_failures(self):
        self.download.return_value = b'invalid'
        for i in range(10):
            self.assertEqual(discovery.preview(str(i))['status'], 'unavailable')
        self.assertEqual(discovery.preview('10')['status'], 'busy')
        self.assertEqual(self.download.call_count, 10)
        self.clock.return_value = 60
        self.assertEqual(discovery.preview('10')['status'], 'unavailable')

    def test_timeout_keeps_one_fetch_per_source_and_two_total(self):
        release = Event()
        self.download.side_effect = lambda *a, **kw: release.wait(5) and XML
        with patch.object(discovery, '_WAIT', 0):
            try:
                for key in ('0', '0', '1', '2'):
                    self.assertEqual(discovery.preview(key)['status'], 'busy')
                self.assertEqual(len(discovery._running), 2)
            finally:
                events = list(discovery._running.values())
                release.set()
                for event in events:
                    self.assertTrue(event.wait(3))
        self.assertEqual(discovery.preview('0')['status'], 'ok')
        self.assertEqual(self.download.call_count, 2)
