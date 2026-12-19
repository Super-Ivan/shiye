"""仅供 NAS 本机执行。身份文件保存在受限目录，终端不输出其内容。"""
import argparse
import json
import os
from pathlib import Path
import secrets
import ssl
import tempfile
import hashlib
import fcntl
import inbox_protocol as wire

from agent_sender import LAN_TARGET,LAN_TASKS,private_json

NAMES={'topics':'Hermes · 选题','ai-projects':'Hermes · AI 项目发现'}


def save(path,record):
    with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
        file=Path(tmp)/'new'
        file.write_text(json.dumps(record,ensure_ascii=False),encoding='utf8')
        file.chmod(0o600)
        os.replace(file,path)


def manage(base,action,task=None,trial=False,*,agent='hermes',name=None):
    legacy=agent=='hermes'
    wire.require(wire.LAN_ID.fullmatch(agent) and (legacy or not trial))
    wire.require(action in ('init','status','enable','disable','remove','allow','rotate','profile'))
    if action in ('allow','remove') or (action=='profile' and not legacy):
        wire.require(task and (task in LAN_TASKS if legacy else wire.LAN_ID.fullmatch(task)))
    if not legacy and action=='allow':
        wire.string(name,60)
    folder=base/('trial-policy' if trial else 'policy')
    private=base/'private'
    config=folder/'agents.json'
    identity=private/(('trial.json' if trial else 'hermes.json') if legacy else f'agent-{agent}.json')
    for directory in [base,folder,private]:
        if directory.is_symlink() or directory.stat().st_mode & 0o077:
            raise RuntimeError('private directory required')
    with os.fdopen(os.open(private/'lock',os.O_WRONLY|os.O_CREAT|os.O_APPEND|os.O_NOFOLLOW,0o600),'a') as lock:
        fcntl.flock(lock,fcntl.LOCK_EX)
        wire.require(not config.is_symlink() and not identity.is_symlink())
        records=private_json(config) if config.exists() else {}
        def commit():
            keys=[record['key'] for record in records.values()]
            wire.require(len(keys)==len(set(keys)) and all(wire.KEY.fullmatch(k) for k in keys))
            save(config,records)
        if action=='init':
            if identity.exists() or agent in records:
                raise RuntimeError('already provisioned')
            secret=secrets.token_hex(32)
            wire.require(all(x['key']!=secret for x in records.values()))
            spec=dict(key=secret,enabled=trial,tasks={})
            if legacy:
                spec['tasks']={k:dict(name=NAMES[k],widget=False,mail=False) for k in LAN_TASKS}
            else:
                spec['lan']=True
            records[agent]=spec
            save(identity,dict(agent_id=agent,origin=LAN_TARGET,key=secret))
        else:
            spec=records[agent]
            wire.require(legacy or spec.get('lan') is True)
            if action=='rotate':
                spec['enabled']=False
                commit()
                secret=secrets.token_hex(32)
                wire.require(all(x['key']!=secret for x in records.values()))
                spec['key']=secret
                save(identity,dict(agent_id=agent,origin=LAN_TARGET,key=secret))
            elif action=='disable':
                spec['enabled']=False
            elif action=='enable':
                current=private_json(identity)
                if (current.get('origin')!=LAN_TARGET or current.get('agent_id')!=agent or
                        not secrets.compare_digest(current['key'],spec['key'])):
                    raise RuntimeError('identity mismatch')
                wire.require(legacy or spec['tasks'])
                spec['enabled']=True
            elif action=='remove':
                spec['tasks'].pop(task,None)
                if not legacy and not spec['tasks']:
                    spec['enabled']=False
            elif action=='allow':
                spec['tasks'].setdefault(task,{}).update(
                    name=NAMES[task] if legacy else name,widget=False,mail=False)
            elif action=='profile':
                if not legacy:
                    wire.require(task in spec['tasks'])
                profile(base,agent,task)
        if action not in ('status','profile'):
            commit()
        print('enabled',spec['enabled'],'tasks',','.join(sorted(spec['tasks'])))


def profile(base,agent='hermes',task=None):
    pem=(base/'tls/lan.crt').read_text(encoding='ascii')
    wire.require('PRIVATE KEY' not in pem and pem.count('BEGIN CERTIFICATE')==1)
    fingerprint=hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest()
    data=dict(origin=LAN_TARGET,agent_id=agent,certificate=pem,sha256=fingerprint)
    if agent=='hermes':
        save(base/'hermes-lan.json',dict(data,tasks=LAN_TASKS))
    else:
        save(base/'private'/f'profile-{agent}.{task}.json',dict(data,kind='agent-lan-v1',tasks=[task]))
    print('certificate sha256',fingerprint)


if __name__=='__main__':
    os.umask(0o077)
    p=argparse.ArgumentParser()
    p.add_argument('action',choices=['init','status','enable','disable','remove','allow','rotate','profile'])
    p.add_argument('--agent',default='hermes')
    p.add_argument('--task')
    p.add_argument('--name',help='新任务在拾页中显示的名称')
    p.add_argument('--trial',action='store_true')
    a=p.parse_args()
    try:
        if a.action=='profile' and a.agent=='hermes':
            profile(Path.cwd())
        else:
            manage(Path.cwd(),a.action,a.task,a.trial,agent=a.agent,name=a.name)
    except (ValueError,KeyError,TypeError,RuntimeError,OSError):
        p.exit(1,'操作未完成，请检查身份、任务、名称、权限和策略。轮换中断时请先核对启用状态。\n')

