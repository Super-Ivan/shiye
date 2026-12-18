"""RSS/Atom 输入边界。只允许显式的本机快照、内建 RSSHub 路由和公开 HTTPS。"""
import hashlib
import rss_layout
import http.client
import ipaddress
import re
import socket
import ssl
import time
from datetime import datetime
from email.utils import parsedate_to_datetime
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urljoin, urlsplit, urlunsplit

from defusedxml import ElementTree

LIMIT = 4_000_000
BRIDGE = 'local:feedbridge'
ROUTES = {
    'bilibili/user/dynamic/2267573': 'B 站 · 动态',
    'bilibili/user/video/2267573': 'B 站 · 视频',
    'weibo/search/hot': '微博热搜',
    'weibo/user/1195230310': '微博 · 动态',
    'telegram/channel/telegram': 'Telegram 官方频道',
    'twitter/user/_RSSHub': 'X · RSSHub',
}
DEFAULTS = [
    ('本地手册', BRIDGE, 'knowledge'),
    ('IT 之家', 'https://www.ithome.com/rss/', 'subscription'),
    ('BBC World', 'https://feeds.bbci.co.uk/news/world/rss.xml', 'subscription'),
    ('Linus Tech Tips', 'https://www.youtube.com/feeds/videos.xml?channel_id=UCXuqSBlHAE6Xw-yeJA0Tunw', 'subscription'),
    ('Solidot', 'https://www.solidot.org/index.rss', 'subscription'),
] + [(name, 'route:' + path, 'hot' if path == 'weibo/search/hot' else 'subscription')
     for path, name in ROUTES.items()]


def digest(s):
    return hashlib.sha256(s.encode()).hexdigest()


def public_url(raw):
    if not raw or len(raw) > 2048 or not raw.isascii() or re.search(r'[\s\\\x00-\x1f\x7f]', raw):
        raise ValueError('invalid_url')
    p = urlsplit(raw)
    if (p.scheme != 'https' or p.port not in (None, 443) or p.username is not None
            or not p.hostname or '.' not in p.hostname or not re.fullmatch(r'[a-z0-9.-]+', p.hostname)):
        raise ValueError('invalid_url')
    return urlunsplit(('https', p.hostname, p.path or '/', p.query, ''))


CHANNELS = {
    'youtube': ('https://www.youtube.com/feeds/videos.xml?channel_id=', r'UC[A-Za-z0-9_-]{22}'),
    'bili_video': ('route:bilibili/user/video/', r'[1-9][0-9]{0,19}'),
    'bili_dynamic': ('route:bilibili/user/dynamic/', r'[1-9][0-9]{0,19}'),
    'weibo': ('route:weibo/user/', r'[1-9][0-9]{0,19}'),
    'telegram': ('route:telegram/channel/', r'[a-zA-Z][a-zA-Z0-9_]{3,31}'),
    'x': ('route:twitter/user/', r'[a-zA-Z0-9_]{1,15}'),
}


def subscription(kind, value):
    if kind == 'rss':
        return public_url(value)
    if kind not in CHANNELS:
        raise ValueError('unknown_source')
    prefix, pattern = CHANNELS[kind]
    if kind in ('telegram','x'):
        value=value.removeprefix('@').lower()
    if not re.fullmatch(pattern,value):
        raise ValueError('invalid_identifier')
    return prefix+value


def permitted_route(url):
    if not url.startswith('route:'):
        return False
    return url[6:] in ROUTES or any(
        url.startswith(prefix) and re.fullmatch(pattern,url[len(prefix):])
        for prefix,pattern in CHANNELS.values())


def platform_url(url):
    """仅为结构受控的公开账号生成网页入口，不向浏览器暴露内部路由或订阅凭证。"""
    sites = {
        'youtube': 'https://www.youtube.com/channel/{}',
        'bili_video': 'https://space.bilibili.com/{}/video',
        'bili_dynamic': 'https://space.bilibili.com/{}/dynamic',
        'weibo': 'https://weibo.com/u/{}',
        'telegram': 'https://t.me/{}',
        'x': 'https://x.com/{}',
    }
    for kind,(prefix,pattern) in CHANNELS.items():
        if url.startswith(prefix) and re.fullmatch(pattern,url[len(prefix):]):
            return sites[kind].format(url[len(prefix):])
    return ''


def link(raw, base=''):
    try:
        return public_url(urljoin(base, raw.strip())) if raw else ''
    except ValueError:
        return ''


class VerifiedConnection(http.client.HTTPSConnection):
    def connect(self):
        ips = {row[4][0] for row in socket.getaddrinfo(self.host, 443, socket.AF_INET, socket.SOCK_STREAM)}
        if not ips or not all(ipaddress.ip_address(ip).is_global and
                              not ipaddress.ip_address(ip).is_multicast for ip in ips):
            raise ValueError('not_public')
        # TLS 校验域名，TCP 只使用刚验证过的地址。
        with socket.create_connection((sorted(ips)[0], 443), timeout=self.timeout) as tcp:
            self.sock = self._context.wrap_socket(tcp, server_hostname=self.host)


