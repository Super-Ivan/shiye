import os
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from feeds import BRIDGE, DEFAULTS, digest

DATA = Path(os.getenv('HUB_DATA', './data'))


def now():
    return int(time.time())


@contextmanager
def db(write=False):
    con = sqlite3.connect(DATA / 'hub.sqlite', timeout=10)
    con.row_factory = sqlite3.Row
    try:
        con.execute('pragma foreign_keys=on')
        con.execute('begin immediate' if write else 'begin')
        yield con
        con.commit()
    finally:
        con.close()


def init():
    DATA.mkdir(parents=True, exist_ok=True)
    with db() as c:
        c.executescript("""
        PRAGMA journal_mode=WAL;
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
        CREATE TABLE IF NOT EXISTS rss_layouts(
          item TEXT PRIMARY KEY REFERENCES items(id) ON DELETE CASCADE, layout TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS state(
          id TEXT PRIMARY KEY REFERENCES items(id), read INTEGER DEFAULT 0, starred INTEGER DEFAULT 0);
        CREATE TABLE IF NOT EXISTS devices(key TEXT PRIMARY KEY, created INTEGER);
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
        # 默认源只在空库首次初始化，修改地址后不能在重启时被重新订阅。
        if not c.execute('SELECT 1 FROM sources LIMIT 1').fetchone():
            c.executemany('INSERT INTO sources(name,url,category) VALUES(?,?,?)',DEFAULTS)


def ingest(c, source, rows, *, revisions_checked=False):
    stamp = now()
    sid = source['id']
    entry=c.execute('SELECT original FROM source_options WHERE id=?',(sid,)).fetchone()
    namespace=digest(source['url'])+'/' if entry and entry[0] and entry[0]!=source['url'] else ''
    if source['url'] == BRIDGE or source['category']=='hot':
        c.execute('UPDATE items SET active=0 WHERE source=?', (sid,))
    for row in reversed(rows):
        if namespace:
            row=dict(row,native_id=namespace+row['native_id'])
        key = digest(str(sid)+'\0'+row['native_id'])[:32]
        written = c.execute("""
        INSERT INTO items(id,source,native_id,title,body,url,image,kind,published,collected,updated,fingerprint)
        VALUES(:id,:source,:native_id,:title,:body,:url,:image,:kind,:published,:collected,:updated,:fingerprint)
        ON CONFLICT(id) DO UPDATE SET
          active=1, title=excluded.title,body=excluded.body,url=excluded.url,image=excluded.image,
          kind=excluded.kind,updated=excluded.updated,fingerprint=excluded.fingerprint,
          revision=revision+(fingerprint<>excluded.fingerprint)
        WHERE excluded.updated>=items.updated OR excluded.updated=0 OR :bridge=1
        """,dict(row,id=key,source=sid,collected=stamp,published=row['published'] or stamp,
                 bridge=int(source['url']==BRIDGE or source['category']=='hot' or revisions_checked)))
        if written.rowcount:
            if row.get('layout'):
                c.execute('INSERT INTO rss_layouts VALUES(?,?) ON CONFLICT(item) DO UPDATE SET layout=excluded.layout WHERE layout<>excluded.layout',
                          (key,row['layout']))
            else:
                c.execute('DELETE FROM rss_layouts WHERE item=?',(key,))
    c.execute("UPDATE sources SET error='', failures=0,last_success=?,due=? WHERE id=?",
              (stamp,stamp+(300 if source['url']==BRIDGE else 1800),sid))


FIELDS = """i.id,i.source,s.name source_name,i.native_id,i.title,substr(i.body,1,160) excerpt,
            i.kind,s.category,i.url,i.image,i.published,i.collected,i.revision,
            coalesce(t.read,0) read,coalesce(t.starred,0) starred"""
JOIN = ' FROM items i JOIN sources s ON s.id=i.source LEFT JOIN state t ON t.id=i.id WHERE i.active=1 '
# 个人桌面直接展示启用来源的简讯。旧投递端的 widget 标记不影响历史或新增条目。
WIDGET = "s.enabled=1 AND s.url NOT LIKE 'local:manual:%'"


def expose(row):
    data = dict(row)
    for key in ['read','starred','enabled']:
        if key in data:
            data[key] = bool(data[key])
    data.pop('seq',None)
    return data


def query(c, args):
    filters = {'all':'1','video':"i.kind='video'",'knowledge':"s.category='knowledge'",
               'following':"s.category IN ('subscription','agent')",'hot':"s.category='hot'",
               'unread':'coalesce(t.read,0)=0','starred':'t.starred=1'}
    mode = args.get('filter','all')
    if mode not in filters:
        raise ValueError()
    sql = 'SELECT i.seq,' + FIELDS + JOIN + ' AND ' + filters[mode]
    if mode != 'starred':
        sql += ' AND s.enabled=1'
    params = []
    if args.get('group'):
        sql += ' AND s.id IN (SELECT id FROM source_options WHERE label=?)'
        params.append(args['group'])
    if args.get('source'):
        sql += ' AND i.source=?'
        params.append(int(args['source']))
    if args.get('q'):
        sql += " AND (instr(lower(i.title),lower(?)) OR instr(lower(i.body),lower(?)))"
        params.extend([args['q'][:100]]*2)
    limit = min(60,max(1,int(args.get('limit',30))))
    if args.get('cursor'):
        cap,ts,seq = map(int,args['cursor'].split('.'))
        sql += ' AND (i.published,i.seq)<(?,?)'
        params.extend((ts,seq))
    else:
        cap = c.execute('SELECT coalesce(max(seq),0) FROM items').fetchone()[0]
    sql += ' AND i.seq<=? ORDER BY i.published DESC,i.seq DESC LIMIT ?'
    rows = c.execute(sql,params+[cap,limit+1]).fetchall()
    cursor = None
    if len(rows) > limit:
        last = rows[limit-1]
        cursor = f"{cap}.{last['published']}.{last['seq']}"
    return {'items':[expose(r) for r in rows[:limit]],'next':cursor}

