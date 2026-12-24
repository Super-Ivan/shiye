"""网页认证。浏览器授权与移动设备令牌分开，外部读取实例不加载此模块。"""
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import tempfile

import store

COOKIE='__Secure-shiye-browser'
HTTP_COOKIE='shiye-lan-browser'
PATH='/admin/remember'
LIFETIME=90*86400
SESSION=4*3600
PREFIX='shiye-scrypt-v1$'
MEMBER_PREFIX='shiye-scrypt-v2$'


def credential():
    if store.space.get()!='admin' and store.original_space():
        path=store.account_root()/'primary.json'
        if not path.exists():
            return ''
        data=json.loads(path.read_text(encoding='utf8'))
        if data['username']!=store.primary_user() or not data['password'].startswith(MEMBER_PREFIX):
            raise RuntimeError('primary identity mismatch')
        return data['password']
    if store.space.get()!='admin':
        with store.db() as c:
            import recovery_guard
            if not recovery_guard.allowed(c):
                return ''
            row=c.execute('SELECT password FROM profile WHERE username=? AND enabled=1',(store.space.get(),)).fetchone()
            return row[0] if row else ''
    p=store.DATA/'admin'
    return p.read_text(encoding='utf8').strip() if p.is_file() else ''


def check(secret,record):
    if not record or not isinstance(secret,str) or not 1<=len(secret)<=256:
        return False
    if not record.startswith((PREFIX,MEMBER_PREFIX)):
        return hmac.compare_digest(record.encode(),secret.encode())
    _,salt,expected=record.split('$')
    return hmac.compare_digest(derive(secret,bytes.fromhex(salt),record.startswith(MEMBER_PREFIX)),bytes.fromhex(expected))


def derive(secret,salt,member=False):
    return hashlib.scrypt(secret.encode(),salt=salt,n=32768,r=8,p=3 if member else 1,maxmem=64*1024*1024,dklen=32)


def atomic(path,content):
    with tempfile.NamedTemporaryFile(dir=path.parent,delete=False) as f:
        tmp=Path(f.name)
        try:
            f.write(content.encode())
            f.flush()
            os.fsync(f.fileno())
        except BaseException:
            f.close()
            tmp.unlink(missing_ok=True)
            raise
    try:
        os.replace(tmp,path)
    finally:
        tmp.unlink(missing_ok=True)


def password_record(secret,member=False):
    low,high=(8,128) if member else (6,256)
    if (not isinstance(secret,str) or not low<=len(secret)<=high or secret!=secret.strip()
            or re.search(r'[\x00-\x1f\x7f]',secret)):
        raise ValueError()
    salt=secrets.token_bytes(16)
    return (MEMBER_PREFIX if member else PREFIX)+salt.hex()+'$'+derive(secret,salt,member).hex()


def replace(secret):
    if store.space.get()=='admin':
        atomic(store.DATA/'admin',password_record(secret)+'\n')
    elif store.original_space():
        record=password_record(secret,True)
        atomic(store.account_root()/'primary.json',
               json.dumps(dict(username=store.primary_user(),password=record)))
    else:
        record=password_record(secret,True)
        with store.db(True) as c:
            if not c.execute('UPDATE profile SET password=? WHERE username=? AND enabled=1',
                             (record,store.space.get())).rowcount:
                raise ValueError()


def file():
    override=os.getenv('HUB_BROWSER_DIR')
    folder=Path(override) if override else store.DATA/'browsers'
    if store.space.get()!='admin':
        folder=folder/('member-'+store.space.get())
    elif store.primary_user()!='admin':
        folder=folder/'system-admin'
    folder.mkdir(mode=0o700,exist_ok=True,parents=True)
    return folder/'sessions.json'


def active(now):
    path=file()
    if not path.exists():
        return {}
    raw=json.loads(path.read_text(encoding='utf8'))
    epoch=hashlib.sha256(credential().encode()).hexdigest()
    return {k:v for k,v in raw.items() if v['expires']>now and v['epoch']==epoch}


def save(grants):
    atomic(file(),json.dumps(grants))


def identify(cookie,binding=''):
    if binding is None or not cookie or not re.fullmatch('[A-Za-z0-9_-]{43}',cookie):
        return ''
    return hashlib.sha256((binding+cookie).encode()).hexdigest()


def issue(now,remember,previous,binding=''):
    if binding is None:
        raise ValueError()
    grants=active(now)
    grants.pop(identify(previous,binding),None)
    while len(grants)>=24:
        del grants[min(grants,key=lambda k:grants[k]['expires'])]
    cookie=secrets.token_urlsafe(32)
    key=identify(cookie,binding)
    grants[key]=dict(expires=now+(LIFETIME if remember else SESSION),remember=remember,
                     epoch=hashlib.sha256(credential().encode()).hexdigest())
    save(grants)
    return cookie,grants[key]

