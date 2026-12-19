"""个人授权仅由 Hub 处理，独立接收器不需要任何账号目录或密钥。"""
import hmac
import os
from pathlib import Path
import re
import secrets
import sqlite3
import tempfile

import accounts
import inbox
import inbox_protocol as wire
import quota
import store

PREFIX='local:personal-agent:'
_ID=re.compile('[0-9a-f]{32}')
MAX_ACTIVE=16


def _master(create=False):
    root=store.account_root()
    if not root:
        return None
    file=root/'.agent-master'
    if create and not file.exists():
        # 与账号库同文件系统。硬链接只发布完整文件，并发首次签发绝不覆盖。
        with tempfile.TemporaryDirectory(dir=root) as d:
            tmp=Path(d)/'master'
            with tmp.open('xb') as f:
                tmp.chmod(0o600)
                f.write(secrets.token_bytes(32))
                f.flush()
                os.fsync(f.fileno())
            try:
                os.link(tmp,file)
            except FileExistsError:
                pass
    if file.is_symlink() or not file.is_file():
        return None
    if os.name!='nt' and file.stat().st_mode & 0o077:
        return None
    key=file.read_bytes()
    return key if len(key)==32 else None


def _key(master,row):
    # 每个授权、每次换钥都有独立签名密钥。共享原库和快照只保存 salt 与摘要。
    context=wire.encode(['shiye-grant-v1',row['owner'],row['id'],row['agent'],row['task'],row['salt']])
    return hmac.digest(master,context,'sha256').hex()


