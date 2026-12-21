"""默认回环。使用独立的直连或 Access 配置发送获准任务，核对签名回执。"""
import argparse
import base64
import ipaddress
from urllib.parse import urlsplit
import http.client
import hashlib
import hmac
import os
import re
import secrets
import ssl
from pathlib import Path
import sqlite3
import sys
import time

import inbox_protocol as wire

def lan_endpoint(file):
    # 独立发送包与本地工具均只读同目录的管理员配置，不从消息或投递描述中取目标。
    wire.require(not file.is_symlink())
    if not file.exists():
        return wire.hermes_endpoint({})
    wire.require(file.is_file() and file.stat().st_size<=1024)
    settings={}
    for line in file.read_text(encoding='ascii').splitlines():
        if not line or line.startswith('#'):
            continue
        key,sep,value=line.partition('=')
        wire.require(sep and key not in settings)
        settings[key]=value
    wire.require(set(settings)=={'HERMES_BIND','HERMES_PORT','HERMES_NETWORK'})
    return wire.hermes_endpoint(settings)


LAN_HOST,LAN_PORT,_=lan_endpoint(Path(__file__).resolve().with_name('hermes.local.env'))
LAN_TARGET=f'https://{LAN_HOST}:{LAN_PORT}'
LAN_TASKS=wire.LAN_TASKS


def lan_profile(path):
    wire.require(not path.is_symlink() and path.is_file() and path.stat().st_size<=65536)
    return wire.loads(path.read_bytes())


def lan_transport(profile,agent):
    host,port=LAN_HOST,LAN_PORT
    wire.require(profile['origin']==LAN_TARGET and profile['agent_id']==agent)
    tasks=profile['tasks']
    wire.require(isinstance(tasks,list) and all(isinstance(t,str) for t in tasks))
    if agent=='hermes':
        wire.require(len(tasks)==len(LAN_TASKS) and set(tasks)==set(LAN_TASKS))
    else:
        wire.require(profile.get('kind')=='agent-lan-v1' and wire.LAN_ID.fullmatch(agent)
                     and len(tasks)==1 and wire.LAN_ID.fullmatch(tasks[0]))
    allowed=frozenset(tasks)
    pem=profile['certificate']
    der=ssl.PEM_cert_to_DER_cert(pem)
    wire.require(hmac.compare_digest(hashlib.sha256(der).hexdigest(),profile['sha256']))
    tls=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    tls.minimum_version=ssl.TLSVersion.TLSv1_2
    tls.load_verify_locations(cadata=pem)
    def send(raw,headers):
        obj=wire.loads(raw)
        if obj.get('agent_id')!=agent or obj.get('task_id') not in allowed:
            return 403,b''
        conn=http.client.HTTPSConnection(host,port,timeout=12,context=tls)
        try:
            conn.connect()
            if not hmac.compare_digest(conn.sock.getpeercert(binary_form=True),der):
                raise ssl.SSLError('unexpected endpoint certificate')
            conn.request('POST',wire.PATH,raw,headers)
            response=conn.getresponse()
            if 300<=response.status<400:
                return 403,b''
            return response.status,response.read(8192)
        finally:
            conn.close()
    return send


def post(raw,headers):
    conn=http.client.HTTPConnection('127.0.0.1',19546,timeout=8)
    try:
        conn.request('POST',wire.PATH,raw,headers)
        res=conn.getresponse()
        return res.status,res.read(8192)
    finally:
        conn.close()


def private_json(path):
    if path.is_symlink() or (os.name!='nt' and path.stat().st_mode & 0o077):
        raise ValueError()
    return wire.loads(path.read_bytes())


