"""One authenticated reader login inside a bounded, short-lived TLS session.

Public proxies transport TLS records only. No plaintext credentials, device tokens or
site configuration are accepted on this route. The existing TLS key stays on Hub.
"""
import base64
import json
import secrets
import ssl
import threading
import time
from collections import deque
from functools import lru_cache

_sessions={}
_starts=deque()
_guard=threading.Lock()


@lru_cache(maxsize=1)
def context():
    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version=ssl.TLSVersion.TLSv1_2
    ctx.num_tickets=0
    ctx.options |= ssl.OP_NO_TICKET
    ctx.load_cert_chain('/tls/hub.crt','/tls/hub.key')
    return ctx


def frame(payload):
    return json.dumps(payload,separators=(',',':'),ensure_ascii=False).encode()+b'\n'


class Channel:
    def __init__(self,origin,now):
        self.origin=origin
        self.started=now
        self.deadline=now+35
        self.input,self.output=ssl.MemoryBIO(),ssl.MemoryBIO()
        self.tls=context().wrap_bio(self.input,self.output,server_side=True)
        self.ready=False
        self.steps=0
        self.body=bytearray()

    def feed(self,raw):
        self.input.write(raw)
        self.steps+=1
        if self.steps>10:
            raise ValueError()
        try:
            if not self.ready:
                self.tls.do_handshake()
                self.ready=True
                self.tls.write(frame({'origin':self.origin,'ready':True}))
            while True:
                buf=self.tls.read(4096)
                if not buf:
                    raise ValueError()
                self.body.extend(buf)
                if len(self.body)>4096:
                    raise ValueError()
                if self.body.endswith(b'\n'):
                    data=json.loads(bytes(self.body).decode('utf8'))
                    if not isinstance(data,dict) or set(data) not in (
                            {'username','password'},{'username','password','invite'},
                            {'credential','method','path','body'}):
                        raise ValueError()
                    return data
        except ssl.SSLWantReadError:
            return None


def exchange(origin,data,login):
    if set(data)!={'channel','data'} or not all(isinstance(v,str) for v in data.values()):
        raise ValueError()
    channel=data['channel']
    raw=base64.b64decode(data['data'],validate=True)
    if not raw or len(raw)>6000:
        raise ValueError()
    with _guard:
        now=time.monotonic()
        for key in [k for k,v in _sessions.items() if v.deadline<=now]:
            del _sessions[key]
        if channel:
            session=_sessions.pop(channel,None)
            if not session or session.origin!=origin:
                raise ValueError()
        else:
            while _starts and _starts[0]<=now-60:
                _starts.popleft()
            if len(_starts)>=40 or len(_sessions)>=20:
                return {'error':'slow_down'},429
            _starts.append(now)
            session=Channel(origin,now)
        try:
            credentials=session.feed(raw)
        except (ssl.SSLError,UnicodeError,RecursionError):
            raise ValueError() from None
        if credentials is None:
            channel=secrets.token_urlsafe(24)
            _sessions[channel]=session
            return {'channel':channel,'data':base64.b64encode(session.output.read()).decode()}
    # A single-use channel is consumed before any password verification.
    result=login(credentials)
    # 已授权的单次阅读也需 TLS 握手。成功后归还该次匿名握手名额，
    # 失败、登录和未完成的握手仍计费。网关总预算及并发上限保持不变。
    if ('credential' in credentials and 'error' not in result
            and credentials['path'].startswith('account/')):
        with _guard:
            if session.started in _starts:
                _starts.remove(session.started)
    encoded=frame(result)
    # 中文长文可能同时包含正文和结构化图文。仅对通过鉴权的阅读响应增加空间。
    path=credentials.get('path','')
    large=isinstance(path,str) and (path=='account/sources' or path.startswith('account/items/'))
    if len(encoded)>(2*1024*1024 if large else 700000):
        encoded=frame({'error':'response_limit','status':413})
    session.tls.write(encoded)
    return {'channel':'','data':base64.b64encode(session.output.read()).decode()}
