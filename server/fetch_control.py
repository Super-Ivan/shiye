"""单 worker 内协调来源抓取。预览按账号隔离，后台仅合并受控公开来源。"""
from collections import OrderedDict
from concurrent.futures import Future
from threading import BoundedSemaphore, Lock
from time import monotonic, time

import feeds
import x_sources
import fxembed
import store
import public_content
import discovery_catalog

_lock = Lock()
_total = BoundedSemaphore(3)
_lanes = {key: BoundedSemaphore(1) for key in ('x','weibo','bili_video','telegram','youtube')}
# 高开销路由共用一个槽，避免在小内存 NAS 同时解析大型平台页面。
_lanes['bili_dynamic'] = _lanes['bili_video'] = _lanes['x']
_lanes['coolapk_user'] = _lanes['coolapk_topic'] = _lanes['coolapk_hot'] = BoundedSemaphore(1)
_lanes['rss'] = BoundedSemaphore(2)
_stats = {key: dict(running=0, queued=0, success=0, failed=0, reused=0, last_success=0,
                    last_failure=0, last_error='', failures=0, avg_ms=0, next_retry=0)
          for key in _lanes}
_cache = OrderedDict()
_active = {}


def platform(url):
    if url == 'route:coolapk/hot':
        return 'coolapk_hot'
    for key, (prefix, _) in feeds.CHANNELS.items():
        if url.startswith(prefix):
            return key
    return 'weibo' if url.startswith('route:weibo/') else 'rss'


def classify(code):
    if code in ('quota_exceeded','guest_unavailable','empty_feed','pending'):
        return code
    if code in ('TimeoutError','timeout','http_408','http_504'):
        return 'timeout'
    if code in ('http_429','rate_limited'):
        return 'rate_limited'
    if code in ('http_401','http_403','auth_required'):
        return 'auth_required'
    if code in ('not_feed','invalid_snapshot','invalid_url','too_large','not_public',
                'ParseError','DTDForbidden','invalid_feed'):
        return 'invalid_feed'
    return 'unavailable'


def code_for(exc):
    code = str(exc)
    if code in ('not_public','empty_feed','too_large','not_feed','invalid_snapshot','invalid_url',
                'guest_unavailable','rate_limited','auth_required') or (
            code.startswith('http_') and len(code)==8 and code[5:].isdigit()):
        return code
    return type(exc).__name__


def backoff(code, failures):
    base = {'rate_limited':1800, 'auth_required':3600, 'guest_unavailable':1800,
            'empty_feed':600, 'invalid_feed':1800}.get(classify(code),120)
    return min(14400, base * 2**min(7, failures))


def snapshot():
    with _lock:
        return {key: dict(row) for key,row in _stats.items()}


def _record(row, started, error):
    row['running'] -= 1
    count = row['success'] + row['failed']
    row['avg_ms'] = round((row['avg_ms'] * count + (monotonic()-started)*1000)/(count+1))
    stamp = int(time())
    if error:
        row['failed'] += 1
        row['last_failure'] = stamp
        row['last_error'] = classify(error)
        row['failures'] += 1
    else:
        row['success'] += 1
        row.update(last_success=stamp, failures=0, last_error='', next_retry=0)


def retry(url, due):
    with _lock:
        _stats[platform(url)]['next_retry'] = due


def _load(kind, load, reserve, background, metadata):
    lane = _lanes[kind]
    row = _stats[kind]
    with _lock:
        row['queued'] += 1
    # 前台请求无法及时排到时让用户选择后台验证，不占满网页线程。
    wait = None if background else 3
    held = lane.acquire(timeout=wait)
    ready = held and _total.acquire(timeout=wait)
    with _lock:
        row['queued'] -= 1
    try:
        if not ready:
            raise TimeoutError()
        reserve()
        started = monotonic()
        with _lock:
            row['running'] += 1
        error = ''
        try:
            return load()
        except fxembed.NoUpdates:
            raise
        except Exception as exc:
            error = code_for(exc)
            raise
        finally:
            with _lock:
                if metadata:
                    row['running'] -= 1
                else:
                    _record(row, started, error)
    finally:
        if ready:
            _total.release()
        if held:
            lane.release()


