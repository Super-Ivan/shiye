"""FxEmbed v2 的公开 X 时间线。只访问固定 API，不读取用户凭据或跟随跳转。"""
import http.client
from concurrent.futures import Future
from email.utils import parsedate_to_datetime
from html import escape
import json
import math
import re
import socket
import ssl
import threading
import time
from urllib.parse import urlencode, urlsplit

import feeds
import rss_layout

_HOST = 'api.fxtwitter.com'
_HANDLE = re.compile(r'[A-Za-z0-9_]{1,15}')
_COUNT = 10
_PRIMARY = 'with_replies'
_STANDARD = 'standard'
_lock = threading.Lock()
_connections = threading.BoundedSemaphore(2)
_limited_until = 0


def _initial():
    return {key:dict(success=0, failed=0, elapsed=0, consecutive=0, until=0, recent=[])
            for key in (_PRIMARY, _STANDARD)}


_stats = _initial()


class Rows(list):
    def __init__(self, values, path, partial):
        super().__init__(values)
        self.path = path
        self.partial = partial


class RouteLimited(ValueError):
    def __init__(self, retry_after):
        super().__init__('http_429')
        self.retry_after = retry_after


class NoUpdates(ValueError):
    def __init__(self):
        super().__init__('no_updates')


def _retry_after(value):
    value = value.strip() if isinstance(value, str) else ''
    if re.fullmatch(r'[0-9]{1,10}', value):
        return max(1, int(value))
    try:
        date = parsedate_to_datetime(value)
        if date.tzinfo:
            return max(1, math.ceil(date.timestamp() - time.time()))
    except (TypeError, ValueError, OverflowError, OSError):
        pass
    return 60


def snapshot():
    result = {}
    with _lock:
        now = time.monotonic()
        result['api_cooldown_until'] = (math.ceil(time.time()+(_limited_until-now))
                                        if _limited_until > now else 0)
        for path, row in _stats.items():
            count = row['success'] + row['failed']
            delay = max(_limited_until, row['until']) - now
            result[path] = dict(success=row['success'], failed=row['failed'],
                                avg_ms=round(row['elapsed'] * 1000 / max(1, count)),
                                next_retry=math.ceil(time.time()+delay) if delay>0 else 0)
    return result


def _available(path):
    with _lock:
        now = time.monotonic()
        if _limited_until > now:
            raise RouteLimited(math.ceil(_limited_until-now))
        return _stats[path]['until'] <= now


def _transient(error):
    if isinstance(error, ssl.SSLCertVerificationError):
        return False
    return (isinstance(error, (OSError, http.client.HTTPException)) or
            isinstance(error, ValueError) and bool(re.fullmatch('http_(404|5[0-9]{2})', str(error))))


def _prefer_standard(now):
    # 近五分钟最多五次有代表性的请求。备用最近实际成功且足够快才据此切换。
    primary = _stats[_PRIMARY]['recent']
    other = _stats[_STANDARD]['recent']
    if len(primary)<4 or not other or now-other[-1][0]>300 or not other[-1][1]:
        return False
    fast = other[-1][2]
    return (fast < 2 and (sum(ok for _,ok,_ in primary)*2 <= len(primary) or
                          sum(cost >= 3 and cost >= fast*2 for _,_,cost in primary) >= 3))


def _record(path, start, error):
    global _limited_until
    with _lock:
        now = time.monotonic()
        row = _stats[path]
        row['elapsed'] += now - start
        success = error is None or isinstance(error, NoUpdates)
        transient = _transient(error) and str(error) != 'http_404'
        if success or transient:
            samples = [sample for sample in row['recent'] if now-sample[0]<=300]
            row['recent'] = (samples + [(now,success,now-start)])[-5:]
        if success:
            row['success'] += 1
            row.update(consecutive=0, until=0)
        else:
            row['failed'] += 1
            if isinstance(error, RouteLimited):
                _limited_until = max(_limited_until, now + error.retry_after)
            row['consecutive'] = row['consecutive']+1 if transient else 0
        if row['consecutive'] >= 2 or (path == _PRIMARY and (success or transient) and _prefer_standard(now)):
            row.update(until=now+30, recent=[], consecutive=0)


class FilteredEmpty(ValueError):
    """时间线有匹配的帖子，但全部被订阅偏好排除，不能换源绕过。"""
    def __init__(self, name):
        super().__init__('empty_feed')
        self.name = name


def _text(value):
    if not isinstance(value, str):
        return ''
    return re.sub(r'[\x00-\x08\x0b\x0c\x0e-\x1f\x7f\ud800-\udfff]', '', value).strip()


def _object(value):
    return value if isinstance(value, dict) else {}


