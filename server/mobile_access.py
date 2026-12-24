"""家庭网内给已配对设备下发独立的外网阅读凭据，外网按设备及来源授权。"""
import base64
import hashlib
import hmac
import json
import re
import secrets
import threading
from flask import request
import feeds
import identity_index
import mobile_gateway
import store

LIFETIME=90*86400

# 手选范围固定在授权时的地址。跟随模式按家庭订阅集合实时计算。
def eligible(c):
    return {row['id']:row for row in c.execute("""
        SELECT s.id,s.name,s.url FROM sources s LEFT JOIN source_options o ON o.id=s.id
        WHERE s.enabled=1 AND s.category='subscription' AND coalesce(o.archived,0)=0
        AND coalesce(o.original,'')='' AND (s.url LIKE 'https://%' OR s.url LIKE 'route:%')
        ORDER BY s.id""")}


def binding(origins):
    prefix='signed-v1\n' if mobile_gateway.proxy_http() else ''
    return feeds.digest(prefix+'\n'.join(origins))


def following(grant):
    return bool(grant and grant['binding']==binding(mobile_gateway.origins()) and
                json.loads(grant['sources'])=={'follow':True})


def selection(c, grant):
    if not grant or grant['binding'] != binding(mobile_gateway.origins()):
        return []
    allowed=json.loads(grant['sources'])
    if following(grant):
        # 只跟随普通订阅。投递报告、笔记与管理数据不因设备开通而对外开放。
        return [r[0] for r in c.execute("""SELECT s.id FROM sources s
            LEFT JOIN source_options o ON o.id=s.id WHERE s.category='subscription'
            AND s.enabled=1 AND coalesce(o.archived,0)=0 ORDER BY s.id""")]
    return [sid for sid,row in eligible(c).items() if allowed.get(str(sid))==feeds.digest(row['url'])]


def authorize(c,device,ids):
    if not isinstance(ids,list) or len(ids)>100 or any(type(i) is not int for i in ids):
        raise ValueError()
    if not ids:
        # 即使以后才启用自动同步，也不能覆盖已经关闭的决定。注销配对时级联清除。
        _save(c,device,mobile_gateway.origins(),'{}')
        return
    routes=mobile_gateway.origins()
    sources=eligible(c)
    if not routes[0] or len(set(ids))!=len(ids) or not set(ids)<=sources.keys():
        raise ValueError()
    scope=json.dumps({i:feeds.digest(sources[i]['url']) for i in ids})
    _save(c,device,routes,scope)


def follow(c,device):
    routes=mobile_gateway.origins()
    if not routes[0]:
        raise ValueError()
    _save(c,device,routes,json.dumps({'follow':True}))


def _save(c,device,routes,scope):
    # 每次授权都使此前的两枚凭据失效，即使授权范围相同。
    c.execute("""INSERT OR REPLACE INTO mobile_grants(device,salt,binding,sources)
                 VALUES(?,?,?,?)""",(device,secrets.token_hex(32),binding(routes),scope))


def account_device(c,device):
    # 线路、设备名和账号标识本身都不证明持有人曾经登录该账号。
    return mobile_gateway.public_login() and mobile_gateway.proxy_http() and password_device(c,device)


def password_device(c,device):
    return bool(c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='account_logins'").fetchone()
                and c.execute('SELECT 1 FROM account_logins WHERE device=?',(device,)).fetchone())


def can_manage(c,device,grant):
    return following(grant) and account_device(c,device)


def route_info(c,device):
    routes=mobile_gateway.origins()
    row=c.execute('SELECT * FROM mobile_grants WHERE device=?',(device,)).fetchone()
    if not routes[0]:
        state='unconfigured'
    elif not row:
        state='pending'
    elif not json.loads(row['sources']):
        state='disabled'
    elif row['binding']!=binding(routes):
        state='changed'
    elif row['expires'] and row['expires']<=store.now():
        state='expired'
    else:
        state='follow' if following(row) else 'custom'
    return dict(account_read=state=='follow' and account_device(c,device),route_state=state,route_expires=row['expires'] if row else 0,
                route_logout=public_logout())


def public_logout():
    return mobile_gateway.public_login() and mobile_gateway.proxy_http()


def personal_device(c,origin,credential,*,logout=False):
    # 凭据只在 Hub 内层 TLS 中接收，不能把外层代理的请求头当作管理凭据。
    routes=mobile_gateway.origins()
    if not origin or origin not in routes or not isinstance(credential,str) or not re.fullmatch(r'[a-zA-Z0-9_-]{43}',credential):
        return None
    column='direct_hash' if routes[0]==origin else 'backup_hash'
    row=c.execute(f"""SELECT g.* FROM mobile_grants g JOIN devices d ON d.key=g.device
                      WHERE g.{column}=? AND g.binding=? AND g.expires>?""",
                  (feeds.digest(credential),binding(routes),store.now())).fetchone()
    if row and logout and public_logout() and (following(row) or selection(c,row)):
        return row['device']
    if row and can_manage(c,row['device'],row):
        return row['device']


