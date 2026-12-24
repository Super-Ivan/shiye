"""独立于内容库的恢复凭据。只存随机标识、主身份摘要、注销时间及成套清单摘要。"""
from contextlib import closing, contextmanager
from functools import lru_cache
import hashlib
import os
import secrets
import sqlite3
import tempfile
from pathlib import Path

import store


def location():
    return (store.account_root() or store.DATA)/'recovery'/'guard.sqlite'


def _primary(site):
    return hashlib.sha256((site+':'+store.primary_user()).encode()).hexdigest()


@contextmanager
def ledger(path=None, *, write=False, create=False):
    path=location() if path is None else Path(path)
    if path.is_symlink() or path.parent.is_symlink():
        raise ValueError('invalid recovery guard path')
    if create:
        path.parent.mkdir(mode=0o700,exist_ok=True)
        try:
            os.close(os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600))
        except FileExistsError:
            pass
    if not path.is_file():
        raise ValueError('missing recovery guard; verify latest independent copy')
    mode='rw' if write else 'ro'
    with closing(sqlite3.connect(path.resolve().as_uri()+'?mode='+mode,uri=True,timeout=10)) as g:
        g.execute('PRAGMA trusted_schema=OFF')
        g.execute('BEGIN IMMEDIATE' if write else 'BEGIN')
        if create and not g.execute('SELECT 1 FROM sqlite_master').fetchone():
            g.execute('CREATE TABLE instance(site TEXT PRIMARY KEY,owner TEXT NOT NULL)')
            site=secrets.token_hex(16)
            g.execute('INSERT INTO instance VALUES(?,?)',(site,_primary(site)))
            g.execute("""CREATE TABLE identities(uid TEXT PRIMARY KEY,
                       requested INTEGER NOT NULL,deadline INTEGER NOT NULL,purged INTEGER NOT NULL)""")
            g.execute('CREATE TABLE bundles(digest TEXT PRIMARY KEY,created INTEGER NOT NULL)')
        (site,owner),=g.execute('SELECT site,owner FROM instance')
        if owner!=_primary(site):
            raise ValueError('recovery primary identity mismatch')
        yield g,site
        g.commit()


def identity(c):
    if not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='recovery_identity'").fetchone():
        return None
    row,=c.execute('SELECT site,uid FROM recovery_identity')
    return tuple(row)


def decision(c,g,site):
    key=identity(c)
    if not key or key[0]!=site:
        raise ValueError('recovery site mismatch')
    row=g.execute('SELECT requested,deadline,purged FROM identities WHERE uid=?',(key[1],)).fetchone()
    if row is None:
        raise ValueError('missing recovery record')
    return row


def register(c, state=None):
    """在内容库写事务中调用，先持久化限制。旧版注销信息首次备份时补入。"""
    key=identity(c)
    with ledger(write=True,create=not key) as (g,site):
        if not key:
            key=(site,secrets.token_hex(16))
            c.execute('CREATE TABLE recovery_identity(site TEXT NOT NULL,uid TEXT PRIMARY KEY)')
            c.execute('INSERT INTO recovery_identity VALUES(?,?)',key)
            g.execute('INSERT INTO identities VALUES(?,0,0,0)',(key[1],))
        previous=decision(c,g,site)
        if state:
            row=state['requested'],state['deadline'],state['purged']
            if (previous[0] and previous[:2]!=row[:2]) or (previous[2] and not row[2]):
                raise ValueError('conflicting recovery closure')
            g.execute('UPDATE identities SET requested=?,deadline=?,purged=? WHERE uid=?',(*row,key[1]))
        elif previous[0]:
            raise ValueError('unresolved recovery closure')
        return key


def check_open(c):
    if identity(c):
        with ledger() as (g,site):
            if decision(c,g,site)[0]:
                raise ValueError('closed recovery identity')


@lru_cache(maxsize=4)
def _open_identities(path,primary,version):
    # 台账为 DELETE 日志模式。每次修改或替换后重读，普通请求只查文件属性。
    with ledger(path) as (g,site):
        return site,frozenset(uid for uid, in g.execute('SELECT uid FROM identities WHERE requested=0'))


def allowed(c):
    key=identity(c)
    if not key:  # 兼容首次成套备份前的旧库。
        return True
    path=location()
    if path.is_symlink() or path.parent.is_symlink() or not path.is_file():
        return False
    st=path.stat()
    version=(st.st_dev,st.st_ino,st.st_mtime_ns,st.st_ctime_ns,st.st_size)
    site,opened=_open_identities(path,store.primary_user(),version)
    return key[0]==site and key[1] in opened


def cancel(key,state):
    # 持有成员库写锁，台账失败时回滚成员变更，允许重新核验。并发出现不同决定时不得覆盖。
    with ledger(write=True) as (g,site):
        if site!=key[0] or not g.execute("""UPDATE identities SET requested=0,deadline=0
                  WHERE uid=? AND requested=? AND deadline=? AND purged=0""",
                  (key[1],state['requested'],state['deadline'])).rowcount:
            raise ValueError('recovery closure changed')


def export(dest):
    """SQLite 在线备份，不复制在用日志，不覆盖已有导出。"""
    with tempfile.TemporaryDirectory(dir=dest.parent) as work:
        path=Path(work)/'guard.sqlite'
        with ledger() as (g,_), closing(sqlite3.connect(path)) as target:
            g.backup(target)
            if target.execute('PRAGMA integrity_check').fetchall()!=[('ok',)]:
                raise ValueError('invalid recovery guard')
        path.chmod(0o600)
        os.link(path,dest)
    return dest.name
