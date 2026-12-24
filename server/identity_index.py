"""单进程候选库索引。只定位，不能替代目标库事务内的身份与授权检查。"""
import hmac
import re
import sqlite3
import threading
import time
from collections import Counter
from contextlib import closing

import store

_lock=threading.Lock()
_site=None
_keys={}       # 账号 -> {(用途, 摘要)}
_owners={}     # (用途, 摘要) -> 账号集合。多个归属时拒绝定位。
_failed={}
_counts=Counter()
_digest=re.compile('[a-f0-9]{64}')
_tables={'devices','mobile_grants','agent_grants','agent_owner','profile'}
_writes={sqlite3.SQLITE_INSERT,sqlite3.SQLITE_UPDATE,sqlite3.SQLITE_DELETE,sqlite3.SQLITE_DROP_TABLE}


def _scope():
    return store.DATA.absolute(),store.account_root(),store.primary_user()


def invalidate():
    """离线恢复、替换整库后重启或主动丢弃索引。"""
    global _site
    with _lock:
        _site=None
        _keys.clear()
        _owners.clear()
        _failed.clear()


def _read(c,name):
    tables={r[0] for r in c.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    if name!=_site[2]:
        if c.execute('SELECT username,enabled FROM profile').fetchall()!=[(name,1)]:
            return set()
    keys={('device',key) for key, in c.execute('SELECT key FROM devices')
          if isinstance(key,str) and _digest.fullmatch(key)}
    if 'mobile_grants' in tables:
        for binding,direct,backup in c.execute('''SELECT binding,direct_hash,backup_hash
                FROM mobile_grants JOIN devices ON devices.key=mobile_grants.device'''):
            if isinstance(binding,str) and _digest.fullmatch(binding):
                for kind,key in (('direct_hash',direct),('backup_hash',backup)):
                    if isinstance(key,str) and _digest.fullmatch(key):
                        keys.add(((kind,binding),key))
    if 'agent_grants' in tables and _site[2]!='admin':
        for gid, in c.execute('''SELECT g.id FROM agent_grants g JOIN agent_owner a ON a.uid=g.owner
                                WHERE a.id=1 AND a.username=? AND g.active=1''',(name,)):
            if isinstance(gid,str) and re.fullmatch('[a-f0-9]{32}',gid):
                keys.add(('grant',store.digest(gid)))
    return keys


def _refresh(name):
    # 独立短读事务。忙库延后重试，不等待普通业务连接的长超时，不创建丢失的文件。
    _counts['refreshes']+=1
    try:
        path=_site[0]/'hub.sqlite' if name==_site[2] else store.member_path(name)
        with closing(sqlite3.connect(path.as_uri()+'?mode=ro',uri=True,timeout=.025)) as c:
            c.execute('PRAGMA trusted_schema=OFF')
            c.execute('BEGIN')
            keys=_read(c,name)
    except (sqlite3.Error,OSError,ValueError,RuntimeError):
        _counts['errors']+=1
        _failed[name]=time.monotonic()+10
        return
    _failed.pop(name,None)
    for key in _keys.get(name,()):
        _owners[key].discard(name)
        if not _owners[key]:
            del _owners[key]
    _keys[name]=keys
    for key in keys:
        _owners.setdefault(key,set()).add(name)


def _ensure(scope):
    global _site
    if scope!=_site:
        import accounts
        members=accounts.members()
        _keys.clear()
        _owners.clear()
        _failed.clear()
        _counts['rebuilds']+=1
        _site=scope
        for name in [scope[2],*members]:
            _refresh(name)
    else:
        now=time.monotonic()
        for name,retry in list(_failed.items()):
            if now>=retry:
                _refresh(name)
                break  # 每次至多重试一个库，避免故障堆积拖住其他账号。


def warm():
    scope=_scope()
    with _lock:
        _ensure(scope)


def watch(c):
    """store.db 提交成功后才发布。SQLite 授权回调只识别表名，不接收 SQL 参数。"""
    changed=False
    name=store.space.get()

    def authorize(op,table,column,database,source):
        nonlocal changed
        if op in _writes and table in _tables and database=='main':
            changed=True
        return sqlite3.SQLITE_OK

    def committed():
        if changed:
            scope=_scope()
            with _lock:
                if _site==scope:
                    _refresh(_site[2] if name=='admin' else name)

    c.set_authorizer(authorize)
    return committed


def _result(names):
    if len(names)==1 and _failed.keys().isdisjoint(names):
        _counts['hits']+=1
        return tuple(names)
    _counts['misses']+=1
    return ()


def candidates(kind,digest):
    scope=_scope()
    with _lock:
        _ensure(scope)
        return _result(_owners.get((kind,digest),set()))


def signed_candidates(kind,message,mac):
    # Shiye1 未携带设备标识。只在内存中匹配本线路的签名，再由账号库重验和防重放。
    scope=_scope()
    with _lock:
        _ensure(scope)
        pool=[key for route,key in _owners if route==kind]
    matches=[key for key in pool if hmac.compare_digest(
        hmac.digest(bytes.fromhex(key),message,'sha256').hex(),mac)]
    with _lock:
        if len(matches)!=1 or _site!=scope:
            return _result(set())
        return _result(_owners.get((kind,matches[0]),set()))


def stats():
    """只返回计数，禁止暴露账号、路径、授权标识、密钥和摘要。"""
    with _lock:
        return dict(ready=int(_site is not None),accounts=len(_keys),failed_accounts=len(_failed),
                    entries=len(_owners),conflicts=sum(len(v)>1 for v in _owners.values()),
                    **{k:_counts[k] for k in ('rebuilds','refreshes','hits','misses','errors')})
