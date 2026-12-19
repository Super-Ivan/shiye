"""异地发送端和接收端共用的 v1 线协议，仅使用标准库。"""
import hashlib
import hmac
import ipaddress
import json
import math
import re
import secrets
import time
from datetime import datetime
from urllib.parse import urlsplit

PATH='/inbox/v1/submit'
LIMIT=512*1024
WINDOW=300
ID=re.compile(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,95}')
KEY=re.compile(r'[0-9a-f]{64}')
LAN_ID=re.compile(r'[a-z][a-z0-9_-]{0,47}')
LAN_TASKS=('topics','ai-projects')


def policy_lan(env):
    """旧部署默认只接收 Hermes。显式启用时仍按接收机的任务策略授权。"""
    mode=env.get('LAN_AGENT_MODE','hermes')
    require(mode in ('hermes','policy'))
    return mode=='policy'


def require(condition):
    if not condition:
        raise ValueError('invalid_payload')


def hermes_endpoint(config):
    """仅解析管理员预设的直连地址。缺省值仅供隔离回环测试。"""
    keys=('HERMES_BIND','HERMES_PORT','HERMES_NETWORK')
    if not any(k in config for k in keys):
        return '127.0.0.1',19546,'127.0.0.1/32'
    require(all(k in config for k in keys))
    host=ipaddress.IPv4Address(config['HERMES_BIND'])
    net=ipaddress.IPv4Network(config['HERMES_NETWORK'])
    port=config['HERMES_PORT']
    require(re.fullmatch(r'[1-9][0-9]{0,4}',port) and 1024<=int(port)<=65535)
    blocks=('127.0.0.1/32','10.0.0.0/8','172.16.0.0/12','192.168.0.0/16')
    require(any(net.subnet_of(ipaddress.IPv4Network(v)) for v in blocks))
    require(host in net and (net.prefixlen>=31 or host not in (net.network_address,net.broadcast_address)))
    return str(host),int(port),str(net)


def unique(pairs):
    obj=dict(pairs)
    require(len(obj)==len(pairs))
    return obj


def loads(raw):
    return json.loads(raw.decode('utf8'),object_pairs_hook=unique)


def encode(obj):
    return json.dumps(obj,ensure_ascii=False,sort_keys=True,separators=(',',':'),allow_nan=False).encode()


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def string(value,size,optional=False,lines=False):
    require(isinstance(value,str) and len(value)<=size and (optional or value.strip()))
    require(not re.search(r'[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]' if lines else r'[\x00-\x1f\x7f]',value))
    return value


def validate(data):
    required={'version','agent_id','task_id','batch_id','published_at','title','items'}
    require(isinstance(data,dict) and required<=data.keys()<=required|{'markdown'})
    require(type(data['version']) is int and data['version']==1)
    for key in ('agent_id','task_id','batch_id'):
        require(ID.fullmatch(string(data[key],96)))
    string(data['title'],180)
    string(data.get('markdown',''),64000,True,True)
    stamp=string(data['published_at'],20)
    require(re.fullmatch(r'20[0-9]{2}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z',stamp))
    published=int(datetime.fromisoformat(stamp[:-1]+'+00:00').timestamp())
    require(isinstance(data['items'],list) and 1<=len(data['items'])<=50)
    seen=set()
    for item in data['items']:
        fields={'id','revision','title','body'}
        require(isinstance(item,dict) and fields<=item.keys()<=fields|{'summary','url','tags','metrics','widget'})
        key=string(item['id'],96)
        require(ID.fullmatch(key) and key not in seen)
        seen.add(key)
        require(type(item['revision']) is int and 1<=item['revision']<=2147483647)
        string(item['title'],240)
        string(item['body'],64000,lines=True)
        string(item.get('summary',''),1000,True,True)
        url=string(item.get('url',''),2048,True)
        if url:
            u=urlsplit(url)
            require(url.startswith('https://') and u.hostname and u.username is None and u.port in (None,443)
                    and not re.search(r'[\s\\]',url))
        tags=item.get('tags',[])
        require(isinstance(tags,list) and len(tags)<=12)
        for tag in tags:
            string(tag,36)
        metrics=item.get('metrics',{})
        require(isinstance(metrics,dict) and len(metrics)<=12)
        for k,v in metrics.items():
            string(k,36)
            require(type(v) in (int,float) and math.isfinite(v) and abs(v)<=10**15)
        require(type(item.get('widget',False)) is bool)
    require(len(encode(data))<=LIMIT)
    return published


def signature(secret,agent,stamp,nonce,raw):
    require(KEY.fullmatch(secret))
    message='\n'.join(('inbox-v1','POST',PATH,agent,stamp,nonce,digest(raw)))
    return hmac.new(bytes.fromhex(secret),message.encode(),'sha256').hexdigest()


def headers(secret,agent,raw,stamp=None,nonce=None):
    stamp=str(int(time.time()) if stamp is None else stamp)
    nonce=nonce or secrets.token_hex(16)
    return {'Content-Type':'application/json','X-Agent-Id':agent,'X-Agent-Time':stamp,
            'X-Agent-Nonce':nonce,'X-Agent-Signature':signature(secret,agent,stamp,nonce,raw)}


def receipt_id(data):
    return digest(encode([data[k] for k in ('agent_id','task_id','batch_id')]))[:32]


def sign_receipt(secret,result):
    unsigned={key:value for key,value in result.items() if key!='proof'}
    return hmac.new(bytes.fromhex(secret),b'inbox-receipt-v1\n'+encode(unsigned),'sha256').hexdigest()


def verify_receipt(secret,result,obj):
    return (isinstance(result,dict) and result.get('receipt_id')==receipt_id(obj)
            and result.get('batch_id')==obj['batch_id'] and result.get('sha256')==digest(encode(obj))
            and isinstance(result.get('proof'),str) and KEY.fullmatch(result['proof']) is not None
            and hmac.compare_digest(result['proof'],sign_receipt(secret,result)))

