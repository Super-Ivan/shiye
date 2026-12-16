"""使用 SQLite 在线备份生成独立快照，仅自动槽位循环覆盖。"""
import os
import sqlite3
import tempfile
from contextlib import closing
from datetime import datetime, timezone, timedelta
from pathlib import Path
from store import db, now

ZONE = timezone(timedelta(hours=8))
BACKUPS = Path('/backups')


def snapshot(dest):
    with tempfile.TemporaryDirectory(dir=dest.parent) as folder:
        tmp = Path(folder) / 'snapshot.sqlite'
        with db() as current, closing(sqlite3.connect(tmp)) as target:
            current.backup(target)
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
    slot=BACKUPS / f'auto-{day.isoweekday()}.sqlite'
    if slot.exists() and datetime.fromtimestamp(slot.stat().st_mtime,ZONE).date()==day:
        return None
    return snapshot(slot)

