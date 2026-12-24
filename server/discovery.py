"""人工维护的公开目录。账号数据仅用于在本次列表上标记订阅状态。"""
from collections import deque
import json
import os
import tempfile
from threading import Event, Lock, Thread
from time import monotonic, time
from typing import NamedTuple

import discovery_catalog
import feeds
import fetch_control
import store


def _selection():
    path = store.DATA / 'discovery.json'
    try:
        if path.is_symlink() or (path.exists() and not path.is_file()):
            return []
        with path.open('rb') as file:
            data = file.read(16385)
        if len(data) > 16384:
            return []
        config = json.loads(data.decode('utf-8-sig'))
    except FileNotFoundError:
        return None
    except (OSError, ValueError, RecursionError):
        return []
    if not isinstance(config, dict) or config.keys() != {'ids'}:
        return []
    ids = config['ids']
    if not isinstance(ids, list) or len(ids) > 50 or not all(isinstance(i, str) for i in ids):
        return []
    return ids


def _catalog():
    available = {item['id']: item for item in discovery_catalog.ENTRIES}
    ids = _selection()
    seen = set()
    for key in available if ids is None else ids:
        item = available.get(key)
        if not item or item['kind'] in ('x', 'bili_dynamic'):
            continue
        url = feeds.subscription(item['kind'], item['value'].strip())
        if url in seen:
            continue
        seen.add(url)
        yield item, url
        if len(seen) >= 50:
            return


def settings():
    # 管理页只取公开元数据，未勾选的条目不出现在普通账号接口中。
    entries = [{k: item[k] for k in ('id','name','category','platform')}
               for item in discovery_catalog.ENTRIES]
    ids = [item['id'] for item, _ in _catalog()]
    return dict(entries=entries, ids=ids, revision=feeds.digest(json.dumps([entries,ids])))


def save(data):
    if set(data) != {'ids','revision'} or not isinstance(data['revision'], str):
        raise ValueError()
    current = settings()
    allowed = {item['id'] for item in current['entries']}
    ids = data['ids']
    if not isinstance(ids,list) or len(ids)>50 or any(
            not isinstance(key,str) or key not in allowed for key in ids) or len(set(ids))!=len(ids):
        raise ValueError()
    if current['revision']!=data['revision']:
        return None
    path = store.DATA/'discovery.json'
    tmp = None
    try:
        with tempfile.NamedTemporaryFile('w', dir=store.DATA, encoding='utf-8', delete=False) as f:
            tmp = f.name
            json.dump(dict(ids=ids), f)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
        tmp = None
    finally:
        if tmp:
            os.unlink(tmp)
    return settings()


def entry(id):
    for item, _ in _catalog():
        if item['id'] == id:
            return item
    raise KeyError(id)


def listing(c):
    entries = []
    for item, url in _catalog():
        match = 'url=? COLLATE NOCASE' if item['kind'] == 'telegram' else 'url=?'
        row = c.execute("""SELECT coalesce(o.archived,0),s.id FROM sources s
                           LEFT JOIN source_options o ON s.id=o.id WHERE """ + match, (url,)).fetchone()
        archived = row[0] if row else 2
        entry = dict(item, subscribed=archived != 2, archived=archived == 1)
        if archived != 2:
            entry['source_id'] = row[1]
        entries.append(entry)
    return {'entries': entries}


# 单 worker 内按公开来源合并，限制在途数量，超时后不再另起相同抓取。
_lock = Lock()
_starts = deque()
_running = {}
_cache = {}
_WAIT = 7


class _Preview(NamedTuple):
    retry: float = 0
    expires: float = 0
    checked: int = 0
    status: str = 'unavailable'
    samples: tuple = ()
    sampled: int = 0

    def titles(self, now):
        return self.samples if now < self.expires else ()


def _sample(url):
    # 复用平台并发限制，短时间内订阅同一公开源无需再次向上游下载。
    rows = fetch_control.rows(url, lambda: None, background=True, catalog=True)
    samples = []
    for row in sorted(rows, key=lambda r: r.get('published') or 0, reverse=True):
        title = ' '.join(row['title'].split())[:160]
        if title and title not in samples:
            samples.append(title)
        if len(samples) == 3:
            break
    return tuple(samples)


def _fetch(url, done):
    try:
        samples = _sample(url)
    except Exception:
        # 请求异常可能携带上游数据，不向客户端透传。
        samples = ()
    with _lock:
        now = monotonic()
        if samples:
            stamp = int(time())
            _cache[url] = _Preview(now + 1800, now + 86400, stamp, 'ok', samples, stamp)
        else:
            old = _cache.get(url, _Preview())
            _cache[url] = _Preview(now + 300, old.expires, int(time()), 'unavailable', old.titles(now), old.sampled)
        del _running[url]
        done.set()


def preview(id):
    item = entry(id)
    url = feeds.subscription(item['kind'], item['value'].strip())

    def result(busy):
        cached = _cache.get(url, _Preview())
        titles = cached.titles(monotonic())
        status = 'busy' if busy else cached.status
        if titles and status != 'ok':
            status = 'stale'
        # 旧客户端把 checked_at 标为「上次预览」，失败时保留上次成功的标题时间。
        return dict(id=id, samples=list(titles), checked_at=cached.sampled if titles else cached.checked, status=status)

    with _lock:
        now = monotonic()
        if url in _cache and now < _cache[url].retry:
            return result(False)
        done = _running.get(url)
        if done is None:
            while _starts and _starts[0] <= now - 60:
                _starts.popleft()
            if len(_starts) >= 10 or len(_running) >= 2:
                return result(True)
            done = _running[url] = Event()
            try:
                Thread(target=_fetch, args=(url, done), daemon=True).start()
            except RuntimeError:
                del _running[url]
                return result(True)
            _starts.append(now)
    done.wait(_WAIT)
    with _lock:
        return result(not done.is_set())
