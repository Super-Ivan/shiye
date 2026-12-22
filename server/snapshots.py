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
                path=folder/(name+'.sqlite')
                snapshot(path)
                manifest[name]=checksum(path)
        (folder/'manifest.json').write_text(json.dumps(manifest),encoding='utf8')
        folder.rename(dest)
    return dest.name


def prepare(bundle,dest):
    """恢复到全新隔离目录；不在运行中的库上原地执行。"""
    manifest=json.loads((bundle/'manifest.json').read_text(encoding='utf8'))
    if not isinstance(manifest,dict) or 'admin' not in manifest or dest.exists():
        raise ValueError('invalid manifest or destination')
    with tempfile.TemporaryDirectory(dir=dest.parent) as work:
        root=Path(work)/'stage'
        for label in ('data','accounts'):
            (root/label).mkdir(parents=True,mode=0o700)
        for name,digest in manifest.items():
            if name!='admin' and not store.member_name(name):
                raise ValueError('invalid account')
            path=bundle/(name+'.sqlite')
            if path.is_symlink() or digest!=checksum(path):
                raise ValueError('snapshot mismatch')
            target=root/'data/hub.sqlite' if name=='admin' else root/'accounts'/path.name
            shutil.copyfile(path,target)
            target.chmod(0o600)
            with closing(sqlite3.connect(target)) as c:
                c.execute('PRAGMA trusted_schema=OFF')
                c.execute('PRAGMA foreign_keys=ON')
                if c.execute('PRAGMA integrity_check').fetchall()!=[('ok',)] or c.execute('PRAGMA foreign_key_check').fetchone():
                    raise ValueError('invalid database')
                if name!='admin':
                    if c.execute('SELECT username FROM profile').fetchall()!=[(name,)]:
                        raise ValueError('account mismatch')
                    # 密码重置并重新启用前，不允许使用旧密码或旧 Cookie。
                    c.execute("UPDATE profile SET enabled=0,password=''")
                elif c.execute("SELECT 1 FROM sqlite_master WHERE name='profile'").fetchone():
                    raise ValueError('unexpected member database')
                import agent_grants
                agent_grants.revoke_all(c)
                c.execute('DELETE FROM devices')
                c.execute('DELETE FROM pairing')
                c.commit()
        root.rename(dest)
    return len(manifest)

