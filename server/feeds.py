"""RSS/Atom 输入边界。只允许显式的本机快照、内建 RSSHub 路由和公开 HTTPS。"""
import hashlib
import hot_boards
from html import escape
import rss_layout
import youtube_preview
import http.client
import ipaddress
import re
import socket
import ssl
import time
import unicodedata
from datetime import datetime
from email.utils import parsedate_to_datetime
from html.parser import HTMLParser
from urllib.parse import quote, unquote, urljoin, urlsplit, urlunsplit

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
    ('IT 之家', 'https://www.ithome.com/rss/', 'subscription'),
    ('BBC World', 'https://feeds.bbci.co.uk/news/world/rss.xml', 'subscription'),
    ('Linus Tech Tips', 'https://www.youtube.com/feeds/videos.xml?channel_id=UCXuqSBlHAE6Xw-yeJA0Tunw', 'subscription'),
    ('Solidot', 'https://www.solidot.org/index.rss', 'subscription'),
] + [(name, 'route:' + path, 'hot' if path == 'weibo/search/hot' else 'subscription')
     for path, name in ROUTES.items() if not path.startswith("bilibili/user/dynamic/")]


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
    'coolapk_user': ('route:coolapk/user/', r'[1-9][0-9]{0,19}'),
    'coolapk_topic': ('route:coolapk/huati/', r'(?=.*[^\W_])[\w .+-]{1,60}'),
    'telegram': ('route:telegram/channel/', r'[a-zA-Z][a-zA-Z0-9_]{3,31}'),
    'x': ('route:twitter/user/', r'[a-zA-Z0-9_]{1,15}'),
}


def _coolapk_value(kind, value):
    if value.startswith('https://'):
        if re.search(r'[\\\x00-\x1f\x7f]', value):
            raise ValueError('invalid_identifier')
        p = urlsplit(value)
        pattern = r'/u/([^/]+)/?' if kind == 'coolapk_user' else r'/(?:t|huati)/([^/]+)/?'
        match = re.fullmatch(pattern, p.path)
        if p.netloc.lower() not in ('coolapk.com', 'www.coolapk.com') or not match:
            raise ValueError('invalid_identifier')
        value = unquote(match[1])
    if kind == 'coolapk_topic':
        value = unicodedata.normalize('NFC', value).strip(' ')
        if value.startswith('#') and value.endswith('#'):
            value = value[1:-1].strip(' ')
        value = re.sub(' +', ' ', value)
    return value


def subscription(kind, value):
    if kind == 'rss':
        return public_url(value)
    if kind not in CHANNELS:
        raise ValueError('unknown_source')
    prefix, pattern = CHANNELS[kind]
    if kind in ('coolapk_topic', 'coolapk_user'):
        value = _coolapk_value(kind, value)
    if kind in ('telegram','x'):
        value=value.removeprefix('@').lower()
    if not re.fullmatch(pattern,value):
        raise ValueError('invalid_identifier')
    if kind == 'coolapk_user':
        return prefix + value + '/dynamic'
    return prefix + (quote(value, safe='') if kind == 'coolapk_topic' else value)


def channel(url):
    """反解公开标识。酷安只允许由结构化输入生成的唯一编码，拒绝二次转义与附加参数。"""
    for kind, (prefix, pattern) in CHANNELS.items():
        if not url.startswith(prefix):
            continue
        value = url[len(prefix):]
        if kind == 'coolapk_user':
            if not value.endswith('/dynamic'):
                return None
            value = value[:-len('/dynamic')]
        elif kind == 'coolapk_topic':
            value = unquote(value)
        if not re.fullmatch(pattern, value):
            return None
        if kind == 'coolapk_topic' and subscription(kind, value) != url:
            return None
        return kind, value
    return None


def permitted_route(url):
    if not url.startswith('route:'):
        return False
    return url in hot_boards.ROUTES or url[6:] in ROUTES or channel(url) is not None