def personal_transport(profile,config,*,remote=False):
    # 用独立核验过的连接配置限制目标，授权文件不能自行指定新主机、证书或队列。
    wire.require(set(profile)=={'kind','agent','task','grant','endpoint','key'}
                 and profile['kind']=='shiye-personal-v1' and config['format']=='shiye-1')
    agent,task=profile['agent'],profile['task']
    wire.require(wire.LAN_ID.fullmatch(agent) and wire.LAN_ID.fullmatch(task)
                 and re.fullmatch('[0-9a-f]{32}',profile['grant']) and wire.KEY.fullmatch(profile['key']))
    origin=config['origin']
    target=urlsplit(origin)
    plain=target.scheme=='http'
    port=target.port if plain else (target.port or 443)
    wire.require(profile['endpoint']==origin+wire.PATH)
    try:
        address=ipaddress.IPv4Address(target.hostname)
    except ValueError:
        wire.require(remote)
        import agent_remote
        agent_remote.origin(origin)
    else:
        wire.require(port and origin==target.scheme+'://'+str(address)+(':'+str(port) if target.port else '')
                     and any(address in ipaddress.ip_network(network)
                     for network in ('127.0.0.1/32','10.0.0.0/8','172.16.0.0/12','192.168.0.0/16')))
    if plain:
        # 仅接受显式选择的私网明文配置。TLS 失败不得降级或切换投递目标。
        wire.require(not remote and config['certificate']==config['sha256']==''
                     and config.get('remote_origin','')==config.get('remote_backup','')=='')
    else:
        wire.require(target.scheme=='https')
        der=base64.b64decode(config['certificate'],validate=True)
        wire.require(hmac.compare_digest(hashlib.sha256(der).hexdigest(),config['sha256']))
        context=ssl.create_default_context() if remote else ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.minimum_version=ssl.TLSVersion.TLSv1_2
        context.load_verify_locations(cadata=der)
        if remote:
            import agent_remote
            return agent_remote.transport(profile,config,context,der,target.hostname)

    def send(raw,headers):
        packet=wire.loads(raw)
        if packet.get('agent_id')!=agent or packet.get('task_id')!=task:
            return 403,b''
        conn=(http.client.HTTPConnection(str(address),port,timeout=15) if plain else
              http.client.HTTPSConnection(str(address),port,timeout=15,context=context))
        try:
            conn.connect()
            if not plain and not hmac.compare_digest(conn.sock.getpeercert(binary_form=True),der):
                raise ssl.SSLError('unexpected endpoint certificate')
            conn.request('POST',wire.PATH,raw,{**headers,'X-Shiye-Grant':profile['grant']})
            response=conn.getresponse()
            if 300<=response.status<400:
                return 403,b''
            return response.status,response.read(8192)
        finally:
            conn.close()
    return send


def personal_scope(profile,config):
    return ['personal-v1',config['origin'],config['sha256'],profile['grant'],profile['agent'],profile['task']]


def access_transport(profile,agent):
    host=profile['host']
    wire.require(re.fullmatch(r'(?=.{1,253}$)(?:[a-z0-9][a-z0-9-]{0,62}\.)+[a-z]{2,63}',host))
    wire.require(profile['agent_id']==agent and profile.get('approved') is True)
    tasks=profile['tasks']
    wire.require(isinstance(tasks,list) and tasks and all(wire.ID.fullmatch(t) for t in tasks))
    for k in ('client_id','client_secret'):
        wire.require(re.fullmatch('[!-~]{8,512}',profile[k]))
    def send(raw,headers):
        obj=wire.loads(raw)
        if obj['agent_id']!=agent or obj['task_id'] not in tasks:
            return 403,b''
        conn=http.client.HTTPSConnection(host,443,timeout=20,context=ssl.create_default_context())
        try:
            conn.request('POST',wire.PATH,raw,{**headers,'CF-Access-Client-Id':profile['client_id'],
                                             'CF-Access-Client-Secret':profile['client_secret']})
            response=conn.getresponse()
            if 300<=response.status<400:
                return 403,b''
            return response.status,response.read(8192)
        finally:
            conn.close()
    return send


