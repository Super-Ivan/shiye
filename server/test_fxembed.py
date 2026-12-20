"""匿名公开时间线的模拟合同，所有 HTTP 连接均被替代。"""
import json
import unittest
from unittest.mock import Mock, patch
from email.utils import formatdate
from urllib.parse import parse_qs, urlsplit

import fxembed
import feeds


def status(sid, handle='Author', **changes):
    return dict(dict(type='status', id=str(sid), text='正文', created_timestamp=1700000000,
                     author=dict(screen_name=handle, name='昵称'), replying_to=None,
                     reposted_by=None, reposts=5, replies=4), **changes)


def page(*entries, cursor=None):
    return json.dumps(dict(code=200, results=list(entries), cursor={'bottom':cursor})).encode()


class PublicTimeline(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.object(fxembed, '_stats', fxembed._initial()))
        self.enterContext(patch.object(fxembed, '_limited_until', 0))
        self.connection = self.enterContext(patch.object(feeds,'VerifiedConnection'))
        self.conn = self.connection.return_value
        self.reply = self.conn.getresponse.return_value
        self.reply.status = 200

    def test_normalized_original_and_headers(self):
        self.reply.read.return_value = page(status(1,url='https://other.example/a'),
                                          status(1),status(2,'other'),status(3,'author',type='tombstone'))
        name, rows = fxembed.fetch('AUTHOR',timeout=4)
        self.assertEqual(name,'昵称')
        self.assertEqual(len(rows),1)
        self.assertEqual(rows[0]['native_id'],'https://x.com/author/status/1')
        self.assertEqual(rows[0]['url'],rows[0]['native_id'])
        self.assertEqual(rows[0]['kind'],'article')
        self.assertEqual(rows[0]['published'],1700000000)
        self.assertEqual(self.connection.call_args.args,('api.fxtwitter.com',))
        self.assertLessEqual(self.connection.call_args.kwargs['timeout'],4)
        self.assertEqual(self.conn.request.call_args.args,('GET','/2/profile/author/statuses?count=10&with_replies=1'))
        self.assertEqual(rows.path,'with_replies')
        self.assertFalse(rows.partial)
        self.assertEqual(set(self.conn.request.call_args.kwargs['headers']),{'Accept','User-Agent'})
        self.conn.close.assert_called_once()

    def test_independent_options(self):
        reply = dict(screen_name='parent',status='789')
        by = dict(screen_name='author',name='昵称')
        self.reply.read.return_value = page(status(1),status(2,replying_to=reply),
            status(3,'writer',reposted_by=by),status(4,'other',reposted_by=by,replying_to=reply),
            status(5,'writer',reposted_by={'screen_name':'wrong'}),status(6,'wrong'),
            status(7,author={'screen_name':'author','protected':True}))
        for replies, reposts, ids in [(False,False,'1'),(True,False,'12'),(False,True,'13'),(True,True,'1234')]:
            _, rows = fxembed.fetch('author',replies=replies,reposts=reposts)
            self.assertEqual(''.join(row['url'][-1] for row in rows),ids)
            self.assertIn('with_replies=1',self.conn.request.call_args.args[1])
            if reposts:
                row = next(row for row in rows if row['url'].endswith('3'))
                self.assertEqual(row['url'],'https://x.com/writer/status/3')
                self.assertIn('转发 @writer',row['body'])

    def test_pagination_bound_and_cursor_encoding(self):
        cursor = 'next+/=&count=999'
        self.reply.read.side_effect = [page(status(1),cursor=cursor),page(status(1),status(2),cursor='again')]
        _, rows = fxembed.fetch('author')
        self.assertEqual(len(rows),2)
        self.assertEqual(self.conn.request.call_count,2)
        self.assertEqual(parse_qs(urlsplit(self.conn.request.call_args.args[1]).query),
                         {'cursor':[cursor],'count':['10'],'with_replies':['1']})

    def test_filtered_timeline_preserves_name(self):
        reply = status(2,replying_to=dict(screen_name='other',status='1'))
        repost = status(3,'writer',reposted_by=dict(screen_name='author',name='昵称'))
        for body in [page(reply),page(repost),page(reply,repost,status(4,'other'))]:
            self.reply.read.return_value = body
            with self.assertRaisesRegex(fxembed.FilteredEmpty, '^empty_feed$') as result:
                fxembed.fetch('author')
            self.assertEqual(result.exception.name,'昵称')
        self.reply.read.side_effect = [page(reply,cursor='n'),TimeoutError()]
        with self.assertRaises(fxembed.FilteredEmpty):
            fxembed.fetch('author')

    def test_reject_foreign_provider_but_accept_translation(self):
        self.reply.read.return_value = page(status(1,provider='bluesky'),status(2,provider='twitter'),
                                            status(3,translation={'provider':'other'}))
        self.assertEqual([r['url'][-1] for r in fxembed.fetch('author')[1]],['2','3'])

    def test_no_unnecessary_pagination(self):
        self.reply.read.return_value = page(*(status(i) for i in range(1,11)),cursor='next')
        self.assertEqual(len(fxembed.fetch('author')[1]),10)
        self.conn.request.assert_called_once()

    def test_retain_first_page_on_late_error(self):
        self.reply.read.side_effect = [page(status(1),cursor='next'),TimeoutError()]
        self.assertEqual(len(fxembed.fetch('author')[1]),1)
        self.assertEqual(self.conn.close.call_count,2)

    def test_media_quote_and_long_text(self):
        photo = 'https://pbs.twimg.com/media/one.png'
        thumb = 'https://pbs.twimg.com/ext_tw_video_thumb/two.jpg'
        cover = 'https://pbs.twimg.com/media/three.jpg'
        content = dict(blocks=[{'text':'长篇开头'}, {'text':'<img src="https://evil.example/">结尾'}])
        article = dict(title='长文',content=content,cover_media=dict(media_info=dict(original_img_url=cover)))
        quote = status(3,'writer',text='被引用内容',media=dict(videos=[dict(thumbnail_url=thumb)]))
        media = dict(photos=[dict(url=photo),dict(url=photo),dict(url='https://pbs.twimg.com.invalid/a'),
                             dict(url='https://pbs.twimg.com@evil.example/b')],
                     videos=[dict(thumbnail_url='https://other.example/c',url='https://video.twimg.com/v.mp4')])
        self.reply.read.return_value = page(status(1,quote=quote,article=article,media=media))
        row = fxembed.fetch('author')[1][0]
        self.assertEqual(row['title'],'长文')
        self.assertIn('长篇开头',row['body'])
        self.assertIn('结尾',row['body'])
        self.assertIn('引用 @writer',row['body'])
        self.assertEqual(row['image'],cover)
        parts = json.loads(row['layout'])['parts']
        self.assertEqual([p['src'] for p in parts if 'src' in p],[cover,photo,thumb])
        self.assertEqual([p['link'] for p in parts if 'link' in p],['https://x.com/writer/status/3'])
        self.assertNotIn('.mp4',row['layout'])

    def test_reject_untrusted_input_before_network(self):
        for value in ('','@name','a/b','abc?count=99','a'*16,'名字',None):
            with self.assertRaises(ValueError):
                fxembed.fetch(value)
        for bad in ('false',1,None):
            with self.assertRaises(ValueError):
                fxembed.fetch('author',reposts=bad)
        self.connection.assert_not_called()

    def test_redirect_and_errors(self):
        for code in (302,400,401,403,429):
            self.reply.status = code
            with self.assertRaisesRegex(ValueError,'http_'+str(code)):
                fxembed.fetch('author')
        self.reply.read.assert_not_called()
        self.assertEqual(self.connection.call_count,5)

    def test_invalid_json_mismatch_and_limits(self):
        for body, code in [(b'[]','not_feed'),(b'!','not_feed'),(page(status(1,'other')),'not_feed'),
                           (page(status('bad')),'not_feed'),(page(),'empty_feed'),
                           (b' '*(feeds.LIMIT+1),'too_large')]:
            self.reply.read.return_value=body
            with self.assertRaisesRegex(ValueError,code):
                fxembed.fetch('author')
        self.reply.read.assert_called_with(feeds.LIMIT+1)

    def test_switch_only_before_first_success(self):
        for error in (404,500,502,503,504,TimeoutError(),ConnectionResetError()):
            with self.subTest(error=error), patch.object(fxembed,'_stats',fxembed._initial()):
                self.conn.reset_mock()
                self.reply.read.return_value = page(status(1),cursor='more')
                first = Mock(status=error) if isinstance(error,int) else error
                self.conn.getresponse.side_effect = [first,self.reply]
                _, rows = fxembed.fetch('author', replies=True)
                self.assertTrue(rows.partial)
                self.assertEqual(rows.path,'standard')
                self.assertEqual(self.conn.request.call_count,2)
                self.assertIn('with_replies=1',self.conn.request.call_args_list[0].args[1])
                self.assertEqual(self.conn.request.call_args_list[1].args[1],
                                 '/2/profile/author/statuses?count=10')
                stats = fxembed.snapshot()
                self.assertEqual(stats['with_replies']['failed'],1)
                self.assertEqual(stats['standard']['success'],1)

    def test_cooldown_then_recover_primary(self):
        self.reply.read.return_value = page(status(1))
        bad = Mock(status=503)
        self.conn.getresponse.side_effect = [bad,self.reply,bad,self.reply,self.reply,self.reply]
        with patch.object(fxembed.time,'monotonic',return_value=100) as clock:
            for _ in range(3):
                _, rows = fxembed.fetch('author')
                self.assertFalse(rows.partial)
                self.assertEqual(rows.path,'standard')
            self.assertEqual(self.conn.request.call_count,5)
            self.assertGreater(fxembed.snapshot()['with_replies']['next_retry'],0)
            clock.return_value += 31
            self.assertEqual(fxembed.fetch('author')[1].path,'with_replies')
            self.assertEqual(fxembed.snapshot()['with_replies']['next_retry'],0)

    def test_no_updates_does_not_switch(self):
        self.reply.status = 204
        with self.assertRaisesRegex(fxembed.NoUpdates,'^no_updates$'):
            fxembed.fetch('author')
        self.conn.request.assert_called_once()
        self.assertEqual(fxembed.snapshot()['with_replies']['success'],1)

    def test_both_paths_rate_limited(self):
        for header, wait in [('120',120),(formatdate(1700000100,usegmt=True),100),('broken',60)]:
            with self.subTest(header=header), patch.object(fxembed,'_limited_until',0), \
                 patch.object(fxembed.time,'time',return_value=1700000000), \
                 patch.object(fxembed.time,'monotonic',return_value=20) as clock:
                self.conn.reset_mock()
                self.reply.status = 429
                self.reply.getheader.return_value = header
                with self.assertRaisesRegex(fxembed.RouteLimited,'^http_429$') as error:
                    fxembed.fetch('author')
                self.assertEqual(error.exception.retry_after,wait)
                self.assertEqual(fxembed.snapshot()['api_cooldown_until'],1700000000+wait)
                clock.return_value += wait-1
                with self.assertRaises(fxembed.RouteLimited) as blocked:
                    fxembed.fetch('other',replies=True)
                self.assertEqual(blocked.exception.retry_after,1)
                self.conn.request.assert_called_once()
                clock.return_value += 2
                self.reply.status = 200
                self.reply.read.return_value = page(status(1))
                self.assertEqual(fxembed.fetch('author')[1].path,'with_replies')
                self.assertEqual(fxembed.snapshot()['api_cooldown_until'],0)

    def test_no_switch_from_cursor_and_late_limit(self):
        self.reply.read.return_value = page(status(1),cursor='first')
        limit = Mock(status=429)
        limit.getheader.return_value = '120'
        self.conn.getresponse.side_effect = [self.reply,limit]
        with self.assertRaises(fxembed.RouteLimited):
            fxembed.fetch('author')
        self.assertEqual(self.conn.request.call_count,2)
        self.assertIn('with_replies=1&cursor=first',self.conn.request.call_args.args[1])
        with self.assertRaises(fxembed.RouteLimited):
            fxembed.fetch('other')
        self.assertEqual(self.conn.request.call_count,2)

    def test_timeout_is_shared_between_paths(self):
        with patch.object(fxembed.time,'monotonic',return_value=100) as clock:
            def slow(*args,**kwargs):
                clock.return_value += 4
                raise TimeoutError()
            with patch.object(fxembed,'_page',side_effect=slow) as read:
                with self.assertRaises(TimeoutError):
                    fxembed.fetch('author',timeout=3)
                read.assert_called_once()
                self.assertAlmostEqual(read.call_args.args[3],2.1)
                self.assertEqual(fxembed.snapshot()['with_replies']['avg_ms'],4000)

    def test_tls_verification_failure_never_switches(self):
        self.conn.connect.side_effect = fxembed.ssl.SSLCertVerificationError()
        with self.assertRaises(fxembed.ssl.SSLCertVerificationError):
            fxembed.fetch('author')
        self.connection.assert_called_once()
        self.conn.request.assert_not_called()

    def test_late_connection_is_closed_without_http(self):
        release = fxembed.threading.Event()
        closed = fxembed.threading.Event()
        self.conn.connect.side_effect = lambda: release.wait(2)
        self.conn.close.side_effect = closed.set
        try:
            with self.assertRaises(TimeoutError):
                fxembed._page('author',True,'',0.05)
        finally:
            release.set()
        self.assertTrue(closed.wait(1))
        self.conn.request.assert_not_called()

    def test_error_envelope_respects_cooldown(self):
        self.reply.getheader.return_value = '45'
        self.reply.read.return_value = b'{"code":429,"results":[]}'
        with self.assertRaises(fxembed.RouteLimited):
            fxembed.fetch('author')
        with self.assertRaises(fxembed.RouteLimited):
            fxembed.fetch('other')
        self.conn.request.assert_called_once()

    def test_recent_latency_or_poor_success_prefers_healthy_backup_then_reprobes(self):
        self.reply.read.return_value = page(status(1))
        for costs in [(4,4,4,1), (None,1,None,1)]:
            with patch.object(fxembed,'_stats',fxembed._initial()), \
                 patch.object(fxembed.time,'monotonic',return_value=100) as clock:
                fxembed._record('standard',99.5,None)
                for cost in costs:
                    clock.return_value += 5
                    fxembed._record('with_replies',clock.return_value-(cost or 1),
                                    None if cost else TimeoutError())
                self.assertEqual(fxembed.fetch('author')[1].path,'standard')
                clock.return_value += 31
                self.assertEqual(fxembed.fetch('author')[1].path,'with_replies')
