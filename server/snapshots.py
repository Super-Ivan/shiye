"""使用 SQLite 在线备份生成独立快照，仅自动槽位循环覆盖。"""
import os
import hashlib
import json
import shutil
import sqlite3
import tempfile
from contextlib import closing
from datetime import datetime, timezone, timedelta
from pathlib import Path
from store import db, now
import store
import lifecycle
import recovery_guard

ZONE = timezone(timedelta(hours=8))
BACKUPS = Path('/backups')


def snapshot(dest):
    with tempfile.TemporaryDirectory(dir=dest.parent) as folder:
        tmp = Path(folder) / 'snapshot.sqlite'
        with db() as current, closing(sqlite3.connect(tmp)) as target:
            current.backup(target)
            # 独立快照不依赖在线公共对象库。
            import public_content
            with target:
                public_content.expand(target)
            if target.execute('PRAGMA integrity_check').fetchall() != [('ok',)]:
                raise RuntimeError('integrity')
            if target.execute('PRAGMA foreign_key_check').fetchone():
                raise RuntimeError('foreign_key')
            target.execute('PRAGMA journal_mode=DELETE')
        tmp.chmod(0o600)
        os.replace(tmp,dest)
    return dest.name


def daily():
    stamp=now()
    day=datetime.fromtimestamp(stamp,ZONE).date()
    folder=BACKUPS
    if store.space.get()!='admin':
        folder=BACKUPS/'members'/store.space.get()
        folder.mkdir(mode=0o700,parents=True,exist_ok=True)
    slot=folder / f'auto-{day.isoweekday()}.sqlite'
    if slot.exists() and datetime.fromtimestamp(slot.stat().st_mtime,ZONE).date()==day:
        return None
    return snapshot(slot)


