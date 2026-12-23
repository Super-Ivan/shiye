"""仅解析内建公开频道。输入中的主机、查询参数和重定向地址不直接用于访问。"""
import http.client
import re
import unicodedata
from html.parser import HTMLParser
from urllib.parse import urlsplit, unquote, quote

from defusedxml import ElementTree
import feeds
import fetch_control
import x_sources


class Unavailable(Exception):
    pass


def identifier(kind, raw):
    if kind not in feeds.CHANNELS:
        raise ValueError()
    if kind in ('coolapk_user', 'coolapk_topic'):
        return feeds.channel(feeds.subscription(kind, raw))[1]
    if raw.startswith('https://'):
        p = urlsplit(feeds.public_url(raw))
        path = p.path.removesuffix('/')
        if kind.startswith('bili_') and p.hostname in ('b23.tv', 'bili2233.cn'):
            if re.fullmatch(r'/[A-Za-z0-9_-]{1,80}', path):
                return 'https://' + p.hostname + path
        if kind == 'youtube' and p.hostname in ('youtube.com', 'www.youtube.com', 'm.youtube.com'):
            match = re.fullmatch(r'/(@[^/]+|channel/[^/]+)(?:/videos|/streams|/shorts)?', path)
            if match:
                raw = unquote(match[1].removeprefix('channel/'))
    if kind == 'youtube' and re.fullmatch(r'@[\w.-]{1,60}', raw):
        return raw
    return feeds.subscription(kind, raw)[len(feeds.CHANNELS[kind][0]):]


def _short_profile(short):
    p = urlsplit(short)
    conn = feeds.VerifiedConnection(p.hostname, timeout=4)
    try:
        conn.request('GET', p.path)
        reply = conn.getresponse()
        target = reply.getheader('Location', '')
        if reply.status not in (301, 302, 303, 307, 308):
            raise ValueError()
        if target.startswith('//'):
            target = 'https:' + target
        profile = urlsplit(feeds.public_url(target))
        path = profile.path
        if profile.hostname == 'm.bilibili.com' and path.startswith('/space/'):
            path = path[6:]
        elif profile.hostname != 'space.bilibili.com':
            raise ValueError()
        m = re.fullmatch(r'/([1-9][0-9]{0,19})(?:/(video|dynamic))?/?', path)
        if not m:
            raise ValueError()
        return m[1], m[2]
    finally:
        conn.close()


class _Channel(HTMLParser):
    """只信任频道自己的元数据，不抓取推荐视频中出现的频道编号。"""
    def __init__(self):
        super().__init__()
        self.ids = set()
        self.title = ''

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == 'meta':
            prop = a.get('property')
            content = a.get('content') or ''
            if prop == 'og:title':
                self.title = content
            if prop == 'og:url':
                self._id(content.removeprefix('https://www.youtube.com/channel/'))
            if a.get('itemprop') == 'channelId':
                self._id(content)
        elif tag == 'link':
            href = a.get('href') or ''
            if a.get('rel') == 'canonical':
                self._id(href.removeprefix('https://www.youtube.com/channel/'))
            if a.get('type') == 'application/rss+xml':
                self._id(href.removeprefix(feeds.CHANNELS['youtube'][0]))

    def _id(self, value):
        if re.fullmatch(feeds.CHANNELS['youtube'][1], value):
            self.ids.add(value)


def _name(raw):
    raw = ''.join(c for c in raw if unicodedata.category(c) not in ('Cf', 'Cs'))
    raw = ' '.join(raw.split())
    return raw[:60].strip() if raw.lower() not in ('undefined', 'null') else ''


def _feed_name(kind, data):
    root = ElementTree.fromstring(data, forbid_dtd=True)
    atom = '{http://www.w3.org/2005/Atom}'
    title = root.findtext('channel/title') if root.tag == 'rss' else (
        root.findtext(atom + 'title') if root.tag == atom + 'feed' else '')
    title = (title or '').strip()
    if kind == 'weibo':
        title = title.removesuffix('的微博')
    elif kind == 'coolapk_user':
        title = title.removeprefix('酷安个人动态-')
    elif kind == 'coolapk_topic':
        title = title.removeprefix('酷安话题-')
    elif kind == 'x':
        title = re.sub(r'^(?:Twitter|X)\s+@', '', title)
    elif kind == 'telegram':
        title = title.removesuffix(' - Telegram Channel')
    elif kind.startswith('bili_'):
        title = re.sub(r'\s*的\s*(?:bilibili\s*)?(?:空间|投稿视频|视频投稿|视频|动态|投稿)\s*$',
                       '', title, flags=re.I)
    return _name(title)


def _handle(url):
    data = feeds.download(url, redirects=0, timeout=6)
    page = _Channel()
    # YouTube 也会在 body 中放置 canonical 和 RSS 元数据。
    page.feed(data.decode('utf-8', 'replace'))
    if len(page.ids) != 1:
        raise ValueError('not_feed')
    return dict(kind='youtube', url=page.ids.pop(), name=_name(page.title))


def lookup(kind, value, reserve):
    if kind == 'youtube' and value.startswith('@'):
        try:
            url = 'https://www.youtube.com/@' + quote(value[1:])
            return fetch_control.coordinated(kind, 'handle:'+url,
                lambda: _handle(url), reserve, preview=True)
        except (OSError, http.client.HTTPException, ValueError) as error:
            raise Unavailable() from error
    if kind.startswith('bili_') and value.startswith('https://'):
        try:
            value, scope = fetch_control.coordinated(kind, 'short:'+value,
                lambda: _short_profile(value), reserve, preview=True)
            # 短链落到动态页也仅预览指定的视频来源，不切换订阅类型。
        except (OSError, http.client.HTTPException, ValueError) as error:
            raise Unavailable() from error
    url = feeds.subscription(kind, value)
    title = ''
    if kind=='x':
        try:
            _,title=fetch_control.timeline(url,reserve,preview=True)
        except x_sources.Empty as error:
            title=error.name
        except (OSError,http.client.HTTPException,ValueError,ElementTree.ParseError):
            title=''
        return dict(kind=kind,url=value,name=_name(title),supports_x_filters=True)
    coolapk = kind in ('coolapk_user', 'coolapk_topic')
    parsed = None
    def preview():
        nonlocal title, parsed
        data = feeds.download(url, redirects=0, timeout=6)
        title = _feed_name(kind, data)
        # 频道名可用不代表有文章。空源保留建议名，但不缓存为成功。
        parsed = feeds.parse(data,url)
        return data, None, title
    samples = []
    try:
        data, rows, name = fetch_control.coordinated(kind,url,preview,reserve,preview=True)
        title = name if name is not None else _feed_name(kind, data)
        if coolapk:
            # 复用预览缓存时按需解析，不在缓存里长期持有整份展开后的正文。
            rows = parsed or rows or feeds.parse(data,url)
            samples = [_name(row['title']) for row in rows[:3]]
    except (OSError, http.client.HTTPException, ValueError, ElementTree.ParseError):
        # 远端暂时不可用时保留已确认的公开标识。实际添加仍需独立抓取校验。
        pass
    result = dict(kind=kind, url=value, name=title)
    if coolapk:
        result['samples'] = samples
    return result
