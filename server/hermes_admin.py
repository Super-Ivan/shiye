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

from agent_sender import LAN_TARGET,LAN_TASKS,private_json

NAMES={'topics':'Hermes · 选题','ai-projects':'Hermes · AI 项目发现'}


def save(path,record):
    with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
        file=Path(tmp)/'new'
        file.write_text(json.dumps(record,ensure_ascii=False),encoding='utf8')
        file.chmod(0o600)
        os.replace(file,path)


def manage(base,action,task=None,trial=False):
    folder=base/('trial-policy' if trial else 'policy')
    identity=base/'private'/('trial.json' if trial else 'hermes.json')
    config=folder/'agents.json'
    for directory in [base,folder,identity.parent]:
        if directory.is_symlink() or directory.stat().st_mode & 0o077:
            raise RuntimeError('private directory required')
    with (base/'private'/'lock').open('a') as lock:
        fcntl.flock(lock,fcntl.LOCK_EX)
        if action=='init':
            if identity.exists() or config.exists():
                raise RuntimeError('already provisioned')
            secret=secrets.token_hex(32)
            save(identity,dict(agent_id='hermes',origin=LAN_TARGET,key=secret))
            spec=dict(key=secret,enabled=trial,tasks={
                k:dict(name=NAMES[k],widget=False,mail=False) for k in LAN_TASKS})
        else:
            spec=private_json(config)['hermes']
            if action=='rotate':
                spec['enabled']=False
                save(config,{'hermes':spec})
                spec['key']=secrets.token_hex(32)
                save(identity,dict(agent_id='hermes',origin=LAN_TARGET,key=spec['key']))
            elif action=='disable':
                spec['enabled']=False
            elif action=='enable':
                current=private_json(identity)
                if (current.get('origin')!=LAN_TARGET or current.get('agent_id')!='hermes' or
                        not secrets.compare_digest(current['key'],spec['key'])):
                    raise RuntimeError('identity mismatch')
                spec['enabled']=True
            elif action=='remove':
                spec['tasks'].pop(task,None)
            elif action=='allow':
                spec['tasks'][task]=dict(name=NAMES[task],widget=False,mail=False)
        if action!='status':
            save(config,{'hermes':spec})
        print('enabled',spec['enabled'],'tasks',','.join(sorted(spec['tasks'])))


def profile(base):
    pem=(base/'tls/lan.crt').read_text(encoding='ascii')
    fingerprint=hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest()
    save(base/'hermes-lan.json',dict(origin=LAN_TARGET,agent_id='hermes',tasks=LAN_TASKS,
                                     certificate=pem,sha256=fingerprint))
    print('certificate sha256',fingerprint)


if __name__=='__main__':
    os.umask(0o077)
    p=argparse.ArgumentParser()
    p.add_argument('action',choices=['init','status','enable','disable','remove','allow','rotate','profile'])
    p.add_argument('--task',choices=LAN_TASKS)
    p.add_argument('--trial',action='store_true')
    a=p.parse_args()
    if a.action in ('allow','remove') and not a.task:
        p.error('task required')
    if a.action=='profile':
        profile(Path.cwd())
    else:
        manage(Path.cwd(),a.action,a.task,a.trial)

