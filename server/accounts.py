"""用户个人库。只有 Hub 挂载账号目录，原库和投递端保持原路径。"""
import os
import secrets
import tempfile
from pathlib import Path
import browser_auth as browser
import store
import lifecycle
import recovery_guard
import hot_boards
import quota

OWNER='admin'
MAX_MEMBERS=8


def members():
    root=store.account_root()
    if root is None:
        return []
    return sorted(p.stem for p in root.glob('*.sqlite') if store.member_name(p.stem)
                  and not p.is_symlink() and p.is_file())


def occupied():
    count=0
    for name in members():
        with store.use(name),store.db() as c:
            state=lifecycle.status(c)
            if not state or not state['purged']:
                count+=1
    return count


def enabled(c):
    name=store.space.get()
    active=store.original_space() or bool(c.execute(
        'SELECT 1 FROM profile WHERE username=? AND enabled=1',(name,)).fetchone())
    return active and recovery_guard.allowed(c)


def names(active_only=True):
    yield OWNER
    for name in members():
        if active_only:
            with store.use(name),store.db() as c:
                active=enabled(c)
            if not active:
                continue
        yield name


def readers():
    for name in names():
        yield store.primary_user() if name==OWNER else name


def web_names():
    if store.primary_user()!=OWNER:
        yield store.primary_user()
    yield from names()


def validate_primary():
    name=store.primary_user()
    root=store.account_root()
    if root and (root/'primary.json').exists() and name==OWNER:
        raise RuntimeError('primary identity not configured')
    if (store.DATA/'hub.sqlite').is_file():
        with store.use(OWNER),store.db() as c:
            recovery_guard.check_open(c)
    if name!=OWNER:
        with store.use(name):
            browser.credential()  # 启动时核对已有密码文件的身份，不输出内容。


def change_primary(changes):
    if set(changes) not in ({'initial','password'},{'password'}):
        raise ValueError()
    if 'initial' in changes and changes['initial'] is not True:
        raise ValueError()
    if browser.check(changes['password'],browser.credential()):
        return 'distinct_password'
    with store.use(store.primary_user()):
        initial=not browser.credential()
        if initial!=changes.get('initial',False):
            return 'account_changed'
        if not initial:
            browser.password_record(changes['password'],True)
            with store.db(True) as c:
                import agent_grants
                agent_grants.revoke_all(c)
                c.execute('DELETE FROM devices')
                c.execute('DELETE FROM pairing')
        browser.replace(changes['password'])
        browser.save({})
    return None


def create(name,password,*,before_publish=None):
    if not store.member_name(name):
        raise ValueError()
    dest=store.member_path(name)
    if name==store.primary_user() or dest.exists():
        return 'duplicate_account'
    if occupied()>=MAX_MEMBERS:
        return 'account_limit'
    record=browser.password_record(password,True)
    with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
        path=Path(tmp)/'new.sqlite'
        store.init(creating=path)
        with store.use(name), store.db(True,creating=path) as c:
            c.execute('CREATE TABLE profile(username TEXT PRIMARY KEY,password TEXT NOT NULL,enabled INTEGER NOT NULL)')
            c.execute('INSERT INTO profile VALUES(?,?,1)',(name,record))
            c.executemany('INSERT INTO sources(name,url,category) VALUES(?,?,?)', hot_boards.DEFAULT_SOURCES)
            quota.check(c)
            if recovery_guard.location().is_file():
                recovery_guard.register(c)
        path.chmod(0o600)
        # 原子发布，重名时不覆盖其他库。
        if before_publish:
            before_publish()
        os.link(path,dest)
    return None


def update(name,changes):
    if not store.member_name(name) or name not in members():
        raise ValueError()
    with store.use(name):
        reset=set(changes)=={'password'}
        if reset:
            record=browser.password_record(changes['password'],True)
        elif set(changes)!={'enabled'} or type(changes['enabled']) is not bool:
            raise ValueError()
        with store.db(True) as c:
            if lifecycle.status(c):
                raise ValueError()
            if reset or changes['enabled']:
                recovery_guard.check_open(c)
            if reset:
                c.execute('UPDATE profile SET password=? WHERE username=?',(record,name))
            else:
                if changes['enabled'] and not c.execute("SELECT password FROM profile").fetchone()[0]:
                    raise ValueError()
                c.execute('UPDATE profile SET enabled=? WHERE username=?',(changes['enabled'],name))
            if reset or not changes['enabled']:
                import agent_grants
                agent_grants.revoke_all(c)
                c.execute('DELETE FROM devices')
                c.execute('DELETE FROM pairing')
        if reset or not changes['enabled']:
            browser.save({})


def verify(name,password):
    if not isinstance(name,str) or (name not in (OWNER,store.primary_user()) and
                                   (not store.member_name(name) or name not in members())):
        record=''
    else:
        with store.use(name):
            record=browser.credential()
    if not record:
        if isinstance(password,str) and len(password)<=256:
            browser.derive(password,bytes(16),True)
        return False
    return browser.check(password,record)


def new_device(c,*,account_login=False):
    token=secrets.token_urlsafe(32)
    c.execute('INSERT INTO devices VALUES(?,?)',(store.digest(token),store.now()))
    # 只有新版本的密码登录可管理远程订阅。旧设备与配对设备保持阅读权限。
    if account_login:
        c.execute("""CREATE TABLE IF NOT EXISTS account_logins(
            device TEXT PRIMARY KEY REFERENCES devices(key) ON DELETE CASCADE)""")
        c.execute('INSERT INTO account_logins VALUES(?)',(store.digest(token),))
    return {'token':token,'account':store.space.get()}
