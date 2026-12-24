"""普通阅读账号的注销冷静期。调用端在账号锁内校验当前会话和管理员权限。"""
from contextlib import closing
import sqlite3

import browser_auth as browser
import store
import recovery_guard

GRACE=7*86400


def status(c):
    """兼容未启用注销功能的旧库，查询时不创建表。"""
    if not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='account_closure'").fetchone():
        return None
    row=c.execute("SELECT requested,deadline,purged FROM account_closure WHERE id=1").fetchone()
    if not row:
        return None
    return dict(state='purged' if row[2] else 'pending',requested=row[0],deadline=row[1],purged=row[2])


def _member(name):
    if not store.member_name(name) or name==store.primary_user() or not store.member_path(name).is_file():
        raise ValueError()


def _profile(c,name):
    rows=c.execute("SELECT username,enabled,password FROM profile").fetchall()
    if len(rows)!=1 or rows[0][0]!=name or store.original_space():
        raise ValueError()
    return rows[0][1:]


def _revoke(c):
    import agent_grants
    agent_grants.revoke_all(c)
    c.execute('DELETE FROM devices')  # 外键级联清除线路、设备名及账号登录关联。
    c.execute('DELETE FROM pairing')
    browser.save({})


def closure_schema(c):
    c.execute("""CREATE TABLE IF NOT EXISTS account_closure(
        id INTEGER PRIMARY KEY CHECK(id=1),requested INTEGER NOT NULL,
        deadline INTEGER NOT NULL,purged INTEGER NOT NULL)""")
    # 旧版也不能用普通改密/启用绕过注销。允许快照恢复把密码置空并停用。
    c.execute("""CREATE TRIGGER IF NOT EXISTS closed_profile BEFORE UPDATE ON profile
        WHEN (NEW.enabled<>0 OR NEW.password<>'') AND EXISTS(SELECT 1 FROM account_closure)
        BEGIN SELECT RAISE(ABORT,'account closed'); END""")


def close(username,password):
    if store.space.get()!=username:
        raise ValueError()
    _member(username)
    with store.db(True) as c:
        enabled,record=_profile(c,username)
        if not enabled or status(c):
            raise ValueError()
        if not browser.check(password,record):
            raise PermissionError()
        closure_schema(c)
        now=store.now()
        c.execute("INSERT INTO account_closure VALUES(1,?,?,0)",(now,now+GRACE))
        c.execute("UPDATE profile SET enabled=0,password=''")
        _revoke(c)
        state=status(c)
        recovery_guard.register(c,state)
        return state


def restore(name,new_password):
    """只在管理员核验后调用，不恢复旧密码或任何旧授权。"""
    _member(name)
    record=browser.password_record(new_password,True)
    with store.use(name),store.db(True) as c:
        state=status(c)
        if _profile(c,name)!=(0,'') or not state or state['purged'] or state['deadline']<=store.now():
            raise ValueError()
        key=recovery_guard.register(c,state)
        if not c.execute("DELETE FROM account_closure WHERE id=1 AND purged=0 AND deadline>?",
                         (store.now(),)).rowcount:
            raise ValueError()
        _revoke(c)
        c.execute("UPDATE profile SET password=?,enabled=1",(record,))
        recovery_guard.cancel(key,state)


def _compact(name):
    # 清理先提交，再回收空闲页。忙碌或空间不足时由下一轮维护重试。
    with closing(sqlite3.connect(store.member_path(name).as_uri()+'?mode=rw',uri=True)) as c:
        c.execute('VACUUM')


def purge_due(name):
    """过期后清空成员库，保留禁用身份与注销时间。历史快照由站点独立管理。"""
    _member(name)
    with store.use(name):
        with store.db() as c:
            state=status(c)
            if not state or state['deadline']>store.now():
                return False
            compact=state['purged'] and c.execute('PRAGMA freelist_count').fetchone()[0]
        if state['purged']:
            if compact:
                _compact(name)
            return False
        with store.db(True) as c:
            if _profile(c,name)!=(0,''):
                return False
            c.execute('PRAGMA secure_delete=ON')
            now=store.now()
            if not c.execute("""UPDATE account_closure SET purged=?
                                 WHERE id=1 AND purged=0 AND deadline<=?""",(now,now)).rowcount:
                return False
            _revoke(c)
            erase_content(c)
            recovery_guard.register(c,status(c))
        _compact(name)
        return True


def erase_content(c):
    import agent_grants
    agent_grants.purge(c)
    for table in ('inbox_members','inbox_reports','inbox_allowed','inbox_nonces',
                  'state','items','sources','source_groups','source_group_ids'):
        c.execute('DELETE FROM '+table)
    for table in ('quota_fetches','quota_limits'):
        if c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",(table,)).fetchone():
            c.execute('DELETE FROM '+table)
