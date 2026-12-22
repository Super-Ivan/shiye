"""同一 Hub 的公开订阅快照。部署为单 worker，短码不落盘，重启即撤销。"""
from dataclasses import dataclass
import json
import re
import secrets
import sqlite3
import threading
from urllib.parse import urlsplit

from flask import g
import accounts
import feeds
import mobile_access
import quota
import store
import throttle


@dataclass(frozen=True)
class Share:
    owner: str
    device: str
    remote_grant: str
    expires: int
    entries: tuple


_active = {}
_guard = threading.Lock()
_builtin_rss = {url for _, url, _ in feeds.DEFAULTS if url.startswith('https://') and '?' not in url}
_platforms = {'x': 'X', 'telegram': 'Telegram', 'youtube': 'YouTube',
              'bili_video': 'B站', 'weibo': '微博'}
_rss = re.compile(r'https://((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,24})'
                  r'/(?:rss/?|feed/?|(?:rss|atom|index|feed)\.xml|index\.rss)?')


def _public(url):
    # 仅按完整的受控标识重建地址。不能靠删掉查询串把私人 RSS 变成公开来源。
    for kind in _platforms:
        prefix, pattern = feeds.CHANNELS[kind]
        if url.startswith(prefix) and re.fullmatch(pattern, url[len(prefix):]):
            return kind, feeds.subscription(kind, url[len(prefix):])
    if url in _builtin_rss:
        return 'rss', url
    match = _rss.fullmatch(url)
    if match and len(match[1]) <= 253 and match[1].split('.')[-1] not in (
            'local', 'localhost', 'internal', 'lan', 'home', 'arpa', 'onion'):
        return 'rss', url


def _catalog(c, labels=None):
    entries = {}
    skipped = 0
    for row in c.execute("""SELECT s.id,s.url,coalesce(o.label,'') label FROM sources s
            LEFT JOIN source_options o ON s.id=o.id WHERE s.category='subscription' AND s.enabled=1
            AND coalesce(o.archived,0)=0 AND coalesce(o.original,'')='' ORDER BY s.id"""):
        if labels is not None and row['label'] not in labels:
            continue
        item = _public(row['url'])
        if item:
            entries[item] = row['id']
        else:
            skipped += 1
    return tuple((sid, kind, url) for (kind, url), sid in entries.items()), skipped


def _view(entries):
    links = [feeds.platform_url(url) or url for _, _, url in entries]
    return dict(links=links, revision=feeds.digest(json.dumps(links)))


def _revoke(owner):
    for key, share in list(_active.items()):
        if share.owner == owner or share.expires <= store.now():
            del _active[key]


def _send(db, data, owner):
    labels = data.get('labels')
    if labels is not None and (not isinstance(labels, list) or not 1 <= len(labels) <= 101
                               or any(not isinstance(s, str) or len(s) > 30 for s in labels)):
        raise ValueError()
    with db() as c:
        entries, skipped = _catalog(c, labels)
        result = _view(entries)
        if data['action'] == 'inspect':
            return dict(result, skipped=skipped)
        if not entries or data.get('revision') != result['revision']:
            return {'error': 'stale'}, 412
        code = secrets.token_urlsafe(24)
        grant = ''
        if 'personal' in g:
            grant = c.execute('SELECT salt FROM mobile_grants WHERE device=?', (g.key,)).fetchone()[0]
        with _guard:
            _revoke(owner)
            _active[feeds.digest(code)] = Share(owner, g.key, grant, store.now() + 1800, entries)
        return dict(code=code)


def _valid(share):
    if not share or share.expires <= store.now():
        return False
    try:
        with store.use(share.owner), store.db() as c:
            if not accounts.enabled(c) or not c.execute(
                    'SELECT 1 FROM devices WHERE key=?', (share.device,)).fetchone():
                return False
            if share.remote_grant:
                row = c.execute('SELECT * FROM mobile_grants WHERE device=? AND salt=? AND expires>?',
                                (share.device, share.remote_grant, store.now())).fetchone()
                if not row or not mobile_access.can_manage(c, share.device, row):
                    return False
            return set(share.entries).issubset(_catalog(c)[0])
    except (sqlite3.Error, ValueError):
        return False