def checksum(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()


def household():
    """逐库生成自洽的快照。清单一并发布，不包含浏览器会话或家庭管理密码。"""
    import accounts
    stamp=now()
    dest=BACKUPS/f'household-{stamp}'
    with tempfile.TemporaryDirectory(dir=BACKUPS) as work:
        folder=Path(work)/'bundle'
        folder.mkdir(mode=0o700)
        manifest={}
        for name in accounts.names(active_only=False):
            with store.use(name):
                with db(True) as c:
                    recovery_guard.register(c,lifecycle.status(c))
                path=folder/(name+'.sqlite')
                snapshot(path)
                manifest[name]=checksum(path)
        (folder/'manifest.json').write_text(json.dumps(manifest),encoding='utf8')
        with recovery_guard.ledger(write=True) as (g,_):
            g.execute('INSERT OR IGNORE INTO bundles VALUES(?,?)',(checksum(folder/'manifest.json'),stamp))
        folder.rename(dest)
    return dest.name


def _manifest(bundle):
    raw=(bundle/'manifest.json').read_bytes()
    manifest=json.loads(raw)
    if not isinstance(manifest,dict) or 'admin' not in manifest:
        raise ValueError('invalid manifest')
    for name in manifest:
        if name!='admin' and (not store.member_name(name) or name==store.primary_user()):
            raise ValueError('invalid account')
    return manifest,hashlib.sha256(raw).hexdigest()


def _verify(c,name):
    c.execute('PRAGMA trusted_schema=OFF')
    c.execute('PRAGMA foreign_keys=ON')
    if c.execute('PRAGMA integrity_check').fetchall()!=[('ok',)] or c.execute('PRAGMA foreign_key_check').fetchone():
        raise ValueError('invalid database')
    if name!='admin':
        if c.execute('SELECT username FROM profile').fetchall()!=[(name,)]:
            raise ValueError('account mismatch')
    elif c.execute("SELECT 1 FROM sqlite_master WHERE name='profile'").fetchone():
        raise ValueError('unexpected member database')


def inspect_legacy(bundle):
    """旧版只核对文件完整性和库类型，无站点与注销证据，不能用于启用账号。"""
    manifest,_=_manifest(bundle)
    for name,digest in manifest.items():
        path=bundle/(name+'.sqlite')
        if path.is_symlink() or digest!=checksum(path):
            raise ValueError('snapshot mismatch')
        with closing(sqlite3.connect(path.resolve().as_uri()+'?mode=ro&immutable=1',uri=True)) as c:
            _verify(c,name)
    return len(manifest)


def _replay(c,row):
    requested,deadline,purged=row
    c.execute("UPDATE profile SET enabled=0,password=''")
    if not requested:
        # 快照之后已核验撤销的注销，不得在恢复后触发过期自动清理。
        state=lifecycle.status(c)
        if state:
            if state['purged']:
                raise ValueError('conflicting recovery decision')
            c.execute('DELETE FROM account_closure')
        return
    lifecycle.closure_schema(c)
    if purged or deadline<=now():
        purged=purged or now()
        lifecycle.erase_content(c)
    c.execute('INSERT OR REPLACE INTO account_closure VALUES(1,?,?,?)',(requested,deadline,purged))


def prepare(bundle,dest,*,guard=None,expected_guard_sha256=None,expected_manifest_sha256=None):
    """恢复到全新隔离目录。只能使用本站最新独立台账，不能用快照时的历史副本替代。"""
    if dest.exists():
        raise ValueError('invalid destination')
    if expected_manifest_sha256 is not None:
        listing=bundle/'manifest.json'
        if listing.is_symlink() or not listing.is_file():
            raise ValueError('invalid manifest path')
    manifest,digest=_manifest(bundle)
    if expected_manifest_sha256 is not None:
        if digest!=expected_manifest_sha256:
            raise ValueError('independent manifest digest mismatch')
        if {p.name for p in bundle.iterdir()}!={'manifest.json',*(n+'.sqlite' for n in manifest)}:
            raise ValueError('unexpected bundle contents')
    if guard is not None:
        # 丢失本站在线台账时，必须另有来自最新可信记录的摘要，不能自行相信同批旧副本。
        if not recovery_guard.location().is_file() and not expected_guard_sha256:
            raise ValueError('latest independent guard digest required')
        if expected_guard_sha256 is not None and checksum(guard)!=expected_guard_sha256:
            raise ValueError('independent guard digest mismatch')
        if any(Path(str(guard)+suffix).exists() for suffix in ('-wal','-journal','-shm')):
            raise ValueError('expected standalone recovery guard')
    with recovery_guard.ledger(guard) as (g,site), tempfile.TemporaryDirectory(dir=dest.parent) as work:
        local=recovery_guard.location()
        if guard is not None and local.is_file() and not local.samefile(guard):
            with recovery_guard.ledger() as (current,expected_site):
                if site!=expected_site or set(g.execute('SELECT * FROM identities'))!=set(current.execute('SELECT * FROM identities')):
                    raise ValueError('independent guard does not match current site')
        if not g.execute('SELECT 1 FROM bundles WHERE digest=?',(digest,)).fetchone():
            raise ValueError('legacy snapshot, wrong site or stale guard; inspect only')
        root=Path(work)/'stage'
        for label in ('data','accounts'):
            (root/label).mkdir(parents=True,mode=0o700)
        seen=set()
        for name,expected in manifest.items():
            path=bundle/(name+'.sqlite')
            if path.is_symlink() or not path.is_file():
                raise ValueError('invalid snapshot path')
            target=root/'data/hub.sqlite' if name=='admin' else root/'accounts'/path.name
            shutil.copyfile(path,target)
            target.chmod(0o600)
            if checksum(target)!=expected:
                raise ValueError('snapshot mismatch')
            with closing(sqlite3.connect(target)) as c:
                _verify(c,name)
                c.execute('PRAGMA secure_delete=ON')
                row=recovery_guard.decision(c,g,site)
                key=recovery_guard.identity(c)
                if key in seen:
                    raise ValueError('duplicate recovery identity')
                seen.add(key)
                if name!='admin':
                    _replay(c,row)
                import agent_grants
                agent_grants.revoke_all(c)
                c.execute('DELETE FROM devices')
                c.execute('DELETE FROM pairing')
                c.commit()
                if name!='admin' and (lifecycle.status(c) or {}).get('purged'):
                    c.execute('VACUUM')
                _verify(c,name)
        root.rename(dest)
    return len(manifest)
