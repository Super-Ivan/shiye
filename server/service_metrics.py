"""站点管理员只读汇总。固定大小窗口，绝不保留路径、账号、请求体或凭据。"""
from collections import deque
from math import ceil
import shutil
import sqlite3
from threading import Lock
from time import monotonic

from flask import g, request

import identity_index
import snapshots
import store

_window=deque(maxlen=512)
_lock=Lock()


def begin():
    if request.path.startswith(('/api/v1/','/inbox/')):
        g.started=monotonic()


def finish(response):
    if 'started' in g:
        with _lock:
            _window.append((round(1000*(monotonic()-g.started)),response.status_code))
    return response


def summary():
    with _lock:
        sample=list(_window)
    times=sorted(ms for ms,_ in sample)
    last=0
    try:
        for path in snapshots.BACKUPS.glob('household-*/manifest.json'):
            if path.parent.name[10:].isdigit():
                last=max(last,int(path.parent.name[10:]))
    except OSError:
        pass
    volume=shutil.disk_usage(store.DATA)
    return dict(index=identity_index.stats(),sqlite=sqlite3.sqlite_version,
                samples=len(sample),p95_ms=times[ceil(.95*len(times))-1] if times else 0,
                failures=sum(code>=500 for _,code in sample),limited=sum(code==429 for _,code in sample),
                free_percent=round(100*volume.free/max(1,volume.total),1),last_bundle=last)
