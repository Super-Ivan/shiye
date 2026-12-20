"""FxEmbed v2 的公开 X 时间线。只访问固定 API，不读取用户凭据或跟随跳转。"""
import http.client
from html import escape
import json
import re
import time
from urllib.parse import urlencode, urlsplit

import feeds
import rss_layout

_HOST = 'api.fxtwitter.com'
_HANDLE = re.compile(r'[A-Za-z0-9_]{1,15}')
_COUNT = 10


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


def _page(handle, replies, cursor, timeout):
    params = {'count': _COUNT}
    if replies:
        params['with_replies'] = '1'
    if cursor:
        params['cursor'] = cursor
    conn = feeds.VerifiedConnection(_HOST, timeout=timeout)
    try:
        conn.request('GET', f'/2/profile/{handle}/statuses?' + urlencode(params),
                     headers={'User-Agent':'PersonalHub/1.0 (RSS reader)', 'Accept':'application/json'})
        reply = conn.getresponse()
        if reply.status != 200:
            raise ValueError('http_' + str(reply.status))
        raw = reply.read(feeds.LIMIT + 1)
    finally:
        conn.close()
    if len(raw) > feeds.LIMIT:
        raise ValueError('too_large')
    try:
        data = json.loads(raw.decode('utf-8'))
    except (ValueError, RecursionError):
        raise ValueError('not_feed') from None
    if not isinstance(data, dict) or data.get('code') != 200 or not isinstance(data.get('results'), list):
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
    deadline = time.monotonic() + min(timeout or 8, 12)
    rows = {}
    cursor = name = ''
    matched = received = eligible = False
    for _ in range(2):
        try:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError()
            results, cursor = _page(handle, replies, cursor, remaining)
        except (OSError, ValueError, http.client.HTTPException):
            if rows or (matched and not eligible):
                break
            raise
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
    return name, list(rows.values())
