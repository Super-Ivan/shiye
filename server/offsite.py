"""异机交接。只发布已撤权的独立库，最新摘要必须经另一可信渠道保存和提供。"""
from contextlib import closing, contextmanager
import json
from pathlib import Path
import re
import secrets
import shutil
import sqlite3
import tempfile

import accounts
import agent_grants
import lifecycle
import recovery_guard
import snapshots
import store


def _state(g,site):
    return site, set(g.execute('SELECT uid,requested,deadline,purged FROM identities'))


@contextmanager
def _current(expected, *, allow_empty=False):
    # 只在发布时短暂持有在线台账读事务，期间不获取成员库锁。
    path=recovery_guard.location()
    if allow_empty and not path.exists() and not path.is_symlink():
        if (store.DATA/'hub.sqlite').exists() or accounts.members():
            raise ValueError('missing current site guard')
        yield
        return
    with recovery_guard.ledger() as (g,site):
        if _state(g,site)!=expected:
            raise ValueError('recovery decisions changed; refresh export')
        yield


def _sanitize(path,name,g,site):
    with closing(sqlite3.connect(path)) as c:
        snapshots._verify(c,name)
        c.execute('PRAGMA secure_delete=ON')
        row=recovery_guard.decision(c,g,site)
        tables={t for t, in c.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        agent_grants.revoke_all(c)
        for table in ('devices','pairing','inbox_nonces','inbox_allowed','unread_undo'):
            if table in tables:
                c.execute('DELETE FROM '+table)
        if name!='admin':
            snapshots._replay(c,row)
        elif any(row):
            raise ValueError('invalid primary decision')
        c.commit()
        c.execute('VACUUM')
        snapshots._verify(c,name)
        return recovery_guard.identity(c)


def export():
    if not (store.DATA/'hub.sqlite').is_file():
        raise ValueError('missing primary database')
    stamp=store.now()
    dest=snapshots.BACKUPS/f'offsite-{stamp}-{secrets.token_hex(6)}'
    with tempfile.TemporaryDirectory(dir=snapshots.BACKUPS) as work:
        root=Path(work)/'export'
        root.mkdir(mode=0o700)
        bundle=root/'bundle'
        bundle.mkdir(mode=0o700)
        names=list(accounts.names(active_only=False))
        for name in names:
            with store.use(name):
                with store.db(True) as c:
                    recovery_guard.register(c,lifecycle.status(c))
                snapshots.snapshot(bundle/(name+'.sqlite'))
        guard=root/'guard.sqlite'
        recovery_guard.export(guard)
        manifest={}
        seen=set()
        with recovery_guard.ledger(guard,write=True) as (g,site):
            state=_state(g,site)
            for name in names:
                path=bundle/(name+'.sqlite')
                key=_sanitize(path,name,g,site)
                if key in seen:
                    raise ValueError('duplicate recovery identity')
                seen.add(key)
                manifest[name]=snapshots.checksum(path)
            listing=bundle/'manifest.json'
            listing.write_text(json.dumps(manifest),encoding='utf8')
            listing.chmod(0o600)
            digest=snapshots.checksum(listing)
            g.execute('INSERT OR IGNORE INTO bundles VALUES(?,?)',(digest,stamp))
        guard_digest=snapshots.checksum(guard)
        with recovery_guard.ledger(write=True) as (g,site):
            if _state(g,site)!=state:
                raise ValueError('recovery decisions changed; refresh export')
            g.execute('INSERT OR IGNORE INTO bundles VALUES(?,?)',(digest,stamp))
        with _current(state):
            if list(accounts.names(active_only=False))!=names or dest.exists():
                raise ValueError('account list changed or destination occupied')
            root.rename(dest)
    return dict(name=dest.name,count=len(names),guard_sha256=guard_digest,manifest_sha256=digest)


def prepare(name,guard_sha256,manifest_sha256):
    if not re.fullmatch(r'offsite-[0-9]+-[a-f0-9]{12}',name):
        raise ValueError('invalid offsite name')
    if not all(re.fullmatch('[a-f0-9]{64}',v) for v in (guard_sha256,manifest_sha256)):
        raise ValueError('latest independent digests required')
    source=snapshots.BACKUPS/name
    dest=snapshots.BACKUPS/('staged-'+name)
    bundle=source/'bundle'
    guard=source/'guard.sqlite'
    if (dest.exists() or dest.is_symlink() or source.is_symlink() or bundle.is_symlink()
            or {p.name for p in source.iterdir()}!={'bundle','guard.sqlite'}
            or guard.is_symlink() or not guard.is_file()):
        raise ValueError('invalid offsite directory')
    with tempfile.TemporaryDirectory(dir=snapshots.BACKUPS) as work:
        # 只在私有副本上打开 SQLite。外部输入在摘要核验后被替换也不会被重新打开。
        copy=Path(work)/'guard.sqlite'
        shutil.copyfile(guard,copy)
        copy.chmod(0o600)
        if snapshots.checksum(copy)!=guard_sha256:
            raise ValueError('independent guard digest mismatch')
        with recovery_guard.ledger(copy) as (g,site):
            state=_state(g,site)
            if g.execute('PRAGMA integrity_check').fetchall()!=[('ok',)]:
                raise ValueError('invalid recovery guard')
        root=Path(work)/'stage'
        count=snapshots.prepare(bundle,root,guard=copy,expected_guard_sha256=guard_sha256,
                                expected_manifest_sha256=manifest_sha256)
        account_root=store.account_root()
        if count>1 and not account_root:
            raise ValueError('multiple databases require HUB_ACCOUNTS_DIR')
        folder=root/('accounts' if account_root else 'data')/'recovery'
        folder.mkdir(mode=0o700)
        copy.rename(folder/'guard.sqlite')
        with _current(state,allow_empty=True):
            if dest.exists() or dest.is_symlink():
                raise ValueError('destination occupied')
            root.rename(dest)
    return dict(name=dest.name,count=count,guard_sha256=guard_sha256,manifest_sha256=manifest_sha256)