def _objects(value, limit):
    if isinstance(value, list):
        for item in value[:limit]:
            if isinstance(item, dict):
                yield item


def _account(profile):
    name = profile.get('screen_name')
    if isinstance(name, str) and _HANDLE.fullmatch(name) and not profile.get('protected'):
        return name.lower()
    return ''


def _permalink(post):
    if post.get('type') != 'status' or post.get('provider', 'twitter') != 'twitter':
        return ''
    author = _account(_object(post.get('author')))
    sid = post.get('id')
    if author and isinstance(sid, str) and re.fullmatch(r'[1-9][0-9]{0,19}', sid):
        return f'https://x.com/{author}/status/{sid}'
    return ''


def _images(post, article):
    media = _object(post.get('media'))
    def article_image(entity):
        info = _object(entity.get('media_info'))
        return info.get('original_img_url') or info.get('media_url_https') or entity.get('media_url_https')
    candidates = [article_image(_object(article.get('cover_media')))]
    candidates.extend(p.get('url') for p in _objects(media.get('photos'), 4))
    candidates.extend(v.get('thumbnail_url') for v in _objects(media.get('videos'), 4))
    candidates.extend(article_image(m) for m in _objects(article.get('media_entities'), 32))
    seen = set()
    for value in candidates:
        if not isinstance(value, str):
            continue
        try:
            src = feeds.public_url(value)
        except ValueError:
            continue
        if urlsplit(src).hostname == 'pbs.twimg.com' and src not in seen:
            seen.add(src)
            yield src


def _content(post, limit):
    article = _object(post.get('article'))
    title = _text(article.get('title'))[:500]
    blocks = _objects(_object(article.get('content')).get('blocks'), 2048)
    long_text = '\n\n'.join(t for b in blocks if (t := _text(b.get('text'))))
    body = long_text or _text(article.get('preview_text')) or _text(post.get('text'))
    images = list(_images(post, article))
    if not body and images:
        body = '视频预览' if _object(post.get('media')).get('videos') else '图片'
    return title, (body or title)[:limit], images


def _row(post, url, repost):
    title, body, images = _content(post, 120000)
    if repost:
        body = '转发 @' + _account(post['author']) + '\n' + body
    markup = ['<p>' + escape(body).replace('\n','<br>') + '</p>']
    markup.extend(f'<img src="{escape(src)}">' for src in images)
    quote = _object(post.get('quote'))
    target = _permalink(quote)
    if target and target != url:
        heading, text, photos = _content(quote, 28000)
        label = '引用 @' + _account(quote['author'])
        if heading and heading != text:
            text = heading + '\n' + text
        body += '\n\n' + label + '\n' + text
        markup.append(f'<blockquote><a href="{target}">{label}</a><br>' +
                      escape(text).replace('\n','<br>') + '</blockquote>')
        markup.extend(f'<img src="{escape(src)}">' for src in photos if src not in images)
        images.extend(photos)
    if not body.strip():
        return None
    title = title or ' '.join(body.split())[:90]
    image = images[0] if images else ''
    layout = rss_layout.document(''.join(markup), url, '', feeds.public_url)
    stamp = post.get('created_timestamp')
    if type(stamp) != int or stamp <= 0:
        stamp = feeds.timestamp(_text(post.get('created_at')))
    published = min(stamp, int(time.time()))
    modified = feeds.timestamp(_text(_object(post.get('article')).get('modified_at')))
    return dict(native_id=url, title=title, body=body, url=url, image=image, kind='article',
                published=published, updated=max(modified, published), layout=layout,
                fingerprint=feeds.content_fingerprint(title, body, url, image, layout))


def _connect(deadline):
    # 系统 DNS 不服从 socket 超时。建连线程最多两个，逾时只负责关闭迟到的连接，
    # 只有按时取回连接的调用方才能发送 HTTP 请求。
    timeout = deadline - time.monotonic()
    if timeout <= 0 or not _connections.acquire(blocking=False):
        raise TimeoutError()
    ready = Future()

    def connect():
        try:
            conn = feeds.VerifiedConnection(_HOST, timeout=timeout)
            try:
                conn.connect()
            except Exception:
                conn.close()
                raise
            ready.set_result(conn)
        except Exception as exc:
            ready.set_exception(exc)
        finally:
            _connections.release()

    def discard(result):
        if not result.exception():
            result.result().close()

    try:
        threading.Thread(target=connect, daemon=True, name='fx-connect').start()
    except RuntimeError:
        _connections.release()
        raise
    try:
        return ready.result(timeout=max(0, deadline-time.monotonic()))
    except TimeoutError:
        ready.add_done_callback(discard)
        raise


