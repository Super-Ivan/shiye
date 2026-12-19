"""独立回环收件器。没有 Hub 登录、读接口或任何外部抓取能力。"""
import argparse
from collections import deque
from contextlib import closing
import hmac
import ipaddress
import json
import logging
import os
import re
import shutil
import sqlite3
import threading
import time
from pathlib import Path

from flask import Flask, request
from werkzeug.exceptions import HTTPException
import inbox_protocol as wire
import store


class Conflict(Exception):
    pass


def limits(task):
    reports=task.get('max_reports',4000)
    items=task.get('max_items',10000)
    wire.require(type(reports) is int and 1<=reports<=100000)
    wire.require(type(items) is int and 1<=items<=1000000)
    return reports,items


def capacity(c,sid,task,items,prefix=''):
    # 事务内校验，重签同一已提交批次不占用额外名额。
    max_reports,max_items=limits(task)
    directory=store.account_root() if prefix and not store.original_space() else store.DATA
    if shutil.disk_usage(directory).free<256*1024*1024:
        raise Conflict('storage_low')
    if c.execute('SELECT count(*) FROM inbox_reports WHERE source=?',(sid,)).fetchone()[0]>=max_reports:
        raise Conflict('report_limit')
    total=c.execute('SELECT count(*) FROM items WHERE source=?',(sid,)).fetchone()[0]
    if total+len(items)>max_items:
        ids=[prefix+i['id'] for i in items]
        placeholders=','.join('?' for _ in ids)
        existing=c.execute('SELECT count(*) FROM items WHERE source=? AND native_id IN ('+placeholders+')',
                           (sid,*ids)).fetchone()[0]
        if total+len(items)-existing>max_items:
            raise Conflict('item_limit')


def body(item):
    parts=[item.get('summary',''),item['body']]
    if item.get('tags'):
        parts.append('标签  '+' · '.join(item['tags']))
    if item.get('metrics'):
        parts.append('   '.join(f'{k} {v}' for k,v in sorted(item['metrics'].items())))
    return '\n\n'.join(p for p in parts if p)


def receive(data,task,published,*,lan_agent=False):
    # 同名的其他接收通道不能借助新 LAN 授权改写已有文章或取回其回执。
    url=('local:agent:lan:' if lan_agent else 'local:agent:')+data['agent_id']+':'+data['task_id']
    with store.db(True) as c:
        return receive_in(c,data,task,published,url)


def receive_in(c,data,task,published,url,*,scope=''):
    """调用方先验证身份和授权，在同一事务内写入。旧通道保留原始身份。"""
    receipt=wire.receipt_id(data)
    report=wire.digest(wire.encode([scope,receipt]))[:32] if scope else receipt
    prefix=scope+'/' if scope else ''
    digest=wire.digest(wire.encode(data))
    prior=c.execute('''SELECT r.digest,r.receipt,s.url FROM inbox_reports r
                       JOIN sources s ON s.id=r.source WHERE r.id=?''',(report,)).fetchone()
    if prior:
        if prior['digest']!=digest or prior['url']!=url:
            raise Conflict('batch_conflict')
        return json.loads(prior['receipt']),200
    source=c.execute('SELECT * FROM sources WHERE url=?',(url,)).fetchone()
    if not source:
        if c.execute('SELECT count(*) FROM sources').fetchone()[0]>=100:
            raise Conflict('source_limit')
        c.execute("INSERT INTO sources(name,url,category) VALUES(?,?,'agent')",(task['name'],url))
        source=c.execute('SELECT * FROM sources WHERE url=?',(url,)).fetchone()
    if source['category']!='agent' or not source['enabled']:
        raise Conflict('source_paused')
    sid=source['id']
    capacity(c,sid,task,data['items'],prefix)
    counts=dict(created=0,updated=0,unchanged=0,older=0)
    members=[]
    # 同一批次使用相同发布时间，Hub 以写入序号倒序分页。
    for item in reversed(data['items']):
        native=prefix+item['id']
        rev=item['revision']
        fp=wire.digest(wire.encode(item))
        prior=c.execute('SELECT id,revision,fingerprint FROM items WHERE source=? AND native_id=?',
                        (sid,native)).fetchone()
        if prior and rev<=prior['revision']:
            if rev==prior['revision'] and fp!=prior['fingerprint']:
                raise Conflict('revision_conflict')
            counts['unchanged' if rev==prior['revision'] else 'older']+=1
            members.append((report,prior['id'],rev))
            continue
        store.ingest(c,source,[dict(native_id=native,title=item['title'],body=body(item),
            url=item.get('url',''),image='',kind='article',published=published,updated=0,fingerprint=fp)])
        row=c.execute('SELECT id FROM items WHERE source=? AND native_id=?',(sid,native)).fetchone()
        key=row['id']
        c.execute('UPDATE items SET revision=?,updated=? WHERE id=?',(rev,store.now(),key))
        c.execute('DELETE FROM inbox_allowed WHERE item=?',(key,))
        if task.get('widget') is True and (scope or item.get('widget') is True):
            c.execute('INSERT INTO inbox_allowed VALUES(?)',(key,))
        counts['updated' if prior else 'created']+=1
        members.append((report,key,rev))
    result=dict(receipt_id=receipt,batch_id=data['batch_id'],sha256=digest,counts=counts)
    c.execute('INSERT INTO inbox_reports(id,source,batch,title,markdown,published,digest,receipt) VALUES(?,?,?,?,?,?,?,?)',
              (report,sid,data['batch_id'],data['title'],data.get('markdown',''),published,digest,wire.encode(result).decode()))
    c.executemany('INSERT INTO inbox_members VALUES(?,?,?)',reversed(members))
    c.execute('UPDATE sources SET last_success=?,due=0 WHERE id=?',(store.now(),sid))
    return result,201


