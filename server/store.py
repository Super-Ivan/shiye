import os
import public_content
import re
from contextvars import ContextVar
import sqlite3
import time
from collections import Counter
from contextlib import contextmanager
from pathlib import Path
from feeds import BRIDGE, CHANNELS, DEFAULTS as FEED_DEFAULTS, digest
import hot_boards

# 微博热搜已有固定位置。其余默认榜单追加到末尾，保留原先各来源编号。
DEFAULTS = FEED_DEFAULTS + [row for row in hot_boards.DEFAULT_SOURCES
                            if all(row[1] != url for _, url, _ in FEED_DEFAULTS)]

DATA = Path(os.getenv('HUB_DATA', './data'))
space = ContextVar('shiye_account',default='admin')


def account_root():
    root=os.getenv('HUB_ACCOUNTS_DIR')
    if not root:
        return None
    folder=Path(root)
    if (not folder.is_absolute() or not folder.is_dir() or folder.is_symlink()
            or folder.resolve().is_relative_to(DATA.resolve())):
        raise RuntimeError('invalid account storage')
    return folder


def member_name(value):
    return (isinstance(value,str) and value!='admin' and
            bool(re.fullmatch('[a-z][a-z0-9_]{2,23}',value)))


def member_path(name):
    root=account_root()
    if root is None or not member_name(name):
        raise ValueError()
    path=root/(name+'.sqlite')
    if path.is_symlink():
        raise ValueError()
    return path


def primary_user():
    """现有数据库的阅读身份由部署指定，不从 HTTP 请求或设备名称推断。"""
    name=os.getenv('HUB_PRIMARY_USER','')
    if name and (not member_name(name) or account_root() is None or member_path(name).exists()):
        raise RuntimeError('invalid primary user or account conflict')
    return name or 'admin'


def original_space():
    return space.get() in ('admin',primary_user())


@contextmanager
def use(name):
    if name!='admin' and not member_name(name):
        raise ValueError()
    token=space.set(name)
    try:
        yield
    finally:
        space.reset(token)


def now():
    return int(time.time())


@contextmanager
def db(write=False, *, creating=None):
    # 只有初始化可新建成员文件。丢失或停用绝不能回落到家庭库。
    name=space.get()
    if creating is not None or original_space():
        con=sqlite3.connect(creating if creating is not None else DATA/'hub.sqlite',timeout=10)
    else:
        con=sqlite3.connect(member_path(name).as_uri()+'?mode=rw',uri=True,timeout=10)
    con.row_factory = sqlite3.Row
    release=public_content.bind(con)
    try:
        con.execute('pragma foreign_keys=on')
        con.execute('begin immediate' if write else 'begin')
        import identity_index
        publish=identity_index.watch(con) if creating is None else None
        yield con
        con.commit()
        if publish:publish()
    finally:
        release()
        con.close()


