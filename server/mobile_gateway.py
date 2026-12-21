"""Hub 的独立手机 TLS 监听口。仅由 Gunicorn 的实际套接字决定入口。"""
from collections import deque
import ipaddress
import io
import logging
import os
import re
import threading
import time
from urllib.parse import parse_qsl

from werkzeug.wrappers import Response
import http_networks


PER_MINUTE = 360  # 单进程共用上限，不相信代理提供的来源地址。
_LABEL = r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?'
_ORIGIN = re.compile(rf'https://((?:{_LABEL}\.)+[a-z]{{2,63}})(?::([1-9][0-9]{{0,4}}))?')
_ITEM = r'/api/v1/items/[a-f0-9]{32}'
_ROUTES = {
    'GET': re.compile(rf'/api/v1/(?:session|sources|items|widget/highlights)|{_ITEM}(?:/images/[1-9][0-9]{{0,9}}/(?:0|[1-9][0-9]{{0,3}}))?'),
    'PATCH': re.compile(_ITEM + '/state'),
    'POST': re.compile('/api/v1/cache/check'),
}
_DENIED = {
    'HTTP_COOKIE', 'HTTP_ORIGIN', 'HTTP_REFERER', 'HTTP_TRANSFER_ENCODING', 'HTTP_CONTENT_ENCODING',
    'HTTP_UPGRADE', 'HTTP_PROXY_AUTHORIZATION', 'HTTP_X_ORIGINAL_URL', 'HTTP_X_REWRITE_URL',
    'HTTP_X_HTTP_METHOD_OVERRIDE', 'HTTP_X_HTTP_METHOD', 'HTTP_X_METHOD_OVERRIDE',
    'HTTP_X_FORWARDED_AUTHORIZATION', 'HTTP_X_ORIGINAL_AUTHORIZATION',
}
_SECURE = [('Cache-Control','no-store'), ('X-Content-Type-Options','nosniff'),
           ('Referrer-Policy','no-referrer'), ('Content-Security-Policy',"default-src 'none'; frame-ancestors 'none'")]


def origins():
    """只允许完整 HTTPS 域名，默认端口省略，备用入口不得单独开启。"""
    direct = os.getenv('HUB_MOBILE_DIRECT','')
    backup = os.getenv('HUB_MOBILE_BACKUP','')
    if backup and (not direct or backup == direct):
        raise ValueError('invalid mobile backup')
    for value in (direct, backup):
        if not value:
            continue
        match = _ORIGIN.fullmatch(value)
        if (not match or len(match[1])>253 or match[2]=='443'
                or (match[2] and int(match[2])>65535)):
            raise ValueError('invalid mobile origin')
    return direct, backup


def valid_query(path, raw):
    if not raw:
        return True
    if len(raw)>2048 or not raw.isascii() or re.search(r'%(?![0-9a-fA-F]{2})|[\x00-\x20#\x7f]',raw):
        return False
    try:
        pairs = parse_qsl(raw, keep_blank_values=True, strict_parsing=True, errors='strict', max_num_fields=6)
    except ValueError:
        return False
    args = dict(pairs)
    if len(pairs)!=len(args) or any(not v or re.search(r'[\x00-\x1f\x7f]',v) for v in args.values()):
        return False
    if 'limit' in args and not re.fullmatch('[1-9][0-9]?',args['limit']):
        return False
    if path=='/api/v1/widget/highlights':
        mode = args.get('mode','picks')
        return (args.keys()<={'mode','limit','group_id'} and int(args.get('limit',5))<=30
                and mode in ('latest','picks','group') and (mode=='group')==('group_id' in args)
                and ('group_id' not in args or re.fullmatch('[a-f0-9]{32}',args['group_id'])))
    if path!='/api/v1/items':
        return False
    return (args.keys()<={'filter','source','group','q','limit','cursor'}
            and args.get('filter','all') in ('all','following','video','knowledge','hot','unread','starred')
            and int(args.get('limit',30))<=60 and len(args.get('group',''))<=30 and len(args.get('q',''))<=100
            and ('source' not in args or re.fullmatch(r'[1-9][0-9]{0,17}',args['source']))
            and ('cursor' not in args or re.fullmatch(r'[0-9]{1,18}\.-?[0-9]{1,18}\.[0-9]{1,18}',args['cursor'])))


