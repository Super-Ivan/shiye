import secrets
from snapshots import snapshot
import sys
from pathlib import Path
from store import now, db, init
from feeds import digest
import store

def make_code(*,with_id=False):
    code=f'{secrets.randbelow(100000000):08d}'
    issuance=secrets.randbits(63)
    with db(True) as c:
        c.execute('DELETE FROM pairing')
        c.execute('INSERT INTO pairing(rowid,key,expires,tries) VALUES(?,?,?,5)',(issuance,digest(code),now()+600))
    return (code,issuance) if with_id else code

if __name__ == '__main__':
    task=sys.argv[1]
    if task in ('backup-offsite','prepare-offsite'):
        import json,offsite
        if task=='backup-offsite' and len(sys.argv)==2:
            result=offsite.export()
        elif task=='prepare-offsite' and len(sys.argv)==5:
            result=offsite.prepare(*sys.argv[2:])
        else:
            raise SystemExit('backup-offsite | prepare-offsite <name> <latest-guard-sha256> <manifest-sha256>')
        print(json.dumps(result))
        sys.exit(0)
    if task not in ('prepare-all','inspect-legacy','backup-guard'):
        init()
    if task=='pair':
        print(make_code())
    elif task=='reset-admin':
        import browser_auth
        import getpass
        if not sys.stdin.isatty():
            sys.exit('请在 Hub 容器交互终端重置。')
        value=getpass.getpass('新管理口令（至少 6 个字符） ')
        if value!=getpass.getpass('请再次输入 '):
            sys.exit('两次输入不一致。')
        if store.primary_user()!='admin':
            with store.use(store.primary_user()):
                if browser_auth.check(value,browser_auth.credential()):
                    sys.exit('管理密码须与阅读密码不同。')
        try:
            browser_auth.replace(value)
        except ValueError:
            sys.exit('请输入 6 至 256 个字符，首尾不要留空格。')
        browser_auth.save({})
        if store.primary_user()=='admin':
            with db(True) as c:
                c.execute('DELETE FROM pairing')
        print('已重置管理口令，已配对设备保留。')
    elif task=='show-initial':
        import browser_auth
        record=browser_auth.credential()
        if record.startswith(browser_auth.PREFIX):
            print('已设置个人口令，无法显示。可在 Hub 容器交互终端执行 python manage.py reset-admin。')
        else:
            print(record)
    elif task=='init-admin':
        import os
        with os.fdopen(os.open(store.DATA/'admin',os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600),'w') as f:
            f.write(secrets.token_urlsafe(24)+'\n')
    elif task=='revoke-all':
        with db(True) as c:
            c.execute('DELETE FROM devices')
            c.execute('DELETE FROM pairing')
    elif task=='backup':
        path=Path('/backups') / f'hub-{now()}.sqlite'
        print(snapshot(path))
    elif task=='backup-all':
        import snapshots
        print(snapshots.household())
    elif task=='backup-guard':
        import snapshots,recovery_guard
        print(recovery_guard.export(snapshots.BACKUPS/f'guard-{now()}.sqlite'))
    elif task in ('prepare-all','inspect-legacy'):
        import snapshots,re
        if len(sys.argv) not in ((3,5) if task=='prepare-all' else (3,)) or not re.fullmatch('household-[0-9]+',sys.argv[2]):
            raise SystemExit(task+' household-<timestamp>')
        if task=='inspect-legacy':
            print('仅校验文件和库结构，未验证站点与注销决定，禁止直接切换。库数',
                  snapshots.inspect_legacy(snapshots.BACKUPS/sys.argv[2]))
            sys.exit(0)
        target=snapshots.BACKUPS/('staged-'+sys.argv[2])
        options={}
        if len(sys.argv)==5:
            if not re.fullmatch('guard-[0-9]+[.]sqlite',sys.argv[3]) or not re.fullmatch('[a-f0-9]{64}',sys.argv[4]):
                raise SystemExit('prepare-all household-<timestamp> guard-<timestamp>.sqlite <latest-sha256>')
            options=dict(guard=snapshots.BACKUPS/sys.argv[3],expected_guard_sha256=sys.argv[4])
        count=snapshots.prepare(snapshots.BACKUPS/sys.argv[2],target,**options)
        print('已恢复到独立目录',target.name,'库数',count,'未切换服务')
    else:
        raise SystemExit('pair | init-admin | reset-admin | show-initial | revoke-all | backup | backup-all | backup-guard | inspect-legacy | prepare-all')