def complete_name(c, sid, url, rows):
    # 只对通过分享导入且从未编辑过的来源应用第一次成功抓取的公开标题。
    if not c.execute("SELECT 1 FROM sqlite_master WHERE name='share_pending'").fetchone():
        return
    if not c.execute('SELECT 1 FROM share_pending WHERE id=?',(sid,)).fetchone():
        return
    c.execute('DELETE FROM share_pending WHERE id=?',(sid,))
    item=_public(url)
    if not item or not rows:
        return
    kind=item[0]
    name=rows[0].get('_public_title','')
    if name:
        prefix=_platforms[kind]+' · ' if kind in _platforms else ''
        display=name if name.startswith(prefix) else prefix+name
        c.execute('''UPDATE sources SET name=? WHERE id=? AND url=? AND id IN
            (SELECT id FROM source_options WHERE version=0 AND archived=0)''',(display[:60],sid,url))


def _receive(db, data):
    invalid = {'error': 'invalid_share'}, 410
    code = data.get('code')
    if not isinstance(code, str) or not re.fullmatch('[A-Za-z0-9_-]{32}', code):
        return invalid
    key = feeds.digest(code)
    with _guard:
        share = _active.get(key)
    if not share:
        return invalid
    writing = data['action'] == 'import'
    with db(writing) as c:
        # 先拿接收库写锁再复验发送方，不在全局锁内等待 SQLite。
        if not _valid(share):
            with _guard:
                _active.pop(key, None)
            return invalid
        with _guard:
            if _active.get(key) is not share or share.expires <= store.now():
                return invalid
        existing = {row[0] for row in c.execute('SELECT url FROM sources')}
        folded = {url.lower() for url in existing}
        fresh = [row for row in share.entries if not (
            row[2].lower() in folded if row[1] in ('telegram', 'x') else row[2] in existing)]
        result = _view(fresh)
        if not writing:
            return dict(result, duplicates=len(share.entries) - len(fresh))
        if data.get('revision') != result['revision']:
            return {'error': 'stale'}, 412
        if len(existing) + len(fresh) > 100:
            return {'error': 'source_limit'}, 409
        c.execute('CREATE TABLE IF NOT EXISTS share_pending(id INTEGER PRIMARY KEY REFERENCES sources(id) ON DELETE CASCADE)')
        for _, kind, url in fresh:
            name = urlsplit(url).hostname if kind == 'rss' else _platforms[kind] + ' · ' + url[len(feeds.CHANNELS[kind][0]):]
            sid = c.execute("""INSERT INTO sources(name,url,category,error,due)
                    VALUES(?,?,'subscription','pending',?)""", (name[:60], url, store.now())).lastrowid
            c.execute('INSERT INTO source_options(id,method) VALUES(?,?)', (sid, kind))
            c.execute('INSERT INTO share_pending VALUES(?)',(sid,))
        quota.check(c)
        # 批量插入期间被撤销、被新码替换或过期，整批撤回。
        with _guard:
            if _active.get(key) is not share or share.expires <= store.now():
                c.rollback()
                return invalid
        return dict(added=len(fresh))


def handle(db, data):
    action = data.get('action')
    owner = store.space.get()
    if 'key' not in g or 'mobile' in g:
        return {'error': 'denied'}, 403
    if action == 'revoke':
        with db(), _guard:
            _revoke(owner)
        return dict(ok=True)
    if not throttle.allow(owner, 'subscription-share', 40):
        return {'error': 'rate_limit'}, 429
    if action in ('inspect', 'create'):
        return _send(db, data, owner)
    if action in ('preview', 'import'):
        return _receive(db, data)
    raise ValueError()