def configuration(path):
    if path.is_symlink() or (path.stat().st_mode & 0o077 and os.name!='nt'):
        raise ValueError('private policy required')
    config=wire.loads(path.read_bytes())
    keys=set()
    for agent,entry in config.items():
        secret=entry['key']
        wire.require(wire.ID.fullmatch(agent) and wire.KEY.fullmatch(secret) and secret not in keys)
        keys.add(secret)
        for task,spec in entry['tasks'].items():
            wire.require(wire.ID.fullmatch(task))
            wire.string(spec['name'],60)
            limits(spec)
    return config


def application(policy,host,*,unix=False):
    app=Flask(__name__,static_folder=None)
    app.config['MAX_CONTENT_LENGTH']=wire.LIMIT
    recent=deque()
    lock=threading.Lock()

    @app.before_request
    def boundary():
        raw=request.environ.get('RAW_URI',request.environ.get('REQUEST_URI',''))
        local=(not request.remote_addr if unix else ipaddress.ip_address(request.remote_addr).is_loopback)
        if (request.method!='POST' or request.path!=wire.PATH or raw!=wire.PATH or request.query_string
                or request.host!=host or not local
                or any(header.lower().startswith(('x-forwarded-','cf-')) for header in request.headers.keys())
                or any(header in request.headers for header in ('Cookie','Origin','Authorization','Forwarded','X-Real-IP'))):
            return {'error':'denied'},403
        if request.mimetype!='application/json' or request.content_encoding:
            return {'error':'json_required'},415
        if request.content_length is None or request.content_length>wire.LIMIT:
            return {'error':'size'},413
        with lock:
            tick=time.monotonic()
            while recent and recent[0]<tick-60:
                recent.popleft()
            if len(recent)>=120:
                return {'error':'busy'},429
            recent.append(tick)

    @app.errorhandler(Exception)
    def error(exc):
        if isinstance(exc,HTTPException):
            return {'error':'request'},exc.code
        if isinstance(exc,Conflict):
            return {'error':str(exc)},409
        if isinstance(exc,(ValueError,TypeError,RecursionError,OverflowError)):
            return {'error':'invalid_payload'},400
        return {'error':'unavailable'},503

    @app.after_request
    def private(response):
        response.headers['Cache-Control']='no-store'
        return response

    @app.post(wire.PATH,provide_automatic_options=False)
    def submit():
        agent,stamp,nonce,signature=[request.headers.get('X-Agent-'+s,'') for s in ('Id','Time','Nonce','Signature')]
        raw=request.get_data()
        now=store.now()
        try:
            entry=policy().get(agent)
        except Exception:
            return {'error':'unavailable'},503
        if (not entry or entry.get('enabled') is not True or not re.fullmatch('[0-9]{10}',stamp)
                or abs(now-int(stamp))>wire.WINDOW or not re.fullmatch('[a-f0-9]{32}',nonce)
                or not wire.KEY.fullmatch(signature)
                or not hmac.compare_digest(signature,wire.signature(entry['key'],agent,stamp,nonce,raw))):
            return {'error':'unauthorized'},401
        with store.db(True) as c:
            c.execute('DELETE FROM inbox_nonces WHERE accepted<?',(now-2*wire.WINDOW,))
            if c.execute('SELECT count(*) FROM inbox_nonces WHERE agent=? AND accepted>?',(agent,now-60)).fetchone()[0]>=30:
                return {'error':'busy'},429
            try:
                c.execute('INSERT INTO inbox_nonces VALUES(?,?,?)',(agent,nonce,now))
            except sqlite3.IntegrityError:
                return {'error':'replay'},409
        data=wire.loads(raw)
        published=wire.validate(data)
        task=entry['tasks'].get(data['task_id'])
        if data['agent_id']!=agent or not task:
            return {'error':'forbidden'},403
        if os.getenv('HERMES_ONLY')=='1':
            if agent=='hermes':
                if data['task_id'] not in wire.LAN_TASKS:
                    return {'error':'forbidden'},403
            elif not (wire.policy_lan(os.environ) and entry.get('lan') is True
                      and wire.LAN_ID.fullmatch(agent) and wire.LAN_ID.fullmatch(data['task_id'])):
                return {'error':'forbidden'},403
            task=dict(task,widget=False,mail=False)
        elif entry.get('lan') is True:
            return {'error':'forbidden'},403
        result,status=receive(data,task,published,lan_agent=agent!='hermes' and entry.get('lan') is True)
        result['proof']=wire.sign_receipt(entry['key'],result)
        return result,status
    return app


