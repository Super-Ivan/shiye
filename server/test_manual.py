"""FeedBridge 手工快照合同。只使用虚构文本和临时 SQLite。"""
import html
from flask import g, request
import manual as notes
import unittest
from unittest.mock import patch

import test_hub
from test_hub import hub,store,feeds

SOURCE='00000000-0000-4000-a000-000000000001'


def sample(*docs,source=SOURCE):
    result=['<rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel>',
            f'<category>feedbridge-manual-v1:{source}</category>']
    for number,revision,body in docs:
        guid=f'00000000-0000-4000-b000-{number:012d}'
        plain=html.escape(html.escape(body,quote=False).replace('\n','<br/>'))
        result.append(f"""<item><guid isPermaLink="false">urn:uuid:{guid}</guid>
            <title>标题 {number}</title><category>feedbridge-v1:{source}:{guid}:{revision}:{feeds.digest(body)}:0:0</category>
            <pubDate>Sat, 12 Dec 2026 10:00:00 GMT</pubDate>
            <content:encoded>{plain}</content:encoded></item>""")
    return (''.join(result)+'</channel></rss>').encode()


# 仅用于构造旧库和核验历史导入合同，正式入口已经停用。
def legacy_import(action):
    if action not in ('preview','apply') or request.mimetype!='application/xml':
        raise ValueError()
    request.max_content_length=notes.LIMIT
    raw=request.get_data(cache=False)
    target,rows=notes.decode(raw)
    proof=None
    mode=request.headers.get('X-Import-Mode','')
    if action=='apply':
        proof=request.headers.get('X-Preview','')
        if not proof or mode not in ('merge','replace'):
            raise ValueError()
    with store.db(action=='apply') as c:
        return notes.process(c,g.admin,raw,target,rows,proof,mode=='replace')


