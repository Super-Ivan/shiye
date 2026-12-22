"""公共大正文去重。账号库仅按本库条目引用已提交的不可变内容，独立备份展开引用。"""
from contextlib import closing
import hashlib
import re
import sqlite3

# 绝不根据网页标题或是否登录来推测链接是否公开。
def eligible(url):
    import feeds
    import hot_boards
    if url in hot_boards.ROUTES:
        return True
    for prefix,pattern in feeds.CHANNELS.values():
        if url.startswith(prefix) and re.fullmatch(pattern,url[len(prefix):]):
            return True
    # 普通 RSS 只接受内置的公开地址，带口令、路径令牌和自定义查询均不参与。
    return any(url==address and url.startswith('https://') for _,address,_ in feeds.DEFAULTS)


def present(c):
    return bool(c.execute("SELECT 1 FROM sqlite_master WHERE name='public_refs'").fetchone())


def _key(text):
    return hashlib.sha256(text.encode()).hexdigest()


def _file():
    import store
    return store.account_root()/'public-content.sqlite'


def bind(c):
    # SQLite 只在遇到本库 NULL 占位时查找引用，禁止把网络输入当作对象键。
    reader=None
    def load(item,part):
        nonlocal reader
        if not present(c):return None
        ref=c.execute('SELECT digest FROM public_refs WHERE item=? AND part=?',(item,part)).fetchone()
        if not ref:
            return None
        if reader is None:
            reader=sqlite3.connect(_file().resolve().as_uri()+'?mode=ro',uri=True)
        return _read(reader,ref[0])
    c.create_function('public_text',2,load)
    def close():
        if reader is not None:
            reader.close()
    return close


def _read(pool,key):
    row=pool.execute('SELECT content FROM objects WHERE digest=?',(key,)).fetchone()
    if not row or _key(row[0])!=key:
        raise ValueError('public_content_missing')
    return row[0]


def put(c,batch):
    """先持久化对象，再由账号事务发布引用。失败或达到容量上限时保留原文。"""
    if not batch:
        return
    objects={}
    refs=[]
    for item,part,text in batch:
        if len(text)<512 and len(text.encode())<512:
            continue
        key=_key(text)
        objects[key]=text
        refs.append((item,part,key,len(text.encode())))
    if not refs:
        return
    try:
        with closing(sqlite3.connect(_file(),timeout=2)) as pool, pool:
            pool.execute('CREATE TABLE IF NOT EXISTS objects(digest TEXT PRIMARY KEY,content TEXT NOT NULL) WITHOUT ROWID')
            # 2 GiB 上限，满后不删除其他账号仍可能使用的对象。
            pool.execute('PRAGMA max_page_count=524288')
            pool.executemany('INSERT OR IGNORE INTO objects VALUES(?,?)',objects.items())
            for key in objects:
                _read(pool,key)
    except (sqlite3.Error,OSError,ValueError):
        return
    c.execute("""CREATE TABLE IF NOT EXISTS public_refs(
        item TEXT REFERENCES items(id) ON DELETE CASCADE, part INTEGER, digest TEXT NOT NULL,
        bytes INTEGER NOT NULL, PRIMARY KEY(item,part))""")
    c.executemany('INSERT OR REPLACE INTO public_refs VALUES(?,?,?,?)',refs)
    c.executemany('UPDATE items SET body=NULL WHERE id=?',[(i,) for i,p,_,_ in refs if p==0])
    c.executemany("UPDATE rss_layouts SET layout='' WHERE item=?",[(i,) for i,p,_,_ in refs if p==1])


def expand(c):
    if not present(c):
        return
    if not c.execute('SELECT 1 FROM public_refs LIMIT 1').fetchone():
        c.execute('DROP TABLE public_refs')
        return
    with closing(sqlite3.connect(_file().resolve().as_uri()+'?mode=ro',uri=True)) as pool:
        for item,part,key in c.execute('SELECT item,part,digest FROM public_refs'):
            if part:
                sql="UPDATE rss_layouts SET layout=? WHERE item=? AND layout=''"
            else:
                sql='UPDATE items SET body=? WHERE id=? AND body IS NULL'
            c.execute(sql,(_read(pool,key),item))
    c.execute('DROP TABLE public_refs')


if __name__=='__main__':
    # 降级前停 Hub 写入，再在同一数据挂载和环境内执行。
    import accounts
    import store
    for name in accounts.members():
        with store.use(name),store.db(True) as c:
            expand(c)
