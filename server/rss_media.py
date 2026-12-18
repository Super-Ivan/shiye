"""正文配图只按已入库条目和修订读取。外部请求不转发登录态。"""
import ssl
from urllib.parse import urljoin, urlsplit

import feeds

LIMIT = 4_000_000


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
