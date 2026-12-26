"""用固定响应验证公开视频兜底、账号授权与内存快照。"""
import json
import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch

import test_governance
import test_hub
import source_health
from test_hub import feeds,store
import youtube_preview

CHANNEL = 'UC'+'z'*22
VIDEO = 'abc12345678'
URL = feeds.subscription('youtube',CHANNEL)


def page(channel=CHANNEL, selected=True, key=VIDEO):
    endpoint = dict(watchEndpoint=dict(videoId=key))
    card = dict(contentId=VIDEO,contentType='LOCKUP_CONTENT_TYPE_VIDEO',
                metadata=dict(lockupMetadataViewModel=dict(title=dict(content='Sample & Co'))),
                rendererContext=dict(commandContext=dict(onTap=dict(innertubeCommand=endpoint))))
    row = dict(richItemRenderer=dict(content=dict(lockupViewModel=card)))
    tab = dict(selected=selected,content=dict(richGridRenderer=dict(contents=[row,row])),
               endpoint=dict(commandMetadata=dict(webCommandMetadata=dict(url='/@sample/videos'))))
    data = dict(metadata=dict(channelMetadataRenderer=dict(externalId=channel,title='Sample')),
                contents=dict(twoColumnBrowseResultsRenderer=dict(tabs=[dict(tabRenderer=tab)])))
    return ('var ytInitialData = '+json.dumps(data)+'; ignored').encode()


class Fallback(unittest.TestCase):
    def test_same_identity_and_no_downgrade(self):
        self.enterContext(patch.object(store,'DATA',store.DATA))
        test_hub.Contract.setUp(self)
        with patch.object(feeds,'_download',side_effect=[ValueError('http_503'),page()]) as get:
            short=feeds.parse(feeds.download(URL),URL)
            self.assertEqual(get.call_args.args,('https://www.youtube.com/channel/'+CHANNEL+'/videos',0,5))
        self.assertEqual(len(short),1)
        self.assertEqual(short[0]['title'],'Sample & Co')
        self.assertTrue(short[0]['provisional'])
        xml=('<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>yt:video:'+VIDEO+'</id>'
             '<title>Complete</title><published>2025-01-01T00:00:00Z</published>'
             '<summary>Full body</summary></entry></feed>').encode()
        full=feeds.parse(xml,URL)
        with store.db(True) as c:
            sid=c.execute("INSERT INTO sources(name,url,category) VALUES(?,?,'subscription')",
                          ('Sample',URL)).lastrowid
            source=dict(id=sid,url=URL,category='subscription')
            store.ingest(c,source,short)
            c.execute('INSERT INTO state(id,starred,read) SELECT id,1,1 FROM items WHERE source=?',(sid,))
            store.ingest(c,source,full)
            store.ingest(c,source,short)
            row,=c.execute('SELECT title,body,starred,read,published FROM items LEFT JOIN state USING(id) WHERE source=?',(sid,))
            self.assertEqual(tuple(row),('Complete','Full body',1,1,1735689600))

    def test_reject_mismatch_and_restrictions(self):
        for body in (page(channel='UC'+'y'*22),page(selected=False),page(key='different'),b'{}'):
            with self.assertRaises(ValueError):
                youtube_preview.public_videos(body,CHANNEL)
        for status in ('http_401','http_403','http_429','not_public'):
            with patch.object(feeds,'_download',side_effect=ValueError(status)) as get:
                with self.assertRaises(ValueError):
                    feeds.download(URL)
                self.assertEqual(get.call_count,1)

    def test_guest_and_empty(self):
        with patch.object(feeds.http.client,'HTTPConnection') as conn:
            response=conn.return_value.getresponse.return_value
            response.status=503
            for kind,value,body,code in [('x','example',b'logged-out visitors','guest_unavailable'),
                                          ('bili_dynamic','42',b'route is empty','empty_feed')]:
                response.read.return_value=body
                with self.assertRaisesRegex(ValueError,code):
                    feeds.download(feeds.subscription(kind,value))
                response.read.assert_called_with(131072)


class Health(unittest.TestCase):
    setUp=test_governance.Governance.setUp
    request=test_governance.Governance.request
    device=test_governance.Governance.device
    web=test_governance.Governance.web

    def test_summary(self):
        with tempfile.TemporaryDirectory() as folder:
            f=Path(folder)/'memory.json'
            self.enterContext(patch.object(source_health,'SAMPLE',str(f)))
            self.enterContext(patch.object(source_health,'_healthy',return_value=True))
            with patch.object(source_health.time,'time',return_value=12345):
                f.write_text(json.dumps(dict(at=12344,used=128*1048576,limit=768*1048576)))
                result=self.request('/admin/source-health',self.owner)
                self.assertEqual(result['rsshub'],dict(healthy=True,memory_mb=128,limit_mb=768))
                self.assertEqual(len(result['platforms']),10)
                service=result['service']
                self.assertGreater(service['samples'],0)
                self.assertIn('failed_accounts',service['index'])
                self.assertTrue(all(type(v)==int for v in service['index'].values()))
                self.assertNotIn('alice',repr(service))
                self.assertNotIn('Bearer',repr(service))
                self.assertLessEqual(service['samples'],512)
                self.assertGreaterEqual(service['uptime_seconds'],0)
                self.assertGreaterEqual(service['threads'],1)
                self.assertEqual(service['queue']['limit'],3)
                self.assertIn('cycles',service['maintenance'])
                self.assertTrue(all(type(v)==int for v in service['queue'].values()))
                for row in result['platforms']:
                    self.assertNotIn('url',row)
                    self.assertNotIn('account',row)
                self.assertEqual(source_health._memory(13000),(None,None))
                f.write_text('not-json')
                self.assertEqual(source_health._memory(12345),(None,None))