def _error(code):
    return Response('{"error":"mobile_denied"}', status=code, headers=_SECURE, mimetype='application/json')


def proxy_http():
    mode=os.getenv('HUB_MOBILE_HTTP','0')
    if mode not in ('0','1'):
        raise ValueError('invalid mobile transport')
    return mode=='1'


def public_only():
    return os.getenv('HUB_PUBLIC_ONLY')=='1'


def public_login():
    return (os.getenv('HUB_PUBLIC_LOGIN')=='1' and bool(os.getenv('HUB_PRIMARY_USER'))
            and os.getenv('HUB_PAIRED_ROAM')=='1' and (public_only() or bool(os.getenv('HUB_LOGIN_LAN'))))


CONSOLE='/api/v1/console'
_CONSOLE_POST=re.compile(r'/admin/(?:remember(?:/(?:login|logout|password|revoke))?|accounts(?:/[a-z][a-z0-9_]{2,23})?|invitations(?:/[a-f0-9]{12})?)')
_CONSOLE_GET=re.compile(r'/admin/(?:accounts|source-health|releases(?:/[a-zA-Z0-9_.-]{1,128})?)')


def feature(name):
    return public_login() and os.getenv('HUB_PUBLIC_'+name)=='1'


def _console(env,start,app,origin,method,path,query):
    """Only the browser administrator surface. No generic reverse proxy into LAN routes."""
    local=path[len(CONSOLE):]
    navigation=(method=='GET' and local in ('','/') and env.get('HTTP_SEC_FETCH_MODE')=='navigate')
    if (query or env.get('HTTP_ORIGIN',origin)!=origin
            or env.get('HTTP_X_FORWARDED_PROTO','https').lower()!='https'
            or not navigation and env.get('HTTP_SEC_FETCH_SITE','same-origin') not in ('none','same-origin')):
        return _error(403)(env,start)
    if not local and method=='GET':
        return Response('',status=308,headers={'Location':CONSOLE+'/','Cache-Control':'no-store'})(env,start)
    page=method=='GET' and local in ('/','/app.js','/app.css','/users.js')
    if not page:
        if env.get('HTTP_X_SHIYE_CONSOLE')!='1' or env.get('HTTP_SEC_FETCH_SITE','same-origin')!='same-origin':
            return _error(403)(env,start)
        if method=='GET':
            if not _CONSOLE_GET.fullmatch(local):
                return _error(403)(env,start)
        elif method=='POST':
            if env.get('HTTP_ORIGIN')!=origin or not _CONSOLE_POST.fullmatch(local):
                return _error(403)(env,start)
        else:
            return _error(403)(env,start)
    # Only already configured HTTPS proxy peer and literal host can reach this branch.
    for key in list(env):
        if key.startswith('HTTP_') and key not in ('HTTP_HOST','HTTP_ORIGIN','HTTP_AUTHORIZATION',
                'HTTP_COOKIE','HTTP_SEC_FETCH_SITE'):
            del env[key]
    env.update({'shiye.console':origin,'wsgi.url_scheme':'https','PATH_INFO':local,'SCRIPT_NAME':CONSOLE})
    return app(env,start)