def coordinated(kind, url, load, reserve, *, preview=False, background=False, catalog=False):
    # 仅后台抓取的明确公开源可跨账号复用。身份、配额和预览仍独立。
    shared=background and (url in discovery_catalog.PUBLIC_RSS or
                           public_content.eligible(url.split(':',3)[-1] if url.startswith('x:') else url))
    if shared:
        reserve()
        reserve=lambda:None
    key = (store.DATA, None if shared else store.space.get(), feeds.digest(url))
    flight = (key, catalog)
    with _lock:
        while _cache and next(iter(_cache.values()))[0] <= monotonic():
            _cache.popitem(last=False)
        # 目录禁止跳转，只接受同策略的结果。普通订阅可单向复用目录预览。
        cached = _cache.get(key)
        if cached and catalog and not cached[3]:
            cached = None
        if shared and cached and store.space.get() in cached[2]:
            # 同一用户再次刷新需要重新核对上游，不能复用自己的旧时间线。
            del _cache[key]
        elif cached:
            if shared:
                cached[2].add(store.space.get())
            _stats[kind]['reused'] += 1
            return cached[1]
        future = _active.get(flight)
        if future is None:
            _active[flight] = owner = Future()
            pending = _active.get((key, True)) if shared and not catalog else None
        else:
            _stats[kind]['reused'] += 1
    if future is not None:
        return future.result(timeout=None if background else 8)
    try:
        if pending is not None:
            try:
                result = pending.result()
            except fxembed.NoUpdates:
                raise
            except Exception:
                # 普通订阅已有独立在途任务，统一按原策略抓一次，不再扣配额。
                pass
            else:
                with _lock:
                    _stats[kind]['reused'] += 1
                    cached = _cache.get(key)
                    if cached and cached[1] is result:
                        cached[2].add(store.space.get())
                owner.set_result(result)
                return result
        result = _load(kind, load, reserve, background, url.startswith(('handle:', 'short:')))
        with _lock:
            if shared or (preview and kind != 'rss'):
                # 预览最多保留八份，每份最多 feeds.LIMIT 字节，最长 60 秒。
                _cache[key] = (monotonic()+60, result, {store.space.get()}, catalog)
                _cache.move_to_end(key)
                if len(_cache)>8:
                    _cache.popitem(last=False)
        owner.set_result(result)
        return result
    except Exception as exc:
        owner.set_exception(exc)
        raise
    finally:
        with _lock:
            del _active[flight]


def timeline(url, reserve, flags=x_sources.DEFAULT, *, preview=False,background=False):
    # 预览、创建和刷新共享抓取策略，但账号和不同筛选结果不互通。
    key='x:%d:%d:%s' % (*flags,url.lower())
    def load():
        provider,entries,name=x_sources.read(url,flags,6 if preview else 9)
        with _lock:
            _stats['x'].update(provider=provider,path=getattr(entries,'path',''),
                               partial=bool(getattr(entries,'partial',False)))
        return entries,name
    return coordinated('x',key,load,reserve,preview=preview,background=background)


def rows(url, reserve, *, background=False, flags=x_sources.DEFAULT, catalog=False):
    if x_sources.handle(url):
        entries,title=timeline(url,reserve,flags,background=background)
        if entries and title:
            import source_preview
            entries[0]['_public_title']=source_preview._name(title)
        return entries
    if url.startswith('local:'):
        reserve()
        return feeds.parse(feeds.download(url),url)
    def load():
        data = feeds.download(url,redirects=0,timeout=6) if catalog else feeds.download(url)
        # 空 RSS/Atom 是有效快照。有条目但全部无法解析时仍须报告格式错误。
        ordinary = background and url.startswith('https://') and platform(url)=='rss'
        parsed=feeds.parse(data,url,allow_empty_page=True) if ordinary else feeds.parse(data,url)
        if ordinary and not parsed:
            raise fxembed.NoUpdates()
        if background and parsed:
            import source_preview
            try:
                parsed[0]['_public_title']=source_preview._feed_name(platform(url),data)
            except (ValueError,AttributeError,TypeError):
                pass
        return data, parsed, None
    data, parsed, _ = coordinated(platform(url), url, load, reserve, background=background, catalog=catalog)
    return parsed if parsed is not None else feeds.parse(data,url)
