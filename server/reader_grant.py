"""仅供受信任的本机管理员签发或撤销只读口令，不在 Web 端挂载签发程序。"""
import argparse
import json
import hashlib
import os
from pathlib import Path
import re
import secrets
import sys
import tempfile
import time


def update(folder,label,minutes):
    if not re.fullmatch('[A-Za-z0-9_-]{1,40}',label) or not 0<=minutes<=1440:
        raise ValueError()
    path=folder/'access.json'
    if path.is_symlink():
        raise ValueError()
    now=int(time.time())
    grants=json.loads(path.read_bytes()) if path.exists() else {}
    grants={k:v for k,v in grants.items() if v['expires']>now and k!=label}
    secret=None
    if minutes:
        secret=secrets.token_urlsafe(32)
        grants[label]=dict(expires=now+minutes*60,sha256=hashlib.sha256(secret.encode()).hexdigest())
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        new=Path(tmp)/'grant'
        new.write_text(json.dumps(grants))
        new.chmod(0o600)
        os.replace(new,path)
    return secret


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('folder',type=Path)
    p.add_argument('label')
    p.add_argument('--minutes',type=int,required=True,help='1 至 1440 分钟；填 0 撤销')
    opts=p.parse_args()
    if opts.minutes and not sys.stdout.isatty():
        sys.exit('仅允许受信任的交互终端签发')
    print(update(opts.folder,opts.label,opts.minutes) or '已撤销')

