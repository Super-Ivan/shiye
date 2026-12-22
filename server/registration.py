"""单 worker 下由 Hub 账号锁串行调用，邀请码仅保存摘要。"""
import hmac
import json
import os
import secrets

import accounts
import browser_auth
import store


def mode():
    choice=os.environ.get('HUB_REGISTRATION','closed')
    if choice in ('invite','open') and store.primary_user()!=accounts.OWNER:
        return choice
    return 'closed'


def path():
    return store.account_root()/'invitations.json'


def pending():
    file=path()
    if not file.exists():
        return {}
    rows=json.loads(file.read_text(encoding='utf8'))
    return {i:r for i,r in rows.items() if r['expires']>store.now()}


def save(rows):
    browser_auth.atomic(path(),json.dumps(rows))


def invitations():
    return [{'id':i,'expires':r['expires']} for i,r in pending().items()]


def issue():
    if mode()!='invite':
        return {'error':'disabled'},403
    rows=pending()
    if len(rows)+accounts.occupied()>=accounts.MAX_MEMBERS:
        return {'error':'invite_limit'},409
    code=secrets.token_hex(10)
    key=secrets.token_hex(6)
    expires=store.now()+86400
    rows[key]={'hash':store.digest(code),'expires':expires}
    save(rows)
    return dict(id=key,code=code,expires=expires)


def revoke(key):
    rows=pending()
    if not rows.pop(key,None):
        return {'error':'invite_missing'},409
    save(rows)
    return {'ok':True}


def register(username,password,invite):
    policy=mode()
    if policy=='closed':
        return 'disabled',403
    if not isinstance(invite,str) or len(invite)>128 or not store.member_name(username):
        return 'invalid_input',400
    if policy=='invite':
        rows=pending()
        digest=store.digest(invite.strip().lower())
        key=next((i for i,r in rows.items() if hmac.compare_digest(digest,r['hash'])),None)
        if key is None:
            return 'invalid_invite',401
        # 名称冲突或格式错误不消耗邀请。校验后先落盘撤销，再发布新库。
        def consume():
            del rows[key]
            save(rows)
    else:
        consume=None
    try:
        error=accounts.create(username,password,before_publish=consume)
    except ValueError:
        return 'invalid_input',400
    if error:
        return error,409 if error=='duplicate_account' else 422
    return None


def usage(c):
    path=store.DATA/'hub.sqlite' if store.original_space() else store.member_path(store.space.get())
    size=path.stat().st_size
    try:
        size+=path.with_suffix('.sqlite-wal').stat().st_size
    except FileNotFoundError:
        pass
    import public_content
    if public_content.present(c):
        size+=c.execute('SELECT coalesce(sum(bytes),0) FROM public_refs').fetchone()[0]
    sources,items,devices=c.execute("""SELECT
        (SELECT count(*) FROM sources WHERE category='subscription'),
        (SELECT count(*) FROM items WHERE active),
        (SELECT count(*) FROM devices)""").fetchone()
    return dict(sources=sources,items=items,devices=devices,bytes=size)
