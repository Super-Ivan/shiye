"""普通阅读账号的本库配额。由调用方在账号对应的 SQLite 事务中执行。"""
import store

DEFAULTS = dict(sources=50, items=20000, mib=256, fetches=120)
MAXIMUM = dict(sources=100, items=200000, mib=4096, fetches=3600)
MIB = 1024 * 1024
WINDOW = 3600


class Exceeded(Exception):
    def __init__(self, resource):
        super().__init__(resource)
        self.resource = resource


def _limits(c):
    # 旧库只读查询不触发迁移，默认额度不要求已有配置。
    if c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='quota_limits'").fetchone():
        row = c.execute('SELECT sources,items,mib,fetches FROM quota_limits WHERE id=1').fetchone()
        if row is not None:
            return dict(row)
    return DEFAULTS.copy()


def set_limits(c, changes):
    if store.original_space() or not isinstance(changes, dict) or not changes:
        raise ValueError()
    for key, value in changes.items():
        if key not in MAXIMUM or type(value) is not int or not 1 <= value <= MAXIMUM[key]:
            raise ValueError()
    limits = _limits(c)
    limits.update(changes)
    c.execute("""CREATE TABLE IF NOT EXISTS quota_limits(
        id INTEGER PRIMARY KEY CHECK(id=1), sources INTEGER NOT NULL, items INTEGER NOT NULL,
        mib INTEGER NOT NULL, fetches INTEGER NOT NULL)""")
    c.execute('INSERT OR REPLACE INTO quota_limits VALUES(1,:sources,:items,:mib,:fetches)', limits)
    return info(c)


def _storage(c):
    # 在摄取提交前读取同一事务的逻辑占用，避免 WAL 的重复页和可复用空页干扰。
    pages = c.execute('PRAGMA page_count').fetchone()[0] - c.execute('PRAGMA freelist_count').fetchone()[0]
    size = pages * c.execute('PRAGMA page_size').fetchone()[0]
    import public_content
    if public_content.present(c):
        size+=c.execute('SELECT coalesce(sum(bytes),0) FROM public_refs').fetchone()[0]
    sources, items = c.execute("""SELECT
        (SELECT count(*) FROM sources WHERE enabled=1 AND category IN ('subscription','hot')),
        (SELECT count(*) FROM items)""").fetchone()
    return dict(sources=sources, items=items, mib=(size + MIB - 1) // MIB)


def _fetches(c, now):
    if not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='quota_fetches'").fetchone():
        return 0, 0
    count, first = c.execute("""SELECT coalesce(sum(units),0),min(at) FROM quota_fetches
        WHERE at>?""", (now - WINDOW,)).fetchone()
    return count, first + WINDOW if first is not None else 0


def info(c):
    if store.original_space():
        return None
    limits = _limits(c)
    used = _storage(c)
    blocked = any(value > limits[key] for key, value in used.items())
    used['fetches'], reset_at = _fetches(c, store.now())
    total=c.execute('SELECT count(*) FROM sources').fetchone()[0]
    full=[k for k,v in used.items() if v>=limits[k]]
    if total>=100:
        full.append('total_sources')
    return dict(limits=limits, used=used, reset_at=reset_at,full=full,total_sources=total,source_cap=100,
                blocked=blocked or used['fetches'] >= limits['fetches'])


def _check(c, limits, adding):
    used = _storage(c)
    if adding:
        used['sources'] += 1
    for key, value in used.items():
        if value > limits[key]:
            raise Exceeded(key)


def check(c):
    """摄取结束、事务提交前复核。抛出时须回滚整个摄取事务。"""
    if not store.original_space():
        _check(c, _limits(c), False)


def charge(c, units=1, *, adding=False):
    """在下载前单独提交写事务。抓取失败或超量回滚均已消耗预算。"""
    if store.original_space():
        return
    if type(units) is not int or units < 1:
        raise ValueError()
    limits = _limits(c)
    _check(c, limits, adding)
    now = store.now()
    used, _ = _fetches(c, now)
    if used + units > limits['fetches']:
        raise Exceeded('fetches')
    # 按秒合并，至多保留一小时，避免整点前后突增两倍。
    c.execute("CREATE TABLE IF NOT EXISTS quota_fetches(at INTEGER PRIMARY KEY, units INTEGER NOT NULL)")
    c.execute('DELETE FROM quota_fetches WHERE at<=?', (now - WINDOW,))
    c.execute("""INSERT INTO quota_fetches VALUES(?,?)
        ON CONFLICT(at) DO UPDATE SET units=units+excluded.units""", (now, units))
