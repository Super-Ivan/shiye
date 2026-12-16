"""只处理 FeedBridge 手工导出的受限 XML，不读取网络或文件路径。"""
import hashlib
import hmac
import html
import re
import secrets
import time

from defusedxml import ElementTree
from defusedxml.common import DefusedXmlException
from feeds import digest, timestamp
from store import ingest, now

PREFIX = 'local:manual:'
LIMIT = 2_000_000
UUID = r'[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}'
MARK = re.compile(fr'feedbridge-v1:({UUID}):({UUID}):([1-9][0-9]{{0,8}}):([0-9a-f]{{64}}):0:0')
KEY = secrets.token_bytes(32)


def one(node, name):
    fields=node.findall(name)
    if len(fields)!=1 or len(fields[0]) or not fields[0].text:
        raise ValueError()
    return fields[0].text


def decode(raw):
    if not raw or len(raw)>LIMIT:
        raise ValueError()
    try:
        root=ElementTree.fromstring(raw.decode('utf-8-sig'),forbid_dtd=True)
    except (ElementTree.ParseError, DefusedXmlException, UnicodeError) as e:
        raise ValueError() from e
    if root.tag!='rss' or root.get('version')!='2.0' or len(root.findall('channel'))!=1:
        raise ValueError()
    channel=root.find('channel')
    match=re.fullmatch(fr'feedbridge-manual-v1:({UUID})',one(channel,'category'))
    nodes=channel.findall('item')
    if not match or not 1<=len(nodes)<=50:
        raise ValueError()
    source=match[1]
    rows={}
    for item in nodes:
        marker=MARK.fullmatch(one(item,'category'))
        guid=one(item,'guid')
        if (not marker or marker[1]!=source or guid!='urn:uuid:'+marker[2] or guid in rows
                or item.find('guid').get('isPermaLink')!='false'):
            raise ValueError()
        encoded=one(item,'{http://purl.org/rss/1.0/modules/content/}encoded')
        body=html.unescape(encoded.replace('<br/>','\n'))
        title=one(item,'title').strip()
        published=timestamp(one(item,'pubDate'))
        if (not title or len(title)>500 or not body.strip() or len(body)>80000
                or digest(body)!=marker[4] or published<=0):
            raise ValueError()
        rows[guid]=dict(native_id=guid,title=title,body=body,kind='article',image='',url='',
                        fingerprint=digest(title+'\0'+body),revision=int(marker[3]),
                        published=published,updated=published)
    return PREFIX+source, rows


def ticket(admin, raw, state, expires):
    message=f'{admin}|{hashlib.sha256(raw).hexdigest()}|{state}|{expires}'
    return hmac.new(KEY,message.encode(),'sha256').hexdigest()


def process(c, admin, raw, target, rows, proof, replace):
    source=c.execute('SELECT * FROM sources WHERE url=?',(target,)).fetchone()
    if source and not source['enabled']:
        return {'error':'disabled'},409
    if not source and c.execute('SELECT count(*) FROM sources').fetchone()[0]>=100:
        return {'error':'limit'},409
    name='导入的笔记 · '+target[len(PREFIX):][:8]
    existing={}
    if source:
        existing={r['native_id']:r for r in c.execute(
            'SELECT native_id,title,fingerprint,revision,active FROM items WHERE source=? ORDER BY native_id',
            (source['id'],))}
    state=digest(str([(k,r['revision'],r['fingerprint'],r['active']) for k,r in existing.items()]))
    changes=[]
    pending=[]
    for key,row in rows.items():
        old=existing.get(key)
        if old and (old['revision']>row['revision'] or
                    (old['revision']==row['revision'] and old['fingerprint']!=row['fingerprint'])):
            return {'error':'stale_revision'},409
        action=('新增' if not old else '恢复' if not old['active'] else
                '更新' if old['revision']<row['revision'] else '不变')
        changes.append(dict(title=row['title'],body=row['body'],action=action,revision=row['revision']))
        if action!='不变':
            pending.append(row)
    absent=[r for k,r in existing.items() if r['active'] and k not in rows]
    if proof is None:
        expires=now()+600
        return {'name':name,'changes':changes,'omitted':[r['title'] for r in absent],
                'proof':f'{expires}.'+ticket(admin,raw,state,expires)},200
    expiry,_,signature=proof.partition('.')
    if (not re.fullmatch('[0-9]{10}',expiry) or int(expiry)<=time.time()
            or not re.fullmatch('[a-f0-9]{64}',signature)
            or not hmac.compare_digest(signature,ticket(admin,raw,state,expiry))):
        return {'error':'preview_changed'},409
    if not source:
        c.execute("INSERT INTO sources(name,url,category) VALUES(?,?,'knowledge')",(name,target))
        source=c.execute('SELECT * FROM sources WHERE url=?',(target,)).fetchone()
    sid=source['id']
    if replace:
        c.executemany('UPDATE items SET active=0 WHERE source=? AND native_id=?',
                      [(sid,r['native_id']) for r in absent])
    if pending:
        ingest(c,source,pending,revisions_checked=True)
        c.executemany('UPDATE items SET revision=? WHERE source=? AND native_id=?',
                      [(r['revision'],sid,r['native_id']) for r in pending])
    c.execute('UPDATE sources SET last_success=?,due=0 WHERE id=?',(now(),sid))
    return {'id':sid,'changed':len(pending),'hidden':len(absent) if replace else 0},200
