"""正文配图只按已入库条目和修订读取。外部请求不转发登录态。"""
import ipaddress
import json
import ssl
from urllib.parse import urljoin, urlsplit

import feeds

LIMIT = 4_000_000

# rss_layout 解析器每篇最多 4096 个片段，9999 留给没有正文位置的缩略图。
COVER=9999


def _eligible(row):
    url=row['source_url'] or ''
    if row['category']=='hot':
        return url=='route:weibo/search/hot'
    return row['category']=='subscription' and (url.startswith('https://') or feeds.permitted_route(url))


def _sources(c):
    allowed, weibo = set(), set()
    for row in c.execute("""SELECT s.id,s.url AS source_url,s.category,s.enabled,coalesce(o.archived,0) archived
        FROM sources s LEFT JOIN source_options o ON o.id=s.id"""):
        if (row['source_url'] or '').startswith('route:weibo/user/'):
            weibo.add(row['id'])
        if row['enabled'] and not row['archived'] and _eligible(row):
            allowed.add(row['id'])
    return allowed, weibo


def enabled(c,sid):
    allowed, _ = _sources(c)
    return sid in allowed


def _public(url):
    if not isinstance(url,str) or not url:
        return None
    try:
        clean=feeds.public_url(url)
    except ValueError:
        return None
    # 先过滤显式内网地址。下载和每次重定向仍由 VerifiedConnection 验证实际地址。
    try:
        ip=ipaddress.ip_address(urlsplit(clean).hostname)
    except ValueError:
        return clean
    return clean if ip.is_global and not ip.is_multicast else None


def _cover(image,parts):
    # 保留作者指定封面，缺失时兼容仅有 data-src 的延迟配图。
    return _public(image) or next((src for part in parts if (src:=_public(part.get('src')))),None)


def advertise(c,items):
    """列表只传布尔值。按页批量核对来源，避免逐篇查询，不传递图片地址。"""
    if not items:
        return
    allowed,weibo=_sources(c)
    missing={}
    for item in items:
        available=item['source'] in allowed
        item['weibo']=item['source'] in weibo
        if item['weibo'] and item.get('kind')=='video':
            item['cover']=available and bool(feeds.weibo_cover(item.get('image')))
            continue
        item['cover']=available and bool(_public(item.get('image')))
        if available and not item['cover']:
            missing[item['id']]=item
    if missing:
        marks=','.join('?' for _ in missing)
        for row in c.execute(f'SELECT item,CASE WHEN layout="" THEN public_text(item,1) ELSE layout END actual                               FROM rss_layouts WHERE item IN ({marks}) AND instr(actual,?)>0',
                             (*missing,'"src"')):
            missing[row['item']]['cover']=bool(_cover(None,json.loads(row['actual']).get('parts',[])))


def decorate(row,page):
    """相同封面与正文配图在手机共用按设备、文章、修订隔离的缓存。"""
    parts=page.get('parts',[])
    cover=_cover(row['image'],parts)
    if cover:
        for part in parts:
            if part.get('src')==cover:
                part['cover']=True


def resolve(c,key,revision,index):
    """不接收客户端提供的地址。下载前和返回前都按同一套规则验证来源、文章与布局。"""
    if not 0<=index<=COVER:
        return None
    row=c.execute("""SELECT i.title,coalesce(i.body,public_text(i.id,0)) body,i.url,i.image,i.fingerprint,i.kind,
        CASE WHEN r.layout='' THEN public_text(i.id,1) ELSE coalesce(r.layout,'') END layout,s.category,s.url source_url
        FROM items i JOIN sources s ON s.id=i.source
        LEFT JOIN rss_layouts r ON r.item=i.id
        LEFT JOIN source_options o ON o.id=s.id
        WHERE i.id=? AND i.revision=? AND i.active=1 AND s.enabled=1
          AND coalesce(o.archived,0)=0""",(key,revision)).fetchone()
    if not row or not _eligible(row):
        return None
    layout=row['layout']
    if row['fingerprint']!=feeds.content_fingerprint(row['title'],row['body'],row['url'],row['image'],layout):
        return None
    if index==COVER and (cover:=_public(row['image'])):
        if row['kind']=='video' and row['source_url'].startswith('route:weibo/user/'):
            return feeds.weibo_cover(cover) or None
        return cover
    if layout and row['source_url'].startswith('https://'):
        parts=json.loads(layout).get('parts',[])
        if index==COVER:
            return _cover(None,parts)
        if index<len(parts):
            return _public(parts[index].get('src'))
    return None


def mime(blob):
    if blob.startswith(b'\xff\xd8\xff'):
        return 'image/jpeg'
    if blob.startswith(b'\x89PNG\r\n\x1a\n'):
        return 'image/png'
    if blob[:6] in (b'GIF87a',b'GIF89a'):
        return 'image/gif'
    if blob[:4]==b'RIFF' and blob[8:12]==b'WEBP':
        return 'image/webp'
    raise ValueError('image_format')


def download(url):
    for _ in range(4):
        p=urlsplit(feeds.public_url(url))
        conn=feeds.VerifiedConnection(p.hostname, timeout=7, context=ssl.create_default_context())
        try:
            conn.request('GET',p.path+('?' + p.query if p.query else ''),
                         headers={'User-Agent':'PersonalHub/1.0 (RSS reader)','Accept':'image/webp,image/png,image/jpeg,image/gif'})
            reply=conn.getresponse()
            if reply.status in (301,302,303,307,308) and reply.getheader('Location'):
                url=urljoin(url,reply.getheader('Location'))
                continue
            declared=reply.getheader('Content-Length')
            size=int(declared) if declared is not None else None
            if reply.status!=200 or (size is not None and not 0<size<=LIMIT):
                raise ValueError('image_unavailable')
            data=reply.read(LIMIT+1)
            if len(data)>LIMIT or (size is not None and len(data)!=size):
                raise ValueError('image_size')
            return data,mime(data)
        finally:
            conn.close()
    raise ValueError('image_redirects')