def check_writer_data(directory):
    # 共享目录必须遮住 admin。候选空目录仅允许显式初始化。
    if directory.is_symlink() or not directory.is_dir():
        raise RuntimeError('invalid storage mount')
    permitted={'hub.sqlite','hub.sqlite-shm','hub.sqlite-wal','hub.sqlite-journal','admin'}
    for file in directory.iterdir():
        if file.name not in permitted or file.is_symlink() or not file.is_file():
            raise RuntimeError('unexpected file in storage')
        if file.name=='admin' and (file.stat().st_size or os.access(file,os.W_OK)):
            raise RuntimeError('admin file must be masked read-only')
    database=directory/'hub.sqlite'
    if os.getenv('INBOX_STORAGE')=='fixture':
        return
    if os.getenv('INBOX_STORAGE')!='shared' or not (directory/'admin').exists() or not database.is_file():
        raise RuntimeError('storage mode not approved')
    with closing(sqlite3.connect(database.resolve().as_uri()+'?mode=ro',uri=True)) as c:
        present={row[0] for row in c.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        if not {'sources','source_options','items','state','inbox_reports','inbox_members','inbox_allowed','inbox_nonces'}<=present:
            raise RuntimeError('incompatible storage')


def writer():
    """仅由无网络的 Unix socket 容器调用。每次请求重读策略，支持独立停用。"""
    if wire.policy_lan(os.environ) and os.getenv('HERMES_ONLY')!='1':
        raise RuntimeError('LAN policy requires an isolated LAN writer')
    path=Path('/policy/agents.json')
    configuration(path)
    check_writer_data(store.DATA)
    if os.getenv('INBOX_STORAGE')=='fixture':
        store.init()
    return application(lambda:configuration(path),'writer.internal',unix=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--policy',type=Path,required=True)
    parser.add_argument('--data',type=Path,required=True)
    args=parser.parse_args()
    configuration(args.policy)
    store.DATA=args.data
    store.init()
    logging.getLogger('werkzeug').disabled=True
    application(lambda:configuration(args.policy),'127.0.0.1:19546').run(host='127.0.0.1',port=19546,debug=False)