def _exists(c):
    return bool(c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='agent_grants'").fetchone())


def _reader(c):
    user=store.space.get()
    return (store.primary_user()!=accounts.OWNER and user!=accounts.OWNER and accounts.enabled(c))


def _owner(c):
    if not _exists(c):
        return None
    row=c.execute('SELECT uid FROM agent_owner WHERE id=1 AND username=?',(store.space.get(),)).fetchone()
    return row[0] if row else None


def _initialize(c):
    # 禁用 executescript，避免隐式提交上层用户事务。
    c.execute('''CREATE TABLE IF NOT EXISTS agent_owner(
        id INTEGER PRIMARY KEY CHECK(id=1),uid TEXT UNIQUE NOT NULL,username TEXT NOT NULL)''')
    c.execute('''CREATE TABLE IF NOT EXISTS agent_grants(
        id TEXT PRIMARY KEY,owner TEXT NOT NULL REFERENCES agent_owner(uid),
        agent TEXT NOT NULL,task TEXT NOT NULL,name TEXT NOT NULL,
        salt TEXT NOT NULL,key_hash TEXT NOT NULL,widget INTEGER NOT NULL,active INTEGER NOT NULL)''')
    c.execute('''CREATE UNIQUE INDEX IF NOT EXISTS active_agent_task
                 ON agent_grants(agent,task) WHERE active=1''')
    c.execute('INSERT OR IGNORE INTO agent_owner VALUES(1,?,?)',(secrets.token_hex(16),store.space.get()))
    owner=_owner(c)
    if not owner:
        raise ValueError()
    return owner


def _public(row):
    return dict(id=row['id'],agent=row['agent'],task=row['task'],name=row['name'],
                active=bool(row['active']),widget=bool(row['widget']))


def list_grants(c):
    owner=_owner(c)
    if not owner or not _reader(c):
        return []
    return [_public(r) for r in c.execute('SELECT * FROM agent_grants WHERE owner=? ORDER BY rowid DESC',(owner,))]


def _issue(c,row):
    master=_master(True)
    if not master:
        raise RuntimeError('agent key unavailable')
    salt=secrets.token_hex(32)
    key=_key(master,dict(row,salt=salt))
    c.execute('UPDATE agent_grants SET salt=?,key_hash=? WHERE id=?',(salt,store.digest(key),row['id']))
    return dict(_public(row),key=key)


def create(c,agent,task,name):
    if not _reader(c) or not all(isinstance(v,str) and wire.LAN_ID.fullmatch(v) for v in (agent,task)):
        raise ValueError()
    name=wire.string(name,60).strip()
    owner=_initialize(c)
    if c.execute('SELECT count(*) FROM agent_grants WHERE active=1').fetchone()[0]>=MAX_ACTIVE:
        raise inbox.Conflict('grant_limit')
    if c.execute('SELECT 1 FROM agent_grants WHERE active=1 AND agent=? AND task=?',(agent,task)).fetchone():
        raise inbox.Conflict('duplicate_grant')
    gid=secrets.token_hex(16)
    c.execute("INSERT INTO agent_grants VALUES(?,?,?,?,?,'','',0,1)",(gid,owner,agent,task,name))
    return _issue(c,c.execute('SELECT * FROM agent_grants WHERE id=?',(gid,)).fetchone())


def _desktop(c,gid,allow):
    query='SELECT i.id FROM items i JOIN sources s ON s.id=i.source WHERE s.url=?'
    if allow:
        c.execute('INSERT OR IGNORE INTO inbox_allowed(item) '+query,(PREFIX+gid,))
    else:
        c.execute('DELETE FROM inbox_allowed WHERE item IN ('+query+')',(PREFIX+gid,))


def change(c,gid,action):
    owner=_owner(c)
    if not owner or not _reader(c) or not isinstance(gid,str):
        raise ValueError()
    row=c.execute('SELECT * FROM agent_grants WHERE owner=? AND id=? AND active=1',(owner,gid)).fetchone()
    if not row:
        raise ValueError()
    if action=='rotate':
        return _issue(c,row)
    if action=='revoke':
        c.execute("UPDATE agent_grants SET active=0,salt='',key_hash='',widget=0 WHERE id=?",(gid,))
    elif action in ('widget_on','widget_off'):
        c.execute('UPDATE agent_grants SET widget=? WHERE id=?',(action=='widget_on',gid))
    else:
        raise ValueError()
    _desktop(c,gid,action=='widget_on')
    return dict(_public(row),active=action!='revoke',widget=action=='widget_on')


def revoke_all(c):
    if _exists(c):
        c.execute("UPDATE agent_grants SET active=0,salt='',key_hash='',widget=0")
        c.execute("""DELETE FROM inbox_allowed WHERE item IN (SELECT i.id FROM items i JOIN sources s
                     ON s.id=i.source WHERE s.url LIKE 'local:personal-agent:%')""")


def purge(c):
    if _exists(c):
        revoke_all(c)
        c.execute('DELETE FROM agent_grants')
        c.execute('DELETE FROM agent_owner')


def _lookup(c,gid):
    owner=_owner(c)
    if not owner or not _reader(c):
        return None
    return c.execute('SELECT * FROM agent_grants WHERE owner=? AND id=? AND active=1',(owner,gid)).fetchone()


def _locate(gid):
    # 小规模站点仅查个人库。映射缺失或冲突均拒绝，绝不写回默认库。
    found=None
    for user in accounts.readers():
        with store.use(user),store.db() as c:
            if _lookup(c,gid) is not None:
                if found is not None:
                    return None
                found=user
    return found


def _reserve(c,gid,nonce,now):
    sender='personal:'+gid
    c.execute('DELETE FROM inbox_nonces WHERE accepted<?',(now-2*wire.WINDOW,))
    if c.execute('SELECT count(*) FROM inbox_nonces WHERE agent=? AND accepted>?',(sender,now-60)).fetchone()[0]>=30:
        return {'error':'slow_down'},429
    try:
        c.execute('INSERT INTO inbox_nonces VALUES(?,?,?)',(sender,nonce,now))
    except sqlite3.IntegrityError:
        return {'error':'replay'},409


def submit(grant_id,headers,raw):
    """传输层另行检查 TLS、来源、路径和长度。每份请求在目标库内重新验签。"""
    denied={'error':'unauthorized'},401
    if len(raw)>wire.LIMIT:
        return {'error':'size'},413
    agent,stamp,nonce,signature=[headers.get('X-Agent-'+k,'') for k in ('Id','Time','Nonce','Signature')]
    if (not isinstance(grant_id,str) or not _ID.fullmatch(grant_id) or not wire.LAN_ID.fullmatch(agent)
            or not re.fullmatch('[0-9]{10}',stamp) or abs(store.now()-int(stamp))>wire.WINDOW
            or not _ID.fullmatch(nonce) or not wire.KEY.fullmatch(signature)):
        return denied
    master=_master()
    user=_locate(grant_id) if master else None
    if not user:
        return denied
    with store.use(user),store.db(True) as c:
        now=store.now()
        row=_lookup(c,grant_id)
        if not row or row['agent']!=agent or abs(now-int(stamp))>wire.WINDOW:
            return denied
        key=_key(master,row)
        if (not hmac.compare_digest(store.digest(key),row['key_hash']) or
                not hmac.compare_digest(signature,wire.signature(key,agent,stamp,nonce,raw))):
            return denied
        rejected=_reserve(c,grant_id,nonce,now)
        if rejected:
            return rejected
        try:
            data=wire.loads(raw)
            published=wire.validate(data)
        except (ValueError,TypeError,RecursionError,OverflowError):
            return {'error':'invalid_payload'},400
        if data['agent_id']!=agent or data['task_id']!=row['task']:
            return {'error':'forbidden'},403
        scope=wire.digest(wire.encode(['personal',row['owner'],grant_id,agent,row['task']]))[:32]
        # 已签名失败请求也消耗 nonce。如果容量拒绝，整批文章、回执和组件标记同步回滚。
        c.execute('SAVEPOINT delivery')
        try:
            task=dict(name=row['name'],widget=bool(row['widget']))
            result,status=inbox.receive_in(c,data,task,published,PREFIX+grant_id,scope=scope)
            if status==201:
                quota.check(c)
        except inbox.Conflict as exc:
            c.execute('ROLLBACK TO delivery')
            return {'error':str(exc)},409
        except quota.Exceeded as exc:
            c.execute('ROLLBACK TO delivery')
            return {'error':'quota_exceeded','resource':exc.resource},429
        finally:
            c.execute('RELEASE delivery')
        result['proof']=wire.sign_receipt(key,result)
        return result,status
