"""X 公开来源沿用原 route 身份。偏好仅保存在本阅读空间。"""
import http.client
import re
import time
from urllib.parse import urlsplit

import feeds
import fxembed

DEFAULT = (False, False)
FIELDS = ('include_replies','include_reposts')
_PREFIX, _PATTERN = feeds.CHANNELS['x']


def handle(url):
    if url.startswith(_PREFIX) and re.fullmatch(_PATTERN, url[len(_PREFIX):]):
        return url[len(_PREFIX):].lower()
    return ''


def options(data, kind, previous=DEFAULT):
    values = tuple(data.get(key, prior) for key,prior in zip(FIELDS,previous))
    if any(type(v) is not bool for v in values) or (kind!='x' and any(k in data for k in FIELDS)):
        raise ValueError('invalid_input')
    return values if kind=='x' else DEFAULT


def preferences(c):
    if not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='x_preferences'").fetchone():
        return {}
    return {sid:(bool(replies),bool(reposts)) for sid,replies,reposts in
            c.execute('SELECT id,replies,reposts FROM x_preferences')}


def partial_ids(c):
    if not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='x_preferences'").fetchone():
        return set()
    return {sid for sid, in c.execute('SELECT id FROM x_preferences WHERE partial=1')}


def mark_partial(c,sid,rows):
    if sid in preferences(c):
        c.execute('UPDATE x_preferences SET partial=? WHERE id=?',(int(bool(getattr(rows,'partial',False))),sid))


def save(c, sid, flags):
    if flags==DEFAULT:
        if sid in preferences(c):
            c.execute('DELETE FROM x_preferences WHERE id=?',(sid,))
        return
    c.execute("""CREATE TABLE IF NOT EXISTS x_preferences(
        id INTEGER PRIMARY KEY REFERENCES sources(id) ON DELETE CASCADE,
        replies INTEGER NOT NULL CHECK(replies IN (0,1)), reposts INTEGER NOT NULL CHECK(reposts IN (0,1)),
        partial INTEGER NOT NULL DEFAULT 0 CHECK(partial IN (0,1)))""")
    c.execute("""INSERT INTO x_preferences(id,replies,reposts) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET
                 replies=excluded.replies,reposts=excluded.reposts,partial=0""",(sid,*flags))


def post(url):
    try:
        p=urlsplit(url)
    except ValueError:
        return None
    if p.scheme!='https' or p.netloc.lower() not in ('x.com','twitter.com','www.x.com','www.twitter.com',
                                                     'mobile.twitter.com','mobile.x.com'):
        return None
    m=re.fullmatch(r'/([A-Za-z0-9_]{1,15})/status/([1-9][0-9]{0,19})/?',p.path)
    return (m[1].lower(),m[2]) if m else None


def existing(c,sid,namespace,rows):
    """对照同一来源旧版链接，保留原主键及其状态，不进行全库重写。"""
    wanted={p[1] for r in rows if (p:=post(r['url']))}
    if not wanted:
        return rows
    found={}
    for native,url in c.execute('SELECT native_id,url FROM items WHERE source=? ORDER BY seq',(sid,)):
        if not native or not native.startswith(namespace) or (not namespace and re.match(r'^[a-f0-9]{64}/',native)):
            continue
        value=post(url) or post(native[len(namespace):])
        if value and value[1] in wanted:
            found.setdefault(value[1],native[len(namespace):])
    result=[]
    for row in rows:
        value=post(row['url'])
        if value and value[1] in found:
            row=dict(row,native_id=found[value[1]])
        result.append(row)
    return result


class Empty(ValueError):
    def __init__(self,name):
        super().__init__('empty_feed')
        self.name=name


class GuestRows(list):
    path='guest'


def read(url, flags, timeout):
    username=handle(url)
    if not username:
        raise ValueError('invalid_identifier')
    deadline=time.monotonic()+timeout
    try:
        name,rows=fxembed.fetch(username,replies=flags[0],reposts=flags[1],timeout=max(1,timeout-2))
        return 'FxEmbed',rows,name
    except (fxembed.NoUpdates,fxembed.RouteLimited):
        raise
    except fxembed.FilteredEmpty as exc:
        raise Empty(exc.name) from None
    except (OSError,http.client.HTTPException,ValueError) as exc:
        if str(exc) in ('http_401','http_403','http_429','not_public','invalid_identifier'):
            raise
    remaining=deadline-time.monotonic()
    if remaining<=0:
        raise TimeoutError()
    # 仅使用无参数的访客路由。它只提供公开原创子集，不以额外身份请求转发或回复。
    import source_preview
    data=feeds.download(url,redirects=0,timeout=min(timeout,max(0.01,remaining)))
    name=source_preview._feed_name('x',data)
    try:
        fallback=feeds.parse(data,url)
    except ValueError as exc:
        if str(exc)=='empty_feed':
            raise Empty(name) from None
        raise
    unique={}
    for row in fallback:
        value=post(row['url'])
        if not value or value[0]!=username:
            continue
        canonical=f'https://x.com/{username}/status/{value[1]}'
        unique.setdefault(value[1],dict(row,native_id=canonical,url=canonical,guest=True))
    if not unique:
        raise Empty(name)
    rows=GuestRows(unique.values())
    rows.partial=any(flags)
    return 'RSSHub',rows,name