def init(*,creating=None):
    if creating is None:
        DATA.mkdir(parents=True, exist_ok=True)
    with db(creating=creating) as c:
        # 首次切换 WAL 必须在事务外执行。并行启动时另一个连接正在切换会立即返回 BUSY。
        c.commit()
        try:
            c.execute('PRAGMA journal_mode=WAL').fetchone()
        except sqlite3.OperationalError as exc:
            if exc.sqlite_errorcode != sqlite3.SQLITE_BUSY:
                raise
            time.sleep(0.05)
            c.execute('PRAGMA journal_mode=WAL').fetchone()
        fresh_primary = (creating is None and space.get() == 'admin'
                         and not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' LIMIT 1").fetchone())
        c.executescript("""
        BEGIN IMMEDIATE;
        CREATE TABLE IF NOT EXISTS sources(
          id INTEGER PRIMARY KEY, name TEXT NOT NULL, url TEXT UNIQUE, category TEXT,
          enabled INTEGER DEFAULT 1, last_success INTEGER DEFAULT 0, error TEXT DEFAULT '',
          failures INTEGER DEFAULT 0, due INTEGER DEFAULT 0);
        CREATE TABLE IF NOT EXISTS items(
          seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE, source INTEGER REFERENCES sources(id),
          native_id TEXT, title TEXT, body TEXT, url TEXT, image TEXT, kind TEXT,
          published INTEGER, collected INTEGER, updated INTEGER, revision INTEGER DEFAULT 1,
          fingerprint TEXT, active INTEGER DEFAULT 1, UNIQUE(source,native_id));
        CREATE INDEX IF NOT EXISTS timeline ON items(published DESC,seq DESC);
        CREATE TABLE IF NOT EXISTS hot_ranks(
          item TEXT PRIMARY KEY REFERENCES items(id) ON DELETE CASCADE, rank INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS rss_layouts(
          item TEXT PRIMARY KEY REFERENCES items(id) ON DELETE CASCADE, layout TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS state(
          id TEXT PRIMARY KEY REFERENCES items(id), read INTEGER DEFAULT 0, starred INTEGER DEFAULT 0);
        CREATE TABLE IF NOT EXISTS devices(key TEXT PRIMARY KEY, created INTEGER);
        CREATE TABLE IF NOT EXISTS mobile_grants(
          device TEXT PRIMARY KEY REFERENCES devices(key) ON DELETE CASCADE,
          salt TEXT NOT NULL, binding TEXT NOT NULL, sources TEXT NOT NULL, expires INTEGER NOT NULL DEFAULT 0,
          direct_hash TEXT UNIQUE, backup_hash TEXT UNIQUE);
        CREATE TABLE IF NOT EXISTS device_names(
          key TEXT PRIMARY KEY REFERENCES devices(key) ON DELETE CASCADE, name TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS pairing(key TEXT PRIMARY KEY, expires INTEGER, tries INTEGER);
        CREATE TABLE IF NOT EXISTS source_groups(label TEXT PRIMARY KEY NOT NULL);
        CREATE TABLE IF NOT EXISTS source_options(
          id INTEGER PRIMARY KEY REFERENCES sources(id) ON DELETE CASCADE,
          label TEXT NOT NULL DEFAULT '', archived INTEGER NOT NULL DEFAULT 0,
          version INTEGER NOT NULL DEFAULT 0, method TEXT NOT NULL DEFAULT '',
          original TEXT NOT NULL DEFAULT '');
        CREATE TABLE IF NOT EXISTS source_group_ids(
          label TEXT PRIMARY KEY NOT NULL, gid TEXT NOT NULL UNIQUE);
        INSERT OR IGNORE INTO source_group_ids
          SELECT label,lower(hex(randomblob(16))) FROM
          (SELECT label FROM source_groups UNION SELECT label FROM source_options WHERE label<>'');
        CREATE TRIGGER IF NOT EXISTS group_added AFTER INSERT ON source_groups BEGIN
          INSERT OR IGNORE INTO source_group_ids VALUES(new.label,lower(hex(randomblob(16))));
        END;
        CREATE TRIGGER IF NOT EXISTS group_removed AFTER DELETE ON source_groups BEGIN
          DELETE FROM source_group_ids WHERE label=old.label;
        END;
        CREATE TABLE IF NOT EXISTS inbox_reports(
          id TEXT PRIMARY KEY, source INTEGER NOT NULL REFERENCES sources(id), batch TEXT NOT NULL,
          title TEXT NOT NULL, markdown TEXT NOT NULL, published INTEGER NOT NULL,
          digest TEXT NOT NULL, receipt TEXT NOT NULL, UNIQUE(source,batch));
        CREATE TABLE IF NOT EXISTS inbox_members(
          report TEXT REFERENCES inbox_reports(id), item TEXT REFERENCES items(id),
          revision INTEGER NOT NULL, PRIMARY KEY(report,item));
        CREATE INDEX IF NOT EXISTS inbox_by_item ON inbox_members(item);
        CREATE TABLE IF NOT EXISTS inbox_allowed(item TEXT PRIMARY KEY REFERENCES items(id));
        CREATE TABLE IF NOT EXISTS inbox_nonces(
          agent TEXT, nonce TEXT, accepted INTEGER NOT NULL, PRIMARY KEY(agent,nonce));
        """)
        # 已有库即使清空来源也不补订。持锁后再排除并发初始化已写入的情况。
        if fresh_primary and not c.execute('SELECT 1 FROM sources LIMIT 1').fetchone():
            c.executemany('INSERT INTO sources(name,url,category) VALUES(?,?,?)',DEFAULTS)


def _feed_identities(c, sid, namespace, rows):
    """只在当前来源内解析无 GUID 链接，不修改历史键和用户状态。"""
    counts = Counter(row['url'] for row in rows if row.get('url'))
    upgrades = {}
    for row in rows:
        if not row.get('fallback_id') or row['native_id'] != row['url'] or counts[row['url']] != 1:
            continue
        # 新旧键并存时优先原有 HTTPS 键。旧键还必须指向完全相同的规范地址。
        old = namespace + row['fallback_id']
        current = namespace + row['url']
        found = c.execute('SELECT native_id,url FROM items WHERE source=? AND native_id IN (?,?)',
                          (sid, old, current)).fetchall()
        if len(found) == 1 and found[0]['native_id'] == old and found[0]['url'] == row['url']:
            upgrades[row['url']] = old
    if upgrades:
        # 同一地址可能对应多篇文章。每批只核对一次，避免逐篇扫描来源历史。
        marks = ','.join('?' for _ in upgrades)
        ambiguous = c.execute(f'''SELECT url FROM items WHERE source=? AND url IN ({marks})
                                  AND substr(native_id,1,?)=?
                                  GROUP BY url HAVING count(*)>1''',
                              (sid, *upgrades, len(namespace), namespace)).fetchall()
        for item in ambiguous:
            del upgrades[item['url']]

    for row in reversed(rows):
        native = namespace + row['native_id']
        if row.get('fallback_id'):
            if row['native_id'] == row['url']:
                native = upgrades.get(row['url'], native)
            else:
                # HTTP 旧键已被另一链接占用时，让新文章使用自己的规范地址。
                prior = c.execute('SELECT url FROM items WHERE source=? AND native_id=?',
                                  (sid, native)).fetchone()
                if prior and prior['url'] != row['url']:
                    native = namespace + row['url']
        yield dict(row, native_id=native) if native != row['native_id'] else row


def ingest(c, source, rows, *, revisions_checked=False, history=False):
    stamp = now()
    sid = source['id']
    entry=c.execute('SELECT original FROM source_options WHERE id=?',(sid,)).fetchone()
    namespace=digest(source['url'])+'/' if entry and entry[0] and entry[0]!=source['url'] else ''
    added = 0
    if history:
        if source['category'] != 'subscription' or not source['url'].startswith('https://'):
            raise ValueError('unsupported_history')
        # 旧页可能仍用 HTTP，当前文章已是 HTTPS。历史补取不认领已有地址。
        links = {r['url'] for r in rows if r.get('fallback_id')}
        if links:
            marks = ','.join('?' for _ in links)
            known = {r[0] for r in c.execute(f'''SELECT url FROM items WHERE source=?
                AND substr(native_id,1,?)=? AND url IN ({marks})''',(sid,len(namespace),namespace,*links))}
            rows = [r for r in rows if not r.get('fallback_id') or r['url'] not in known]
    if source['category']=='hot':
        c.execute('CREATE TABLE IF NOT EXISTS hot_ranks(item TEXT PRIMARY KEY REFERENCES items(id) ON DELETE CASCADE, rank INTEGER NOT NULL)')
    if source['url'] == BRIDGE or source['category']=='hot':
        c.execute('UPDATE items SET active=0 WHERE source=?', (sid,))
    youtube = source['url'].startswith(CHANNELS['youtube'][0])
    import x_sources
    is_x=bool(x_sources.handle(source['url']))
    if is_x:
        x_sources.mark_partial(c,sid,rows)
        rows=x_sources.existing(c,sid,namespace,rows)
    # 原始阅读库保持独立（外部只读工具兼容）；仅成员的受控公开来源共享正文。
    share=not original_space() and source['category'] in ('hot','subscription') and public_content.eligible(source['url'])
    refs=public_content.present(c)
    batch=[]
    for rank,row in enumerate(_feed_identities(c, sid, namespace, rows),1):
        key = digest(str(sid)+'\0'+row['native_id'])[:32]
        provisional = (youtube and row.get('provisional', False)) or (is_x and row.get('guest',False))
        written = c.execute("""
        INSERT INTO items(id,source,native_id,title,body,url,image,kind,published,collected,updated,fingerprint)
        VALUES(:id,:source,:native_id,:title,:body,:url,:image,:kind,:published,:collected,:updated,:fingerprint)
        ON CONFLICT(id) DO UPDATE SET
          active=1, title=excluded.title,body=excluded.body,url=excluded.url,image=excluded.image,
          kind=excluded.kind,updated=excluded.updated,fingerprint=excluded.fingerprint,
          published=CASE WHEN :restore_time AND items.updated=0 THEN excluded.published ELSE items.published END,
          revision=revision+(fingerprint<>excluded.fingerprint)
        WHERE :history=0 AND :provisional=0 AND (excluded.updated>=items.updated OR excluded.updated=0 OR :bridge=1)
        """,dict(row,id=key,source=sid,collected=stamp,published=row['published'] or (0 if history else stamp),
                 history=int(history), provisional=int(provisional), updated=0 if provisional else row['updated'],
                 restore_time=int(youtube and bool(row['published'])),
                 bridge=int(source['url']==BRIDGE or source['category']=='hot' or revisions_checked)))
        if written.rowcount:
            if refs:
                c.execute('DELETE FROM public_refs WHERE item=?',(key,))
            if share:
                batch.extend(((key,0,row['body']),(key,1,row.get('layout') or '')))
            if source['category']=='hot':
                c.execute('INSERT OR REPLACE INTO hot_ranks VALUES(?,?)',(key,len(rows)+1-rank))
            added += 1
            if row.get('layout'):
                c.execute('INSERT INTO rss_layouts VALUES(?,?) ON CONFLICT(item) DO UPDATE SET layout=excluded.layout WHERE layout<>excluded.layout',
                          (key,row['layout']))
            else:
                c.execute('DELETE FROM rss_layouts WHERE item=?',(key,))
    public_content.put(c,batch)
    if history:
        return added
    c.execute("UPDATE sources SET error='', failures=0,last_success=?,due=? WHERE id=?",
              (stamp,stamp+(300 if source['category']=='hot' or source['url']==BRIDGE else 1800),sid))


FIELDS = """i.id,i.source,s.name source_name,i.native_id,i.title,substr(coalesce(i.body,public_text(i.id,0)),1,160) excerpt,
            i.kind,s.category,i.url,i.image,i.published,i.collected,i.revision,
            coalesce(t.read,0) read,coalesce(t.starred,0) starred"""
JOIN = ' FROM items i JOIN sources s ON s.id=i.source LEFT JOIN state t ON t.id=i.id WHERE i.active=1 '
# 个人授权按收件人的偏好维护条目白名单，站点旧 writer 的逐条标记不控制桌面。
WIDGET = """s.enabled=1 AND s.url NOT LIKE 'local:manual:%'
            AND (s.url NOT LIKE 'local:personal-agent:%' OR EXISTS(
            SELECT 1 FROM inbox_allowed a WHERE a.item=i.id))"""


def has_site_settings(c):
    return bool(c.execute("""SELECT 1 FROM sqlite_master WHERE type='table'
                             AND name='site_delivery_settings'""").fetchone())


def widget_criteria(c):
    # 老成员库和未保存过站点设置的库不必为只读请求迁移。
    if not has_site_settings(c):
        return WIDGET
    return WIDGET+""" AND NOT EXISTS(SELECT 1 FROM site_delivery_settings d
                                     WHERE d.source=s.id AND d.widget=0)"""


def expose(row):
    data = dict(row)
    for key in ['read','starred','enabled']:
        if key in data:
            data[key] = bool(data[key])
    data.pop('seq',None)
    return data


def query(c, args, *, allowed=None):
    filters = {'all':'1','video':"i.kind='video'",'knowledge':"s.category='knowledge'",
               'following':"s.category IN ('subscription','agent')",'hot':"s.category='hot'",
               'unread':"s.category IS NOT 'hot' AND coalesce(t.read,0)=0",'starred':'t.starred=1'}
    mode = args.get('filter','all')
    if mode not in filters:
        raise ValueError()
    order='i.published'
    extra=''
    if mode=='hot':
        # 使用独立榜序，文章时间保留。旧快照在下一次刷新前按原顺序兜底。
        rank='coalesce((SELECT rank FROM hot_ranks WHERE item=i.id),99999)'
        if not c.execute("SELECT 1 FROM sqlite_master WHERE name='hot_ranks'").fetchone():
            rank='99999'
        order='(100000-'+rank+')'
        extra=rank+" AS rank,(trim(coalesce(i.body,public_text(i.id,0)))<>'' AND trim(coalesce(i.body,public_text(i.id,0)))<>trim(i.title)) AS has_body,"
    sql = 'SELECT i.seq,' + extra + FIELDS + JOIN + ' AND ' + filters[mode]
    if mode != 'starred':
        sql += ' AND s.enabled=1'
    params = []
    if allowed is not None:
        sql += ' AND i.source IN ('+','.join('?' for _ in allowed)+')'
        params.extend(allowed)
    if args.get('group'):
        sql += ' AND s.id IN (SELECT id FROM source_options WHERE label=?)'
        params.append(args['group'])
    if args.get('source'):
        sql += ' AND i.source=?'
        params.append(int(args['source']))
    if args.get('q'):
        sql += " AND (instr(lower(i.title),lower(?)) OR instr(lower(coalesce(i.body,public_text(i.id,0))),lower(?)))"
        params.extend([args['q'][:100]]*2)
    # 总览每榜展示五条，单榜与显式分页大小不变。
    overview = mode == 'hot' and not args.get('source')
    default_limit = max(30, len(hot_boards.BOARDS)*5) if overview else 30
    limit = min(60,max(1,int(args.get('limit',default_limit))))
    if args.get('cursor'):
        cap,ts,seq = map(int,args['cursor'].split('.'))
        sql += f' AND ({order},i.seq)<(?,?)'
        params.extend((ts,seq))
    else:
        cap = c.execute('SELECT coalesce(max(seq),0) FROM items').fetchone()[0]
    sql += f' AND i.seq<=? ORDER BY {order} DESC,i.seq DESC LIMIT ?'
    rows = c.execute(sql,params+[cap,limit+1]).fetchall()
    cursor = None
    if len(rows) > limit:
        last = rows[limit-1]
        ts=100000-last['rank'] if mode=='hot' else last['published']
        cursor = f"{cap}.{ts}.{last['seq']}"
    items=[expose(r) for r in rows[:limit]]
    if mode=='hot':
        for item in items:
            item['has_body']=bool(item['has_body'])
            if item['rank']==99999:item['rank']=0
    page={'items':items,'next':cursor}
    if mode=='hot':
        # 同一次读取里的平台目录也要遵守设备授权。尚无榜单内容时仍能选中平台。
        page['boards']=[dict(id=sid,name=name) for sid,name in c.execute("""
            SELECT s.id,s.name FROM sources s LEFT JOIN source_options o ON o.id=s.id
            WHERE s.category='hot' AND s.enabled=1 AND coalesce(o.archived,0)=0
            ORDER BY s.id""") if allowed is None or sid in allowed]
    return page

