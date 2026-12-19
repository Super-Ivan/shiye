"""家庭成员个人库。只有 Hub 挂载账号目录，原库和投递端保持原路径。"""
import os
import secrets
import tempfile
from pathlib import Path
import browser_auth as browser
import store

OWNER='admin'
MAX_MEMBERS=8


def members():
    root=store.account_root()
    if root is None:
        return []
    return sorted(p.stem for p in root.glob('*.sqlite') if store.member_name(p.stem)
                  and not p.is_symlink() and p.is_file())


def enabled(c):
    name=store.space.get()
    return name==OWNER or bool(c.execute(
        'SELECT 1 FROM profile WHERE username=? AND enabled=1',(name,)).fetchone())


def names(active_only=True):
    yield OWNER
    for name in members():
        if active_only:
            with store.use(name),store.db() as c:
                active=enabled(c)
            if not active:
                continue
        yield name


def create(name,password):
    if not store.member_name(name):
        raise ValueError()
    dest=store.member_path(name)
    if dest.exists():
        return 'duplicate_account'
    if len(members())>=MAX_MEMBERS:
        return 'account_limit'
    record=browser.password_record(password,True)
    with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
        path=Path(tmp)/'new.sqlite'
        store.init(creating=path)
        with store.db(True,creating=path) as c:
            c.execute('CREATE TABLE profile(username TEXT PRIMARY KEY,password TEXT NOT NULL,enabled INTEGER NOT NULL)')
            c.execute('INSERT INTO profile VALUES(?,?,1)',(name,record))
        path.chmod(0o600)
        # 原子发布，重名时不覆盖其他库。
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
            if reset:
                c.execute('UPDATE profile SET password=? WHERE username=?',(record,name))
            else:
                if changes['enabled'] and not c.execute("SELECT password FROM profile").fetchone()[0]:
                    raise ValueError()
                c.execute('UPDATE profile SET enabled=? WHERE username=?',(changes['enabled'],name))
            if reset or not changes['enabled']:
                c.execute('DELETE FROM devices')
                c.execute('DELETE FROM pairing')
        if reset or not changes['enabled']:
            browser.save({})


def verify(name,password):
    if not isinstance(name,str) or (name!=OWNER and (not store.member_name(name) or name not in members())):
        record=''
    else:
        with store.use(name):
            record=browser.credential()
    if not record:
        if isinstance(password,str) and len(password)<=256:
            browser.derive(password,bytes(16),True)
        return False
    return browser.check(password,record)


def new_device(c):
    token=secrets.token_urlsafe(32)
    c.execute('INSERT INTO devices VALUES(?,?)',(store.digest(token),store.now()))
    return {'token':token,'account':store.space.get()}