def config(c,device,credential):
    routes=mobile_gateway.origins()
    if not routes[0]:
        return {'enabled':False}
    grant=c.execute('SELECT * FROM mobile_grants WHERE device=?',(device,)).fetchone()
    selected=selection(c,grant)
    if not selected and not following(grant):
        return {'enabled':False}
    salt=grant['salt']
    if grant['expires'] and grant['expires']<=store.now():
        salt=secrets.token_hex(32)
        c.execute('UPDATE mobile_grants SET salt=? WHERE device=?',(salt,device))
    result=dict(enabled=True,direct=routes[0],backup=routes[1],count=len(selected),follow=following(grant))
    if mobile_gateway.public_only():
        result['public_only']=True
    if can_manage(c,device,grant):
        result.update(manage=True,account_read=True)
    if mobile_gateway.proxy_http():
        result['signed']=True
    hashes=[]
    for label,origin in zip(('direct','backup'),routes):
        if origin:
            context='\n'.join(('shiye-mobile-v1',salt,label,origin))
            mac=hmac.digest(credential.encode(),context.encode(),'sha256')
            token=base64.urlsafe_b64encode(mac).decode().rstrip('=')
        else:
            token=''
        result[label+'_token']=token
        hashes.append(feeds.digest(token) if token else None)
    if hashes!=[grant['direct_hash'],grant['backup_hash']] or grant['expires']<store.now()+LIFETIME-86400:
        c.execute('UPDATE mobile_grants SET direct_hash=?,backup_hash=?,expires=? WHERE device=?',
                  (*hashes,store.now()+LIFETIME,device))
    return result


_used={}
_nonce_lock=threading.Lock()


def _signature(origin,authorization):
    # 网关已经限制方法、原始路径及请求体大小。签名覆盖完整目标，代理不能改写。
    if not re.fullmatch(r'Shiye1 [0-9]{10}\.[a-f0-9]{32}\.[a-f0-9]{64}',authorization):
        return None
    stamp,nonce,mac=authorization[7:].split('.')
    now=store.now()
    if abs(now-int(stamp))>90:
        return None
    target=request.environ['RAW_URI']
    msg=f'{stamp}.{nonce}\n{origin}\n{request.method}\n{target}\n'.encode()+request.get_data()
    return now,stamp,mac,msg


def candidates(origin,authorization,*,personal=False):
    routes=mobile_gateway.origins()
    if not origin or origin not in routes or not isinstance(authorization,str):
        return ()
    kind=('direct_hash' if origin==routes[0] else 'backup_hash',binding(routes))
    if personal:
        token=authorization
    elif mobile_gateway.proxy_http():
        parts=_signature(origin,authorization)
        return identity_index.signed_candidates(kind,parts[3],parts[2]) if parts else ()
    elif authorization.startswith('Bearer '):
        token=authorization[7:]
    else:
        return ()
    if not re.fullmatch(r'[a-zA-Z0-9_-]{43}',token):
        return ()
    return identity_index.candidates(kind,feeds.digest(token))


def _signed(c,origin,column,authorization,routes):
    parts=_signature(origin,authorization)
    if not parts:
        return None
    now,stamp,mac,msg=parts
    for row in c.execute('''SELECT g.* FROM mobile_grants g JOIN devices d ON d.key=g.device
                            WHERE g.binding=? AND g.expires>?''',(binding(routes),now)):
        key=row[column]
        if not key or not hmac.compare_digest(hmac.digest(bytes.fromhex(key),msg,'sha256').hex(),mac):
            continue
        # 同一请求在读事务、图片返回或写事务中会重验授权，只登记一次。
        if request.environ.get('shiye.verified')!=mac:
            with _nonce_lock:
                for code in [k for k,end in _used.items() if end<now]:
                    del _used[code]
                if mac in _used or len(_used)>=2048:
                    return None
                _used[mac]=int(stamp)+90
                request.environ['shiye.verified']=mac
        return row if following(row) or selection(c,row) else None
    return None


def authenticate(c,origin,authorization):
    routes=mobile_gateway.origins()
    if not origin or origin not in routes:
        return None
    column='direct_hash' if origin==routes[0] else 'backup_hash'
    if mobile_gateway.proxy_http():
        return _signed(c,origin,column,authorization,routes)
    if not re.fullmatch(r'Bearer [A-Za-z0-9_-]{43}',authorization):
        return None
    grant=c.execute(f"""SELECT g.* FROM mobile_grants g JOIN devices d ON d.key=g.device
        WHERE g.{column}=? AND g.binding=? AND g.expires>?""",
        (feeds.digest(authorization[7:]),binding(routes),store.now())).fetchone()
    return grant if following(grant) or selection(c,grant) else None


def item(data):
    # 原始 GUID 可能含私人地址，远程配图只允许 Hub 按图片序号取回。
    data.pop('native_id',None)
    data.pop('image',None)
    return data
