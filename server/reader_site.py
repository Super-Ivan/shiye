"""受限阅读和播放入口。不导入 Hub，不接触主库、配对或投递身份。"""
from collections import deque
import hashlib
import hmac
import http.client
import json
import os
from pathlib import Path
import re
import threading
import time
from flask import Flask,Response,request,send_from_directory

MEDIA=re.compile(r'/radio/audio/guide-[0-3]')
DETAIL=re.compile(r'/api/v1/items/([0-9a-f]{32})')
PUBLIC={'/reader/':'index.html','/reader/app.js':'app.js','/reader/style.css':'style.css'}
PLAY={'/radio/','/radio/app.js','/radio/style.css','/radio/programs'}


def audio(port,host,path):
    headers={'Host':host}
    for key in ['Origin','Range','Sec-Fetch-Site']:
        if key in request.headers:
            headers[key]=request.headers[key]
    cookies=request.cookies.getlist('__Secure-radio-listen')
    if cookies:
        if len(cookies)!=1 or not re.fullmatch(r'[\w-]{43}',cookies[0],re.ASCII):
            return '',403
        headers['Cookie']='__Secure-radio-listen='+cookies[0]
    body=None
    if request.method=='POST':
        if request.mimetype!='application/json' or not request.content_length or request.content_length>256:
            return '',400
        headers['Content-Type']='application/json'
        body=request.get_data()
    conn=http.client.HTTPConnection('127.0.0.1',port,timeout=8)
    try:
        conn.request(request.method,path,body,headers)
        upstream=conn.getresponse()
        data=upstream.read(16*1024*1024+1)
        if len(data)>16*1024*1024:
            return '',502
        response=Response(data,status=upstream.status)
        for key in ('Content-Type','Content-Length','Content-Range','Accept-Ranges','Content-Security-Policy'):
            if upstream.getheader(key):
                response.headers[key]=upstream.getheader(key)
        if path=='/radio/session' and upstream.getheader('Set-Cookie','').startswith('__Secure-radio-listen='):
            response.headers['Set-Cookie']=upstream.getheader('Set-Cookie')
        return response
    finally:
        conn.close()


def application(folder,host,peer='127.0.0.1',radio_port=None,snapshots=None):
    app=Flask(__name__,static_folder=None)
    app.config['MAX_CONTENT_LENGTH']=256
    failures=deque()
    lock=threading.Lock()

    @app.errorhandler(Exception)
    def unavailable(exc):
        return {'error':'unavailable'},503

    @app.after_request
    def protect(r):
        r.headers['Cache-Control']='private, no-store'
        r.headers['Referrer-Policy']='no-referrer'
        r.headers['X-Content-Type-Options']='nosniff'
        r.headers.setdefault('Content-Security-Policy',"default-src 'none'; style-src 'self'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'")
        return r

    @app.before_request
    def route():
        path=request.path
        origin=request.headers.get('Origin')
        if (request.host!=host or request.remote_addr!=peer or request.environ.get('RAW_URI')!=path
                or request.query_string or request.content_encoding or request.headers.get('Transfer-Encoding')
                or origin is not None and origin!='https://'+host
                or request.method!='POST' and request.content_length):
            return '',403
        if path.startswith('/radio/') and radio_port:
            if 'Authorization' in request.headers:
                return '',403
            if ((request.method=='GET' and path in PLAY)
                or (request.method in ('POST','DELETE') and path=='/radio/session' and origin=='https://'+host)
                or (request.method in ('GET','HEAD') and MEDIA.fullmatch(path))):
                return audio(radio_port,host,path)
            return '',404
        if request.method!='GET':
            return '',403
        if path in PUBLIC:
            return send_from_directory('reader',PUBLIC[path])
        detail=DETAIL.fullmatch(path)
        if not detail and path!='/api/v1/items':
            return '',404
        with lock:
            tick=time.monotonic()
            while failures and failures[0]<tick-60:
                failures.popleft()
            if len(failures)>=60:
                return '',429
            token=request.headers.get('Authorization','')
            grant=folder/'access.json'
            grants=json.loads(grant.read_bytes()) if grant.is_file() and not grant.is_symlink() else {}
            fingerprint=hashlib.sha256(token[7:].encode()).hexdigest()
            expiry=max((g['expires'] for g in grants.values() if hmac.compare_digest(g['sha256'],fingerprint)),default=0)
            if not re.fullmatch('Bearer [A-Za-z0-9_-]{43}',token) or expiry<=int(time.time()):
                failures.append(tick)
                return '',401
        snapshot=(snapshots or folder)/'reader.json'
        if snapshot.is_symlink() or snapshot.stat().st_size>12*1024*1024:
            return '',503
        data=json.loads(snapshot.read_bytes())
        now=int(time.time())
        if data['version']!=1 or not now<min(data['expires'],expiry) or data['expires']>now+900:
            return '',503
        if detail:
            for item in data['items']:
                if item['id']==detail[1]:
                    return item
            return '',404
        keys=('id','title','published','revision','source_name')
        return {'items':[{k:item[k] for k in keys} for item in data['items']],'next':None,
                'expires':min(expiry,data['expires']),'ttl':min(expiry,data['expires'])-now}
    return app


def site():
    return application(Path('/public-data'),os.environ['READER_HOST'],os.environ['READER_PEER'],
                       int(os.environ['PLAYER_PORT']) if 'PLAYER_PORT' in os.environ else None,
                       Path(os.environ.get('READER_SNAPSHOTS','/public-data')))