def _interrupt(sock):
    # 限制慢速响应占用整个时间窗，普通 socket timeout 只约束两次读取间隔。
    try:
        sock.shutdown(socket.SHUT_RDWR)
    except OSError:
        pass


def _page(handle, replies, cursor, timeout):
    params = {'count': _COUNT}
    if replies:
        params['with_replies'] = '1'
    if cursor:
        params['cursor'] = cursor
    end = time.monotonic() + timeout
    conn = _connect(end)
    watchdog = None
    try:
        remaining = end - time.monotonic()
        if remaining <= 0:
            raise TimeoutError()
        sock = conn.sock
        sock.settimeout(remaining)
        watchdog = threading.Timer(remaining, _interrupt, args=(sock,))
        watchdog.daemon = True
        watchdog.start()
        conn.request('GET', f'/2/profile/{handle}/statuses?' + urlencode(params),
                     headers={'User-Agent':'PersonalHub/1.0 (RSS reader)', 'Accept':'application/json'})
        reply = conn.getresponse()
        if reply.status == 204:
            raise NoUpdates()
        if reply.status == 429:
            raise RouteLimited(_retry_after(reply.getheader('Retry-After')))
        if reply.status != 200:
            raise ValueError('http_' + str(reply.status))
        retry_after = reply.getheader('Retry-After')
        raw = reply.read(feeds.LIMIT + 1)
        if time.monotonic() >= end:
            raise TimeoutError()
    finally:
        if watchdog is not None:
            watchdog.cancel()
        conn.close()
    if len(raw) > feeds.LIMIT:
        raise ValueError('too_large')
    try:
        data = json.loads(raw.decode('utf-8'))
    except (ValueError, RecursionError):
        raise ValueError('not_feed') from None
    code = _object(data).get('code')
    if code == 429:
        raise RouteLimited(_retry_after(retry_after))
    if code == 204:
        raise NoUpdates()
    if type(code) is int and 400 <= code <= 599:
        raise ValueError('http_' + str(code))
    if code != 200 or not isinstance(data.get('results'), list):
        raise ValueError('not_feed')
    bottom = _object(data.get('cursor')).get('bottom')
    if not isinstance(bottom, str) or not bottom.isascii() or len(bottom)>1024 or not bottom.isprintable():
        bottom = ''
    return data['results'], bottom


def fetch(handle, *, replies=False, reposts=False, timeout=8):
    """仅在过滤后不足十条时补一次分页，保留已通过账号核对的第一页。"""
    if not isinstance(handle,str) or not _HANDLE.fullmatch(handle):
        raise ValueError('invalid_identifier')
    if type(replies) != bool or type(reposts) != bool:
        raise ValueError('invalid_input')
    handle = handle.lower()
    deadline = time.monotonic() + min(8 if timeout is None else timeout, 12)
    path = _PRIMARY if _available(_PRIMARY) else _STANDARD
    rows = {}
    cursor = name = ''
    matched = received = eligible = False
    for attempt in range(2):
        if not _available(path):
            if rows or (matched and not eligible):
                break
            raise TimeoutError()
        start = time.monotonic()
        remaining = deadline - start
        if remaining <= 0:
            if rows or (matched and not eligible):
                break
            raise TimeoutError()
        # 首次访问为备用线路留出时间。游标只能沿当前时间线继续。
        can_switch = attempt == 0 and path == _PRIMARY and _available(_STANDARD)
        budget = remaining * 0.7 if can_switch else remaining
        try:
            results, cursor = _page(handle, path == _PRIMARY, cursor, budget)
        except (OSError, ValueError, http.client.HTTPException) as exc:
            _record(path, start, exc)
            if isinstance(exc, RouteLimited):
                raise
            if can_switch and _transient(exc):
                path, cursor = _STANDARD, ''
                continue
            if rows or (matched and not eligible):
                break
            raise
        _record(path, start, None)
        received |= bool(results)
        for post in _objects(results, 100):
            url = _permalink(post)
            if not url:
                continue
            repost = post.get('reposted_by') is not None
            owner = _object(post.get('reposted_by')) if repost else post['author']
            if _account(owner) != handle:
                continue
            matched = True
            name = name or ' '.join(_text(owner.get('name')).split())[:60]
            if (repost and not reposts) or (post.get('replying_to') and not replies):
                continue
            eligible = True
            if post['id'] not in rows:
                row = _row(post, url, repost)
                if row:
                    rows[post['id']] = row
        if len(rows) >= _COUNT or not cursor:
            break
    if not rows:
        if matched and not eligible:
            raise FilteredEmpty(name)
        raise ValueError('not_feed' if received and not matched else 'empty_feed')
    return name, Rows(rows.values(), path, replies and path == _STANDARD)