def platform_url(url):
    """仅为结构受控的公开账号生成网页入口，不向浏览器暴露内部路由或订阅凭证。"""
    sites = {
        'youtube': 'https://www.youtube.com/channel/{}',
        'bili_video': 'https://space.bilibili.com/{}/video',
        'bili_dynamic': 'https://space.bilibili.com/{}/dynamic',
        'weibo': 'https://weibo.com/u/{}',
        'coolapk_user': 'https://www.coolapk.com/u/{}',
        'coolapk_topic': 'https://www.coolapk.com/t/{}',
        'telegram': 'https://t.me/{}',
        'x': 'https://x.com/{}',
    }
    identity = channel(url)
    if identity:
        kind, value = identity
        return sites[kind].format(quote(value, safe=''))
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


def download(url, redirects=3, *, timeout=None):
    prefix, pattern = CHANNELS['youtube']
    channel = url[len(prefix):] if url.startswith(prefix) else ''
    if not re.fullmatch(pattern,channel):
        return _download(url,redirects,timeout)
    # 只为已确定的官方频道提供一次降级。拒绝、限流、证书或格式异常不换源。
    try:
        return _download(url,0,timeout or 8)
    except (ValueError,TimeoutError,http.client.RemoteDisconnected) as error:
        if isinstance(error,ValueError) and str(error) not in ('http_500','http_502','http_503','http_504'):
            raise
        try:
            page=_download('https://www.youtube.com/channel/'+channel+'/videos',0,5)
            return youtube_preview.public_videos(page,channel)
        except (ValueError,OSError,http.client.HTTPException):
            raise error from None


def _download(url, redirects, timeout):
    if url == BRIDGE:
        raise ValueError('retired_source')
    if permitted_route(url):
        conn = http.client.HTTPConnection('routes', 1200, timeout=timeout or 25)
        path = '/' + url[6:]
        if url in hot_boards.ROUTES:
            # RSSHub 默认按发布时间重排，热榜需要保留原始榜序。
            path += '?sorted=false'
    else:
        p = urlsplit(public_url(url))
        conn = VerifiedConnection(p.hostname, timeout=timeout or 12, context=ssl.create_default_context())
        path = p.path + ('?' + p.query if p.query else '')
    try:
        conn.request('GET', path, headers={'User-Agent': 'PersonalHub/1.0 (RSS reader)',
                                           'Accept': 'application/rss+xml, application/atom+xml, application/xml, */*'})
        res = conn.getresponse()
        if res.status in (301, 302, 303, 307, 308) and redirects and not url.startswith('route:'):
            return _download(public_url(urljoin(url, res.getheader('Location') or '')), redirects - 1, timeout)
        if res.status != 200:
            if res.status==503 and url.startswith(('route:twitter/user/','route:bilibili/user/dynamic/')):
                detail=res.read(131072)
                if url.startswith('route:twitter/') and b'logged-out visitors' in detail:
                    raise ValueError('guest_unavailable')
                if b'route is empty' in detail:
                    raise ValueError('empty_feed')
            raise ValueError('http_' + str(res.status))
        data = res.read(LIMIT + 1)
    finally:
        conn.close()
    if len(data) > LIMIT:
        raise ValueError('too_large')
    return data


def weibo_cover(raw, attrs=None):
    """只认新浪图床的原图及较大规格，避免头像、表情和视频占位图。"""
    url = link(raw, 'https://weibo.com/')
    if not url:
        return ''
    p = urlsplit(url)
    if not p.hostname.endswith('.sinaimg.cn'):
        return ''
    match = re.fullmatch(r'/(?:large|original|bmiddle|oslarge|(?:orj|mw)([0-9]{3,4}))/'
                         r'([\w.-]+\.(?:jpg|jpeg|png|webp))', p.path, re.I)
    if not match or (match[1] and int(match[1]) < 320):
        return ''
    if re.search(r'placeholder|default|avatar|blank|spacer|loading|transparent|no_?pic', match[2], re.I):
        return ''
    for key in ('width', 'height'):
        dimension = ((attrs or {}).get(key) or '').strip()
        if re.fullmatch(r'[0-9]{1,4}(?:px)?', dimension, re.I) and int(dimension.lower().removesuffix('px')) < 128:
            return ''
    return url


