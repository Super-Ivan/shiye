"""只转交固定提交路径，未挂载策略、Hub 数据、证书或后台。"""
from collections import deque
import http.client
import ipaddress
import os
import re
import socket
import threading
import time

from flask import Flask,request,Response
import inbox_protocol as wire


class LocalWriter(http.client.HTTPConnection):
    def connect(self):
        self.sock=socket.socket(socket.AF_UNIX,socket.SOCK_STREAM)
        self.sock.settimeout(self.timeout)
        self.sock.connect('/handoff/inbox.sock')


def forward(headers,raw):
    conn=LocalWriter('writer.internal',timeout=8)
    try:
        conn.request('POST',wire.PATH,raw,headers)
        r=conn.getresponse()
        data=r.read(4097)
        if len(data)>4096 or r.status not in (200,201,400,401,403,409,413,415,429,503):
            raise ValueError()
        if not isinstance(wire.loads(data),dict):
            raise ValueError()
        return Response(data,status=r.status,mimetype='application/json')
    finally:
        conn.close()


def application(host,peer,submit=forward,*,lan=False):
    app=Flask(__name__,static_folder=None)
    multi=lan and wire.policy_lan(os.environ)
    peer=ipaddress.ip_network(peer)
    if not peer.is_private or (not lan and peer.num_addresses!=1):
        raise ValueError('private peer required')
    app.config['MAX_CONTENT_LENGTH']=wire.LIMIT
    recent=deque()
    guard=threading.Lock()

    @app.after_request
    def private(r):
        r.headers['Cache-Control']='no-store'
        return r

    @app.errorhandler(Exception)
    def unavailable(exc):
        return {'error':'unavailable'},503

    @app.before_request
    def check():
        if (request.method!='POST' or request.host!=host or not request.remote_addr or
            ipaddress.ip_address(request.remote_addr) not in peer or request.path!=wire.PATH or
            request.environ.get('RAW_URI')!=wire.PATH or request.query_string or
            any(k in request.headers for k in ('Authorization','Cookie','Origin','Transfer-Encoding','X-HTTP-Method-Override'))):
            return {'error':'denied'},403
        if lan and (not request.is_secure or any(
                k.lower().startswith(('forwarded','x-forwarded-','cf-','x-real-ip')) for k in request.headers.keys())):
            return {'error':'denied'},403
        if request.mimetype!='application/json' or request.content_encoding:
            return {'error':'json_required'},415
        if not request.content_length or request.content_length>wire.LIMIT:
            return {'error':'size'},413
        with guard:
            tick=time.monotonic()
            while recent and recent[0]<=tick-60:
                recent.popleft()
            if len(recent)>=120:
                return {'error':'busy'},429
            recent.append(tick)
        # 只从直连地址判定上游。不会将外部代理头、Access 令牌或来源地址交给入库进程。
        headers={'Content-Type':'application/json'}
        for name,pattern in [('Id',wire.ID),('Time',r'[0-9]{10}'),('Nonce',r'[a-f0-9]{32}'),('Signature',wire.KEY)]:
            key='X-Agent-'+name
            value=request.headers.get(key,'')
            if not re.fullmatch(pattern,value):
                return {'error':'unauthorized'},401
            headers[key]=value
        if lan and headers['X-Agent-Id']!='hermes' and not (
                multi and wire.LAN_ID.fullmatch(headers['X-Agent-Id'])):
            return {'error':'unauthorized'},401
        return submit(headers,request.get_data())
    return app


def edge():
    return application(os.environ['INBOX_HOST'],os.environ['INBOX_PEER'])


def hermes():
    host,port,network=wire.hermes_endpoint(os.environ)
    return application(f'{host}:{port}',network,lan=True)

