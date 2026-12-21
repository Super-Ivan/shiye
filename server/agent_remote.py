"""公网个人投递。代理只接触 TLS 记录，Hub 身份来自已经核对的连接配置。"""
import base64
import hmac
import http.client
import re
import ssl

import inbox_protocol as wire


_LABEL=r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?'
_ORIGIN=re.compile(rf'https://((?:{_LABEL}\.)+[a-z]{{2,63}})(?::([1-9][0-9]{{0,4}}))?')
PATH='/api/v1/deliver'
LIMIT=1024*1024


def origin(value):
    match=_ORIGIN.fullmatch(value) if isinstance(value,str) else None
    wire.require(match and len(match[1])<=253 and match[2]!='443' and int(match[2] or 443)<=65535)
    return match[1],int(match[2] or 443)


def _exchange(conn,site,context,der,hostname,grant,raw,headers):
    incoming,outgoing=ssl.MemoryBIO(),ssl.MemoryBIO()
    tls=context.wrap_bio(incoming,outgoing,server_hostname=hostname)
    channel=''

    def pump():
        nonlocal channel
        wire.require(outgoing.pending)
        body=wire.encode({'channel':channel,'data':base64.b64encode(outgoing.read()).decode('ascii')})
        wire.require(len(body)<=LIMIT)
        conn.request('POST',PATH,body,{'Content-Type':'application/json','Cache-Control':'no-store'})
        response=conn.getresponse()
        if response.status!=200:
            return (response.status if response.status>=400 else 403),b''
        wire.require(response.getheader('Content-Type','').split(';')[0].strip()=='application/json')
        encoded=response.read(131073)
        wire.require(len(encoded)<=131072)
        packet=wire.loads(encoded)
        wire.require(isinstance(packet,dict) and set(packet)=={'channel','data'}
                     and isinstance(packet['channel'],str) and len(packet['channel'])<=128
                     and isinstance(packet['data'],str))
        channel=packet['channel']
        incoming.write(base64.b64decode(packet['data'],validate=True))

    for _ in range(8):
        try:
            tls.do_handshake()
        except ssl.SSLWantReadError:
            failed=pump()
            if failed:
                return failed
        else:
            if outgoing.pending:
                failed=pump()
                if failed:
                    return failed
            break
    else:
        raise ValueError('incomplete handshake')
    if not hmac.compare_digest(tls.getpeercert(binary_form=True),der):
        raise ssl.SSLError('unexpected endpoint certificate')
    ready=wire.loads(tls.read(4096))
    wire.require(channel and isinstance(ready,dict) and ready.get('origin')==site
                 and ready.get('ready') is True and ready.get('delivery')==1)
    # 已准备好写入正文后切线会造成重复提交，下面的失败只交回原队列。
    frame=wire.encode({'grant':grant,'headers':headers,'body':base64.b64encode(raw).decode('ascii')})+b'\n'
    wire.require(tls.write(frame)==len(frame))
    failed=pump()
    if failed:
        return failed
    wire.require(not channel)
    reply=tls.read(8193)
    wire.require(len(reply)<=8192 and reply.endswith(b'\n'))
    result=wire.loads(reply)
    wire.require(isinstance(result,dict))
    if 'error' in result:
        code=result.get('status',400)
        wire.require(type(code) is int and 400<=code<=599)
        return code,reply
    # 和原投递通道共用发件箱中的签名回执核验。
    return 200,reply


def transport(profile,config,context,der,hostname):
    primary=config.get('remote_origin')
    backup=config.get('remote_backup','')
    wire.require(isinstance(backup,str) and backup!=primary)
    sites=[(site,origin(site)) for site in ([primary,backup] if backup else [primary])]
    if primary==config['origin'] and not backup:
        # 单一公网入口不披露内网地址。内层凭固定的 DER 核实 Hub 身份，
        # OpenSSL 继续核验证书链及有效期，外层独立按系统 CA 和域名核验。
        wire.require(context.verify_mode==ssl.CERT_REQUIRED and der)
        context.check_hostname=False
    outer=ssl.create_default_context()
    outer.minimum_version=ssl.TLSVersion.TLSv1_2

    def send(raw,headers):
        wire.require(len(raw)<=wire.LIMIT)
        data=wire.loads(raw)
        if data.get('agent_id')!=profile['agent'] or data.get('task_id')!=profile['task']:
            return 403,b''
        for site,(host,port) in sites:
            conn=http.client.HTTPSConnection(host,port,context=outer,timeout=15)
            try:
                try:
                    conn.connect()
                except ssl.SSLError:
                    raise
                except OSError:
                    if site==primary and backup:
                        continue
                    raise
                return _exchange(conn,site,context,der,hostname,profile['grant'],raw,headers)
            finally:
                conn.close()
    return send