class Text(HTMLParser):
    def __init__(self, weibo=False):
        super().__init__()
        self.parts = []
        self.hidden = []
        self.image = ''
        self.weibo = weibo
        self.video = False
        self.poster = ''
        self.weibo_image = ''

    def handle_starttag(self, tag, attrs):
        if tag in ('script', 'style', 'iframe') or (self.weibo and tag=='video'):
            if not self.hidden and tag=='video':
                self.video = True
                self.poster = self.poster or weibo_cover(dict(attrs).get('poster'))
            self.hidden.append(tag)
        elif tag in ('br', 'p', 'div', 'li', 'h1', 'h2', 'h3'):
            self.parts.append('\n')
        elif tag == 'img' and not self.hidden:
            values = dict(attrs)
            self.image = self.image or values.get('src') or ''
            if self.weibo and not self.weibo_image:
                for attr in ('data-src','data-original','src'):
                    self.weibo_image = weibo_cover(values.get(attr), values)
                    if self.weibo_image:
                        break

    def handle_endtag(self, tag):
        if self.hidden and tag == self.hidden[-1]:
            self.hidden.pop()
        if tag in ('p', 'div', 'li'):
            self.parts.append('\n')

    def handle_data(self, data):
        if not self.hidden:
            if self.weibo and rss_layout.video_placeholder(data):
                self.video = True
                return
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


def xhtml_body(element, base):
    """将 Atom 子树转成现有清洗器的输入，保留混排尾文本，不透传原始标记。"""
    out = []
    visible = False
    stack = [(element, False)]
    while stack:
        node, closing = stack.pop()
        tag = node.tag.split('}')[-1].lower()
        if closing:
            if tag in rss_layout.Layout.blocks or tag in rss_layout.Layout.style:
                out.append('</' + tag + '>')
            if node is not element:
                out.append(escape(node.tail or '', quote=False))
                visible |= bool((node.tail or '').strip())
            continue
        stack.append((node, True))
        if tag in rss_layout.Layout.skip or tag == 'math':
            continue
        if tag == 'img' and not visible:
            visible = not any(node.get(k, '').strip() in ('0','1','2') for k in ('width','height')) and any(
                rss_layout.article_link(node.get(k), base, public_url)[0]
                for k in ('data-src','data-original','src'))
        if tag in rss_layout.Layout.blocks or tag in rss_layout.Layout.style or tag in ('img','br','hr'):
            attrs = ('src','data-src','data-original','alt','width','height') if tag == 'img' else ('href',) if tag == 'a' else ()
            out.append('<' + tag + ''.join(f' {k}="{escape(node.get(k))}"' for k in attrs if k in node.attrib) + '>')
        out.append(escape(node.text or '', quote=False))
        visible |= bool((node.text or '').strip())
        stack.extend((child, False) for child in reversed(node))
    return ''.join(out) if visible else ''


def _wordpress_next(channel, page):
    """仅对自指当前页的标准 WordPress RSS 递增页号，不复用其他查询参数。"""
    generator = (channel.findtext('generator') or '').strip()
    if not re.fullmatch(r'https://wordpress\.org/(?:\?v=[0-9]+(?:\.[0-9]+){1,3})?', generator):
        return ''
    links = channel.findall('{http://www.w3.org/2005/Atom}link')
    if [link.get('href') for link in links if link.get('rel') == 'self'] != [page]:
        return ''
    try:
        if public_url(page) != page:
            return ''
        url = urlsplit(page)
        if not re.fullmatch(r'/(?:[A-Za-z0-9_~-][A-Za-z0-9_.~-]*/)*feed/', url.path):
            return ''
        if url.query and not re.fullmatch(r'paged=[1-9][0-9]{0,3}', url.query):
            return ''
        number = int(url.query[6:]) if url.query else 1
        return public_url(url._replace(query=f'paged={number+1}').geturl())
    except ValueError:
        return ''