def queue(path):
    wire.require(not path.is_symlink())
    db=sqlite3.connect(path,timeout=10)
    with db:
        db.execute("BEGIN IMMEDIATE")
        db.execute("""CREATE TABLE IF NOT EXISTS outbox(
            id TEXT PRIMARY KEY, payload BLOB NOT NULL, attempts INTEGER DEFAULT 0,
            due INTEGER DEFAULT 0, state TEXT DEFAULT 'pending', receipt BLOB)""")
        existing={r[1] for r in db.execute('pragma table_info(outbox)')}
        for column,kind in [('reason',"TEXT DEFAULT ''"),('lease',"TEXT DEFAULT ''"),('until_ts','INTEGER DEFAULT 0'),
                            ('retry_base','INTEGER DEFAULT 0')]:
            if column not in existing:
                db.execute('ALTER TABLE outbox ADD COLUMN '+column+' '+kind)
        db.execute('CREATE TABLE IF NOT EXISTS destinations(channel TEXT PRIMARY KEY,fingerprint TEXT NOT NULL)')
        db.execute('CREATE INDEX IF NOT EXISTS outbox_due ON outbox(state,due)')
    return db


class BindingError(Exception):
    pass


def bind(db,channel,scope):
    fingerprint=wire.digest(wire.encode(scope))
    with db:
        if not db.in_transaction:
            db.execute('BEGIN IMMEDIATE')
        saved=db.execute('SELECT fingerprint FROM destinations WHERE channel=?',(channel,)).fetchone()
        if saved and saved[0]!=fingerprint:
            raise BindingError()
        if not saved:
            if channel=='submit' and db.execute("SELECT 1 FROM outbox LIMIT 1").fetchone():
                raise BindingError()
            db.execute('INSERT INTO destinations VALUES(?,?)',(channel,fingerprint))


def bind_lan(db,profile):
    scope=[profile['agent_id'],profile['origin']]
    if profile['agent_id']!='hermes':
        scope.append(profile['tasks'][0])
    bind(db,'submit',scope)


def review(db):
    now=int(time.time())
    for key,attempts,due,state,reason,until in db.execute("""
        SELECT id,attempts,due,state,reason,until_ts FROM outbox WHERE state!='sent' ORDER BY rowid"""):
        remaining=max(0,max(due,until)-now) if state=='pending' else 0
        print(key,state,'尝试',attempts,'等待秒数',remaining,'原因',reason or 'new')
    print(dict(db.execute('SELECT state,count(*) FROM outbox GROUP BY state')))


def requeue(db,key):
    wire.require(re.fullmatch('[0-9a-f]{32}',key))
    with db:
        result=db.execute("""UPDATE outbox SET state='pending',due=0,reason='reviewed',retry_base=attempts
                          WHERE id=? AND state='review' AND receipt IS NULL""",(key,))
        wire.require(result.rowcount==1)


def add(db,raw):
    wire.require(len(raw)<=wire.LIMIT)
    obj=wire.loads(raw)
    wire.validate(obj)
    key=wire.receipt_id(obj)
    canonical=wire.encode(obj)
    with db:
        db.execute('INSERT OR IGNORE INTO outbox(id,payload) VALUES(?,?)',(key,canonical))
        wire.require(db.execute('SELECT payload FROM outbox WHERE id=?',(key,)).fetchone()[0]==canonical)
    return key


def flush(db,agent,secret,send=post):
    now=int(time.time())
    jobs=db.execute("""SELECT id FROM outbox WHERE state='pending' AND due<=? AND until_ts<=?
                    ORDER BY due,rowid LIMIT 25""",(now,now)).fetchall()
    for (key,) in jobs:
        lease=secrets.token_hex(16)
        tick=int(time.time())
        with db:
            claimed=db.execute("""UPDATE outbox SET lease=?,until_ts=? WHERE id=? AND state='pending'
                                AND due<=? AND until_ts<=?""",(lease,tick+120,key,tick,tick))
            if not claimed.rowcount:
                continue
            raw,attempts=db.execute('SELECT payload,attempts-retry_base FROM outbox WHERE id=?',(key,)).fetchone()
        obj=wire.loads(raw)
        wire.require(obj['agent_id']==agent and key==wire.receipt_id(obj))
        receipt=None
        state='pending'
        reason='network'
        try:
            status,response=send(raw,wire.headers(secret,agent,raw))
            reason='http_'+str(status)
            if status in (200,201):
                reason='receipt_invalid'
                result=wire.loads(response)
                if wire.verify_receipt(secret,result,obj):
                    receipt=wire.encode(result)
                    state='sent'
                    reason=''
            elif 400<=status<500 and status not in (408,429):
                state='review'
                info=wire.loads(response) if response else {}
                if isinstance(info,dict) and info.get('error') in ('batch_conflict','revision_conflict','source_paused','source_limit',
                                                                   'report_limit','item_limit','storage_low'):
                    reason=info['error']
        except (OSError,http.client.HTTPException,ValueError,RecursionError):
            pass
        with db:
            due=int(time.time())+min(3600,30*2**min(attempts,7)) if state=='pending' else 0
            db.execute("""UPDATE outbox SET attempts=attempts+1,due=?,state=?,receipt=?,reason=?,lease='',until_ts=0
                WHERE id=? AND state='pending' AND lease=?""",(due,state,receipt,reason,key,lease))
    return dict(db.execute('SELECT state,count(*) FROM outbox GROUP BY state'))


