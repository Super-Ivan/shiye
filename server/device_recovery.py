"""只在已核验密码的登录事务中置换一个本人过期的远程设备。"""
import hmac
import json
import re
import secrets

from flask import request

import feeds
import mobile_access
import mobile_gateway
import store


_key=secrets.token_bytes(32)
_stale={'error':'reclaim_stale','status':409}


def check(c,data,remote,full):
    """调用方在 BEGIN IMMEDIATE 中继续发新授权。任何后续异常均回滚删除。"""
    confirming='reclaim' in data
    if not full:
        return _stale.copy() if confirming else None
    blocked={'error':'device_limit','status':429}
    if 'invite' in data or not mobile_gateway.origins()[0]:
        return _stale.copy() if confirming else blocked
    issued=now=store.now()
    if confirming:
        ticket=data['reclaim']
        if not isinstance(ticket,str) or not re.fullmatch(r'[0-9]{1,12}\.[a-f0-9]{64}',ticket):
            return _stale.copy()
        issued=int(ticket.split('.')[0])
        if not 0<=now-issued<300:
            return _stale.copy()
    # 整份选择绑定账号、线路和设备清单。任一设备更换、重命名或续期都要重新选择。
    devices=c.execute("""SELECT d.key,d.created,coalesce(n.name,'') name,g.expires,g.binding,
        g.salt,g.sources,g.direct_hash,g.backup_hash FROM devices d
        LEFT JOIN device_names n ON n.key=d.key LEFT JOIN mobile_grants g ON g.device=d.key
        ORDER BY d.created,d.key""").fetchall()
    if len(devices)!=32:
        return _stale.copy() if confirming else blocked
    transport='remote' if remote else 'https' if request.is_secure else 'http'
    snapshot=feeds.digest(json.dumps([store.space.get(),transport,issued,[tuple(d) for d in devices]]))
    options=[]
    for d in devices:
        key=d['key']
        if not (d['direct_hash'] and d['expires'] and 0<d['expires']<=issued
                and mobile_access.password_device(c,key) and mobile_access.route_info(c,key)['route_state']=='expired'):
            continue
        signature=hmac.digest(_key,(snapshot+key).encode(),'sha256').hex()
        expected=f'{issued}.{signature}'
        if confirming:
            if hmac.compare_digest(ticket,expected):
                c.execute('DELETE FROM devices WHERE key=?',(key,))
                return None
        else:
            options.append(dict(id=feeds.digest('device:'+key)[:16],name=d['name'],created=d['created'],
                                expires=d['expires'],ticket=expected))
    if confirming:
        return _stale.copy()
    if options:
        blocked['expired_devices']=options
    return blocked