class Manual(unittest.TestCase):
    def setUp(self):
        test_hub.Contract.setUp(self)
        (store.DATA/'admin').write_text('fixture')
        key=self.api.post('/admin/login',json={'password':'fixture'}).json['session']
        self.auth={'Authorization':'Admin '+key}

    def upload(self,raw,proof=None,mode='merge',auth=None):
        headers=(auth or self.auth).copy()
        if proof is not None:
            headers.update({'X-Preview':proof,'X-Import-Mode':mode})
        with patch.dict(hub.app.view_functions,import_notes=legacy_import):
            return self.api.post('/admin/notes/'+('preview' if proof is None else 'apply'),
                             headers=headers,data=raw,content_type='application/xml')

    def apply(self,raw,mode='merge'):
        return self.upload(raw,self.upload(raw).json['proof'],mode).json

    def items(self):
        return self.api.get('/api/v1/items?filter=knowledge',headers=self.headers).json['items']

    def test_retired_import_preserves_history(self):
        raw=sample((1,1,'旧笔记'))
        self.apply(raw)
        for action in ('preview','apply'):
            r=self.api.post('/admin/notes/'+action,headers=self.auth,data=raw,content_type='application/xml')
            self.assertEqual(r.status_code,410)
        self.assertEqual(len(self.items()),1)
        self.assertNotIn('knowledge',[kind for _,_,kind in feeds.DEFAULTS])
        self.assertFalse(any('bilibili/user/dynamic/' in url for _,url,_ in feeds.DEFAULTS))
        with store.db(True) as c:
            c.execute("UPDATE sources SET enabled=(category='knowledge')")
        with patch('feeds.download') as fetch:
            hub.run(True)
            fetch.assert_not_called()
        self.assertEqual(len(self.items()),1)

    def test_merge_replace(self):
        text='中文 <br/> &amp; 引号 " \n\n'+'<&>'*10000+'最后一段'
        raw=sample((1,1,text),(2,1,'其他'))
        preview=self.upload(raw).json
        self.assertEqual(self.items(),[])
        self.assertEqual(preview['changes'][0]['body'],text)
        out=self.upload(raw,preview['proof']).json
        self.assertEqual(out['changed'],2)
        self.assertEqual(self.apply(raw)['changed'],0)
        self.assertEqual(self.upload(raw,preview['proof']).status_code,409)
        first=next(x for x in self.items() if x['title']=='标题 1')
        detail='/api/v1/items/'+first['id']
        self.assertEqual(self.api.get(detail,headers=self.headers).json['body'],text)
        self.api.patch(detail+'/state',json={'starred':True,'read':True},headers=self.headers)
        newer=sample((1,2,'修改版'))
        self.assertEqual(self.apply(newer)['hidden'],0)
        self.assertEqual(len(self.items()),2)
        self.assertEqual(self.apply(newer,'replace')['hidden'],1)
        self.assertEqual(len(self.items()),1)
        updated=self.items()[0]
        self.assertEqual(updated['id'],first['id'])
        self.assertTrue(updated['starred'] and updated['read'])
        self.assertEqual(updated['revision'],2)
        self.assertEqual(self.upload(raw).status_code,409)
        self.assertEqual(self.upload(sample((1,2,'冲突'))).status_code,409)
        self.assertEqual(self.apply(sample((2,1,'其他')))['changed'],1)
        self.assertEqual(len(self.items()),2)
        self.assertEqual(self.apply(sample((1,1,'另一份'),source=SOURCE[:-1]+'2'))['changed'],1)
        self.assertEqual(len(self.items()),3)

    def test_no_network_or_widget(self):
        sid=self.apply(sample((1,1,'只在知识栏目')))['id']
        key=self.items()[0]['id']
        check=self.api.post('/api/v1/cache/check',headers=self.headers,json={'ids':[key]})
        self.assertFalse(check.json['states'][key]['widget'])
        for mode in ('latest','picks'):
            view=self.api.get('/api/v1/widget/highlights?mode='+mode,headers=self.headers)
            self.assertEqual(view.json['items'],[])
        with patch('feeds.download') as fetch:
            hub.run(True,sid)
            fetch.assert_not_called()
        result=self.api.post('/api/v1/refresh',json={'source':sid},headers=self.headers)
        self.assertTrue(result.json['manual_import'])

    def test_withdraw(self):
        raw=sample((1,1,'唯一篇目'))
        self.apply(raw)
        key=self.items()[0]['id']
        path=f'/admin/notes/{key}/withdraw'
        args=dict(confirm=True,revision=1)
        self.assertEqual(self.api.post(path,json=args,headers=self.headers).status_code,401)
        self.assertEqual(self.api.post(path,json=dict(args,revision=2),headers=self.auth).status_code,409)
        self.assertEqual(self.api.post(path,json=args,headers=self.auth).status_code,200)
        self.assertEqual(self.items(),[])
        self.assertEqual(self.api.get('/api/v1/items/'+key,headers=self.headers).status_code,404)
        self.assertEqual(self.upload(raw).json['changes'][0]['action'],'恢复')
        test_hub.Contract.ingest(self,test_hub.xml('普通来源'))
        other=self.api.get('/api/v1/items',headers=self.headers).json['items'][0]['id']
        self.assertEqual(self.api.post(f'/admin/notes/{other}/withdraw',json=args,headers=self.auth).status_code,409)

    def test_denied(self):
        raw=sample((1,1,'a'))
        self.assertEqual(self.upload(raw,auth=self.headers).status_code,401)
        self.assertEqual(self.upload(raw,'fake').status_code,409)
        proof=self.upload(raw).json['proof']
        self.assertEqual(self.upload(sample((1,1,'changed')),proof).status_code,409)
        with patch('manual.time.time',return_value=store.now()+601):
            self.assertEqual(self.upload(raw,proof).status_code,409)
        self.assertEqual(self.upload(b'x'*2000001).status_code,413)
        for invalid in (sample(),raw.replace(b':0:0',b':1:0'),raw.replace(b'>a<',b'>b<'),
                        sample((1,1,'a'),(1,1,'a')),test_hub.xml(),b'<!DOCTYPE rss>'+raw,
                        sample(*[(i,1,'a') for i in range(51)])):
            self.assertEqual(self.upload(invalid).status_code,400)
        self.assertEqual(self.items(),[])