if __name__=='__main__':
    os.umask(0o077)
    p=argparse.ArgumentParser()
    p.add_argument('--identity',type=Path)
    p.add_argument('--queue',type=Path,required=True)
    group=p.add_mutually_exclusive_group()
    group.add_argument('--input',type=Path)
    group.add_argument('--status',action='store_true')
    group.add_argument('--retry',metavar='RECEIPT_ID')
    channel=p.add_mutually_exclusive_group()
    channel.add_argument('--access-profile',type=Path)
    channel.add_argument('--lan-profile',type=Path)
    channel.add_argument('--personal-profile',type=Path)
    p.add_argument('--hub-config',type=Path)
    p.add_argument('--remote',action='store_true',help='仅使用个人配置中的公网加密投递线路')
    args=p.parse_args()
    try:
        wire.require(not args.remote or args.personal_profile)
        if args.status or args.retry is not None:
            wire.require(args.queue.is_file())
            db=queue(args.queue)
            if args.retry is not None:
                requeue(db,args.retry)
            review(db)
            db.close()
            sys.exit(0)
        if args.personal_profile:
            wire.require(args.hub_config and not args.identity)
            profile=private_json(args.personal_profile)
            config=lan_profile(args.hub_config)
            transport=personal_transport(profile,config,remote=args.remote)
            identity=dict(agent_id=profile['agent'],key=profile['key'])
            access=dict(tasks=[profile['task']])
        else:
            wire.require(not args.hub_config)
            wire.require(args.identity is not None)
            identity=private_json(args.identity)
            wire.require(wire.ID.fullmatch(identity['agent_id']) and wire.KEY.fullmatch(identity['key']))
            access=private_json(args.access_profile) if args.access_profile else None
            if args.lan_profile:
                access=lan_profile(args.lan_profile)
                wire.require(identity.get('origin')==LAN_TARGET)
                transport=lan_transport(access,identity['agent_id'])
                destination=LAN_TARGET
            else:
                transport=access_transport(access,identity['agent_id']) if args.access_profile else post
                destination=access['host'] if access else 'loopback'
            wire.require(identity.get('origin',destination)==destination)
        raw=None
        if args.input:
            if args.input.stat().st_size>wire.LIMIT:
                raise ValueError()
            raw=args.input.read_bytes()
            packet=wire.loads(raw)
            wire.validate(packet)
            wire.require(packet['agent_id']==identity['agent_id'])
            wire.require(not access or packet['task_id'] in access['tasks'])
        db=queue(args.queue)
        if args.personal_profile:
            bind(db,'submit',personal_scope(profile,config))
        elif args.lan_profile:
            bind_lan(db,access)
        else:
            bind(db,'submit',[identity['agent_id'],destination])
        if raw:
            add(db,raw)
        states=flush(db,identity['agent_id'],identity['key'],transport)
        print(states)
        db.close()
        if states.get('review'):
            sys.exit(2)
        if states.get('pending'):
            sys.exit(3)
    except BindingError:
        sys.exit('该队列未绑定或原身份与目标不一致。保留旧库，核对原配置，新目标请用独立队列。')
    except Exception:
        sys.exit('发送失败，请检查输入、权限和队列。')

