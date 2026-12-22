"""可信 HTTP 附加网段配置。基础网段一直由部署配置保留。"""
import ipaddress
import json
import os
import tempfile

import store

PRIVATE=tuple(ipaddress.IPv4Network(value) for value in ('10.0.0.0/8','172.16.0.0/12','192.168.0.0/16'))


def parse(base,values):
    if not isinstance(values,list) or len(values)>32:
        raise ValueError()
    networks=[]
    for value in values:
        if not isinstance(value,str) or len(value)>18:
            raise ValueError()
        net=ipaddress.IPv4Network(value)
        if (str(net)!=value or not any(net.subnet_of(parent) for parent in PRIVATE)
                or net.overlaps(base) or any(net.overlaps(other) for other in networks)):
            raise ValueError()
        networks.append(net)
    return networks


def directory():
    # 多用户部署的主库目录也供隔离投递器挂载，不在该目录新建管理文件。
    return store.account_root() or store.DATA


def load(base):
    try:
        path=directory()/'http-networks.json'
        if not path.exists():
            path=store.DATA/'http-networks.json'
        data=json.loads(path.read_text(encoding='utf8'))
        if isinstance(data,dict) and data.get('base')==str(base):
            return parse(base,data.get('networks'))
    except (OSError,ValueError):
        pass
    return []


def describe(base):
    return dict(base=str(base),networks=[str(net) for net in load(base)])


def save(base,data):
    if not isinstance(data,dict) or set(data)!={'base','previous','networks'}:
        raise ValueError()
    networks=parse(base,data['networks'])
    if data['base']!=str(base) or data['previous']!=describe(base)['networks']:
        return None
    result=dict(base=str(base),networks=[str(net) for net in networks])
    temp=None
    try:
        with tempfile.NamedTemporaryFile(dir=directory(),delete=False) as f:
            temp=f.name
            f.write(json.dumps(result).encode('ascii'))
            f.flush()
            os.fsync(f.fileno())
        os.replace(temp,directory()/'http-networks.json')
    finally:
        if temp and os.path.exists(temp):
            os.unlink(temp)
    return result