def wrap(app):
    plain=proxy_http()
    if os.getenv('HUB_PUBLIC_LOGIN','0') not in ('0','1'):
        raise ValueError('invalid login mode')
    if public_only():
        if not public_login() or not plain or not origins()[0] or origins()[1]:
            raise ValueError('public-only requires a single signed endpoint')
    elif os.getenv('HUB_PUBLIC_LOGIN')=='1':
        lan=re.fullmatch(r'https://([0-9.]+):([1-9][0-9]{0,4})',os.getenv('HUB_LOGIN_LAN',''))
        if (not public_login() or not origins()[0] or not lan or int(lan[2])>65535 or
                ipaddress.IPv4Address(lan[1]) not in ipaddress.IPv4Network(os.getenv('HUB_NETWORK','127.0.0.1/32'))):
            raise ValueError('invalid public login configuration')
    web=os.getenv('HUB_WEB_HOST','')
    if web:
        host,port=web.split(':')
        addr=ipaddress.IPv4Address(host)
        network=ipaddress.IPv4Network(os.getenv('HUB_NETWORK','127.0.0.1/32'))
        tls_port=int(os.getenv('HUB_PORT','18443'))
        if (addr not in network or not any(network.subnet_of(ipaddress.ip_network(cidr)) for cidr in
                ('127.0.0.1/32','10.0.0.0/8','172.16.0.0/12','192.168.0.0/16'))
                or not 1<=int(port)<=65535 or not 1<=tls_port<=65535 or int(port)==tls_port):
            raise ValueError('invalid LAN web endpoint')
        app_origin=f'https://{addr}:{tls_port}'
    backup=origins()[1]
    allowed = {}
    for key,origin in zip(('DIRECT','BACKUP'),origins()):
        if origin:
            peer=ipaddress.IPv4Address(os.getenv('HUB_MOBILE_'+key+'_PEER','127.0.0.1'))
            if not any(peer in ipaddress.ip_network(net) for net in
                       ('127.0.0.1/32','10.0.0.0/8','172.16.0.0/12','192.168.0.0/16')):
                raise ValueError('invalid mobile proxy peer')
            allowed[origin[8:]]=(origin,str(peer))
    recent = deque()
    lock = threading.Lock()

    # 只记录固定原因类别，不记录地址、路径、请求头值或凭据。每类每分钟最多一次。
    warned={}
    def reject(env,start,reason):
        with lock:
            tick=time.monotonic()
            if tick>=warned.get(reason,0):
                logging.warning('mobile_denied category=%s',reason)
                warned[reason]=tick+60
        return _error(403)(env,start)

    def gateway(env, start):
        env.pop('shiye.mobile',None)
        env.pop('shiye.origin',None)
        env.pop('shiye.web',None)
        env.pop('shiye.lan_app',None)
        env.pop('shiye.extra_http',None)
        env.pop('shiye.connect',None)
        env.pop('shiye.console',None)
        sock = env.get('gunicorn.socket')
        if sock is None and not allowed and not web:
            # 保留未启用远程监听的 Flask 本机测试入口。
            return app(env,start)
        try:
            port = sock.getsockname()[1]
        except (AttributeError, OSError, TypeError, IndexError):
            return _error(403)(env,start)
        if port==8443:
            return app(env,start)
        if port==8445 and web and env.get('wsgi.url_scheme')=='http' and env.get('HTTP_HOST')==web:
            try:
                client=ipaddress.IPv4Address(sock.getpeername()[0])
            except (AttributeError,OSError,TypeError,IndexError,ValueError):
                return _error(403)(env,start)
            if any(str(client)==p for _,p in allowed.values()):
                return _error(403)(env,start)
            env['REMOTE_ADDR']=str(client)
            if client not in network:
                if (env.get('PATH_INFO')=='/inbox/v1/submit'
                        or not any(client in net for net in http_networks.load(network))):
                    return _error(403)(env,start)
                env['shiye.extra_http']=True
            # 仅此固定监听、站点和真实 LAN 对端可进入。应用不使用网页会话。
            path=env.get('PATH_INFO','')
            client_api=env.get('HTTP_X_SHIYE_LAN')=='1' and path.startswith('/api/v1/')
            sender=path=='/inbox/v1/submit' and env.get('HTTP_X_SHIYE_GRANT')
            if client_api or sender:
                if (any(k in env for k in ('HTTP_COOKIE','HTTP_ORIGIN','HTTP_SEC_FETCH_SITE','HTTP_REFERER'))
                        or env.get('HTTP_AUTHORIZATION','').startswith('Admin ')
                        or path in ('/api/v1/connect','/api/v1/deliver','/api/v1/mobile-config')
                        or path.startswith('/api/v1/console')):
                    return _error(403)(env,start)
                env['shiye.lan_app']='http://'+web
            else:
                env['shiye.web']=app_origin
            return app(env,start)
        origin,peer = allowed.get(env.get('HTTP_HOST'),(None,None))
        if port!=8444:
            return reject(env,start,'listener')
        if not origin:
            return reject(env,start,'host')
        if env.get('wsgi.url_scheme')!=('http' if plain else 'https'):
            return reject(env,start,'transport')
        try:
            if sock.getpeername()[0]!=peer:
                return reject(env,start,'peer')
        except (AttributeError,OSError,TypeError,IndexError):
            return reject(env,start,'peer_unknown')
        with lock:
            tick = time.monotonic()
            while recent and recent[0]<=tick-60:
                recent.popleft()
            if len(recent)>=PER_MINUTE:
                return _error(429)(env,start)
            recent.append(tick)
        method, path = env.get('REQUEST_METHOD'), env.get('PATH_INFO','')
        query = env.get('QUERY_STRING','')
        target = path + ('?' + query if query else '')
        opening=public_login() and (method,path) in {
            ('GET','/api/v1/entry'),('POST','/api/v1/connect')}
        delivery=feature('DELIVERY') and method=='POST' and path=='/api/v1/deliver'
        console=feature('CONSOLE') and (path==CONSOLE or path.startswith(CONSOLE+'/'))
        kit=feature('DELIVERY') and method=='GET' and path=='/api/v1/agent-kit.zip'
        opening=opening or delivery or kit
        if not console and not opening and (method not in _ROUTES or not _ROUTES[method].fullmatch(path)):
            return reject(env,start,'route')
        if env.get('SCRIPT_NAME') or env.get('RAW_URI')!=target:
            return reject(env,start,'target')
        # cloudflared 可能为没有正文的 GET 也使用分块回源。只信监听器已解码且
        # 有确定结束标志的输入流。禁止双重长度声明，直连入口仍拒绝传输编码。
        chunked=('HTTP_TRANSFER_ENCODING' in env and origin==backup and plain
                 and env['HTTP_TRANSFER_ENCODING'].lower()=='chunked'
                 and 'CONTENT_LENGTH' not in env and env.get('wsgi.input_terminated') is True)
        for header in sorted(_DENIED):
            if console and header in ('HTTP_COOKIE','HTTP_ORIGIN','HTTP_REFERER'):
                continue
            if header in env and not (chunked and header=='HTTP_TRANSFER_ENCODING'):
                return reject(env,start,header[5:].lower())
        auth_pattern=r'Shiye1 [0-9]{10}\.[a-f0-9]{32}\.[a-f0-9]{64}' if plain else r'Bearer [A-Za-z0-9._~-]{1,256}'
        if opening and ('HTTP_AUTHORIZATION' in env or query):
            return reject(env,start,'entry_fields')
        if not valid_query(path,query):
            return _error(400)(env,start)
        if not console and not opening and not re.fullmatch(auth_pattern,env.get('HTTP_AUTHORIZATION','')):
            return _error(401)(env,start)
        limit=1024*1024 if delivery else 8192
        if chunked:
            try:
                raw=env['wsgi.input'].read(1 if method=='GET' else limit+1)
            except (OSError,ValueError):
                return _error(400)(env,start)
            if len(raw)>limit:
                return _error(413)(env,start)
            env['wsgi.input']=io.BytesIO(raw)
            env['CONTENT_LENGTH']=str(len(raw))
            env.pop('wsgi.input_terminated',None)
        length = env.get('CONTENT_LENGTH') or '0'
        if not re.fullmatch(r'[0-9]{1,7}',length) or int(length)>limit:
            return _error(413)(env,start)
        if method=='GET':
            if int(length):
                return _error(400)(env,start)
        elif not int(length) or not re.fullmatch(r'application/json(?:;\s*charset=utf-8)?',
                                                 env.get('CONTENT_TYPE',''), re.I):
            return _error(415)(env,start)
        if console:
            return _console(env,start,app,origin,method,path,query)
        for key in list(env):
            if key.startswith('HTTP_') and key not in ('HTTP_HOST','HTTP_AUTHORIZATION'):
                del env[key]
        env['shiye.mobile'] = True
        if opening:
            env['shiye.connect']=True
        env['shiye.origin'] = origin

        response = Response.from_app(app,env)
        if 300<=response.status_code<400:
            response.close()
            return _error(502)(env,start)
        for key in list(response.headers.keys()):
            if key.lower() not in ('content-type','content-length','retry-after'):
                response.headers.pop(key,None)
        response.headers.extend(_SECURE)
        return response(env,start)
    return gateway