def download(url, redirects=3):
    if url == BRIDGE:
        with Path('/bridge/rss.xml').open('rb') as f:
            data = f.read(LIMIT + 1)
    else:
        if permitted_route(url):
            conn = http.client.HTTPConnection('routes', 1200, timeout=25)
            path = '/' + url[6:]
        else:
            p = urlsplit(public_url(url))
            conn = VerifiedConnection(p.hostname, timeout=12, context=ssl.create_default_context())
            path = p.path + ('?' + p.query if p.query else '')
        try:
            conn.request('GET', path, headers={'User-Agent': 'PersonalHub/1.0 (RSS reader)',
                                               'Accept': 'application/rss+xml, application/atom+xml, application/xml, */*'})
            res = conn.getresponse()
            if res.status in (301, 302, 303, 307, 308) and redirects and not url.startswith('route:'):
                return download(public_url(urljoin(url, res.getheader('Location') or '')), redirects - 1)
            if res.status != 200:
                raise ValueError('http_' + str(res.status))
            data = res.read(LIMIT + 1)
        finally:
            conn.close()
    if len(data) > LIMIT:
        raise ValueError('too_large')
    return data


class Text(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts = []
        self.hidden = 0
        self.image = ''

    def handle_starttag(self, tag, attrs):
        if tag in ('script', 'style', 'iframe'):
            self.hidden += 1
        elif tag in ('br', 'p', 'div', 'li', 'h1', 'h2', 'h3'):
            self.parts.append('\n')
        elif tag == 'img' and not self.image and not self.hidden:
            self.image = dict(attrs).get('src') or ''

    def handle_endtag(self, tag):
        if tag in ('script', 'style', 'iframe'):
            self.hidden = max(0, self.hidden - 1)
        if tag in ('p', 'div', 'li'):
            self.parts.append('\n')

    def handle_data(self, data):
        if not self.hidden:
            self.parts.append(data)


def timestamp(raw):
    try:
        try:
            dt = parsedate_to_datetime(raw)
        except (ValueError, TypeError):
            dt = datetime.fromisoformat(raw.replace('Z', '+00:00'))
        return min(int(dt.timestamp()), int(time.time()))
    except (ValueError, TypeError, OverflowError, OSError):
        return 0


def content_fingerprint(title, body, url, image, layout):
    # 兼容 0.10.0 已入库的摘要。没有布局时仍与旧版的纯文字摘要一致。
    return digest('\0'.join([title,body,url,image])+('\0'+layout if layout else ''))


def parse(data, source):
    root = ElementTree.fromstring(data, forbid_dtd=True)
    if root.tag == 'rss' and root.find('channel') is not None:
        nodes = root.findall('channel/item')
    elif root.tag == '{http://www.w3.org/2005/Atom}feed':
        nodes = root.findall('{*}entry')
    elif root.tag.endswith('}RDF'):
        nodes = root.findall('{*}item')
    else:
        raise ValueError('not_feed')
    result = {}
    for node in nodes[:1000]:
        def field(*tags):
            for tag in tags:
                value = node.findtext('{*}' + tag)
                if value and value.strip():
                    return value.strip()
            return ''
        title = field('title')[:500]
        href = next((e.get('href') for e in node.findall('{*}link')
                     if e.get('rel','alternate') == 'alternate' and e.get('href')), field('link'))
        base = source if source.startswith('https://') else ''
        url = link(href, base)
        if source == BRIDGE:
            url = ''
        native = field('guid', 'id') or url or digest(title + '\n' + field('pubDate','published'))
        body = field('encoded', 'content', 'description', 'summary') or node.findtext('.//{*}description') or ''
        layout = ''
        if base:
            if not url:
                url, http = rss_layout.article_link(href,base,public_url)
            else:
                http = ''
            layout = rss_layout.document(body,url or base,http,public_url)
        text = Text()
        text.feed(body)
        text.close()
        plain = '\n'.join(s.strip() for s in ''.join(text.parts).splitlines() if s.strip())[:150000]
        title = title or plain[:90]
        if not title:
            continue
        image = text.image
        video = bool(field('videoId')) or source.startswith('route:bilibili/user/video/')
        for media in node.iter():
            tag = media.tag.split('}')[-1]
            mime = media.get('type', '')
            if tag == 'thumbnail' or mime.startswith('image/'):
                image = media.get('url') or image
            if mime.startswith('video/'):
                video = True
        image = '' if source == BRIDGE else link(image, url or base)
        published = timestamp(field('published', 'pubDate', 'date', 'updated'))
        updated = timestamp(field('updated')) or published
        if native in result and result[native]['updated'] >= updated:
            continue
        result[native] = dict(native_id=native, title=title, body=plain, url=url, image=image,
                              kind='video' if video else 'article', published=published, updated=updated,
                              layout=layout, fingerprint=content_fingerprint(title,plain,url,image,layout))
    if not result and (nodes or source != BRIDGE):
        raise ValueError('empty_feed')
    if source == BRIDGE and len(nodes) != len(result):
        raise ValueError('invalid_snapshot')
    return list(result.values())