def archive_link(data, page):
    """优先采用源级的同站历史链接，不使用文章链接。"""
    root = ElementTree.fromstring(data, forbid_dtd=True)
    atom = '{http://www.w3.org/2005/Atom}'
    parent = root.find('channel') if root.tag == 'rss' else root if root.tag == atom+'feed' else None
    if parent is None:
        return ''
    for rel in ('prev-archive','next'):
        targets = set()
        for node in parent.findall(atom+'link'):
            if node.get('rel') != rel or not node.get('href'):
                continue
            try:
                target = public_url(urljoin(page, node.get('href')))
            except ValueError:
                return ''
            if urlsplit(target).netloc != urlsplit(page).netloc:
                return ''
            targets.add(target)
        if targets:
            return targets.pop() if len(targets)==1 else ''
    if root.tag=='rss' and root.get('version')=='2.0' and parent.find('item') is not None:
        return _wordpress_next(parent, page)
    return ''


def parse(data, source, *, allow_empty_page=False):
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
                child = node.find('{*}' + tag)
                if child is None:
                    continue
                if (tag in ('content', 'summary') and child.get('type') == 'xhtml'
                        and child.tag.startswith('{http://www.w3.org/2005/Atom}')):
                    value = xhtml_body(child, url or base)
                else:
                    value = child.text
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
        guid = field('guid', 'id')
        fallback = '' if guid else digest(title + '\n' + field('pubDate','published'))
        native = guid or url or fallback
        if source.startswith('route:coolapk/'):
            if not re.fullmatch(r'https://www\.coolapk\.com/feed/[1-9][0-9]{0,19}/?', url):
                continue
            native = url = url.rstrip('/')
        http = ''
        if base and not url:
            url, http = rss_layout.article_link(href,base,public_url)
        body = field('encoded', 'content', 'description', 'summary') or node.findtext('.//{*}description') or ''
        weibo = source.startswith('route:weibo/user/')
        layout = rss_layout.document(body,url or base,http,public_url,links_only=not base,
                                     weibo=weibo) if base or source.startswith('route:') else ''
        text = Text(weibo)
        text.feed(body)
        text.close()
        plain = '\n'.join(s.strip() for s in ''.join(text.parts).splitlines() if s.strip())[:150000]
        title = title or plain[:90]
        if not title:
            continue
        image = text.image
        thumbnail = ''
        video = text.video or bool(field('videoId')) or source.startswith('route:bilibili/user/video/')
        for media in node.iter():
            tag = media.tag.split('}')[-1]
            mime = media.get('type', '')
            if tag == 'thumbnail' or mime.startswith('image/'):
                image = media.get('url') or image
                if weibo and not thumbnail:
                    thumbnail = weibo_cover(media.get('url'), media.attrib)
            if mime.startswith('video/'):
                video = True
        image = '' if source == BRIDGE else link(image, url or base)
        if weibo and video:
            image = text.poster or thumbnail or text.weibo_image
        published = timestamp(field('published', 'pubDate', 'date', 'updated'))
        updated = timestamp(field('updated')) or published
        # 同标题、同发布时间的 HTTP 文章可能共用旧回退键，不能在入库前丢掉不同链接。
        key = (native, url) if http and not guid else native
        if key in result:
            # 同批 HTTPS 链接对应不同回退键时，仍按原规则选最新正文，但不认领旧记录。
            if result[key].get('fallback_id') != fallback:
                result[key].pop('fallback_id', None)
                fallback = ''
            if result[key]['updated'] >= updated:
                continue
        result[key] = dict(native_id=native, title=title, body=plain, url=url, image=image,
                           kind='video' if video else 'article', published=published, updated=updated,
                           layout=layout, fingerprint=content_fingerprint(title,plain,url,image,layout))
        if isinstance(data,youtube_preview.PreviewFeed):
            result[key]['provisional']=True
        if fallback and base and url:
            result[key]['fallback_id'] = fallback
    if not result and (nodes or (source != BRIDGE and not allow_empty_page)):
        raise ValueError('empty_feed')
    if source == BRIDGE and len(nodes) != len(result):
        raise ValueError('invalid_snapshot')
    return list(result.values())

