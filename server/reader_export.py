"""从明确授权的公开订阅生成有时效的阅读副本，独立于只读站点。"""
import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import tempfile
import time
from urllib.parse import urlsplit


def export(database,allowed,destination,*,ttl=900):
    if not 1<=ttl<=900 or destination.is_symlink() or destination.resolve()==database.resolve():
        raise ValueError('invalid destination or lifetime')
    if not isinstance(allowed,dict) or not allowed or len(allowed)>50:
        raise ValueError('explicit source policy required')
    with closing(sqlite3.connect(database.resolve().as_uri()+'?mode=ro',uri=True)) as db:
        db.row_factory=sqlite3.Row
        db.execute('PRAGMA query_only=ON')
        db.execute('BEGIN')
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='public_refs'").fetchone():
            raise ValueError('use an expanded snapshot for export')
        ids=[]
        for sid,expected in allowed.items():
            if not isinstance(sid,str) or not sid.isascii() or not sid.isdigit() or sid.startswith('0') or not isinstance(expected,str):
                raise ValueError('invalid mapping')
            row=db.execute("""SELECT s.url,s.category,s.enabled,o.original FROM sources s
                LEFT JOIN source_options o ON o.id=s.id WHERE s.id=?""",(int(sid),)).fetchone()
            if (not row or row['category']!='subscription' or row['url']!=expected or row['original']
                or not expected.startswith(('https://','route:'))):
                raise ValueError('source not eligible')
            if row['enabled']:
                ids.append(int(sid))
        marks=','.join('?' for _ in ids)
        rows=db.execute("""SELECT i.id,i.title,i.body,i.url,i.published,i.revision,s.name AS source_name
               FROM items i JOIN sources s ON s.id=i.source WHERE i.active=1 AND s.enabled=1
               AND i.source IN ("""+marks+") ORDER BY i.published DESC,i.seq DESC LIMIT 100",ids)
        items=[]
        for row in rows:
            item=dict(row)
            u=urlsplit(item['url'] or '')
            if u.scheme!='https' or not u.hostname or u.username is not None or u.query or u.fragment:
                item['url']=''
            items.append(item)
    content=json.dumps(dict(version=1,expires=int(time.time())+ttl,items=items),ensure_ascii=False).encode()
    if len(content)>12*1024*1024:
        raise ValueError('snapshot too large')
    with tempfile.TemporaryDirectory(dir=destination.parent) as tmp:
        path=Path(tmp)/'reader.json'
        path.write_bytes(content)
        path.chmod(0o600)
        os.replace(path,destination)
    return len(items)


def unique(pairs):
    result=dict(pairs)
    if len(result)!=len(pairs):
        raise ValueError('duplicate source id')
    return result


def refresh(database,policy,directory,ttl=120):
    # 自动模式仅操作独立导出目录下的约定文件。错误时立即撤下旧副本。
    destination=directory/'reader.json'
    if directory.is_symlink() or destination.is_symlink() or any(
            path.resolve().parent==directory.resolve() for path in (database,policy)):
        raise ValueError('dedicated output directory required')
    try:
        if policy.is_symlink() or policy.stat().st_size>131072:
            raise ValueError('unsafe policy file')
        raw=policy.read_bytes()
        allowed=json.loads(raw,object_pairs_hook=unique)
        with tempfile.TemporaryDirectory(dir=directory) as stage:
            candidate=Path(stage)/'reader.json'
            count=export(database,allowed,candidate,ttl=ttl)
            if policy.is_symlink() or raw!=policy.read_bytes():
                raise ValueError('policy changed')
            os.replace(candidate,destination)
        return count
    except Exception:
        destination.unlink(missing_ok=True)
        raise


def watch(database,policy,directory,interval):
    if not 5<=interval<=60:
        raise ValueError('invalid refresh interval')
    last=None
    while True:
        try:
            count=refresh(database,policy,directory,min(120,interval*3))
            status=('ready',count)
        except (OSError,ValueError,OverflowError,sqlite3.Error,RecursionError):
            status=('unavailable',0)
        if status!=last:
            print(*status,flush=True)
            last=status
        time.sleep(interval)


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('database',type=Path)
    p.add_argument('policy',type=Path)
    p.add_argument('destination',type=Path)
    p.add_argument('--watch',type=int,metavar='SECONDS',help='每 5～60 秒重读授权并更新，使用专用导出目录')
    args=p.parse_args()
    if args.destination.name!='reader.json' or args.destination.resolve() in (args.database.resolve(),args.policy.resolve()):
        raise SystemExit('expected dedicated reader.json')
    os.umask(0o077)
    if args.watch is not None:
        watch(args.database,args.policy,args.destination.parent,args.watch)
    else:
        print(refresh(args.database,args.policy,args.destination.parent,ttl=900))

