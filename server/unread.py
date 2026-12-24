"""当前账号的未读整理。与阅读列表同一可见范围，撤销只触及本设备实际改动的条目。"""
import re
import secrets

import store

TTL = 60
MAX_SELECTION = 60
PAGE = 30
_ID = re.compile('[0-9a-f]{32}')
_VISIBLE = """ FROM items i JOIN sources s ON i.source=s.id
              LEFT JOIN state t ON t.id=i.id
              WHERE i.active=1 AND s.enabled=1 AND s.category IS NOT 'hot'"""
_UNREAD = _VISIBLE + ' AND coalesce(t.read,0)=0'
# 汇总按行序扫描，避免按来源索引反复回表。只为已读 ID 建本次查询的临时集合。
_STATS = """ FROM items i NOT INDEXED JOIN sources s ON s.id=i.source
          WHERE i.active=1 AND s.enabled=1 AND s.category IS NOT 'hot'
          AND i.id NOT IN (SELECT id FROM state WHERE coalesce(read,0)<>0 AND id IS NOT NULL)"""
# 选中来源较多时，优先用已有时间索引取前 30 条，避免将整个库按发布时间重排。
_ORDERED = _UNREAD.replace('FROM items i JOIN', 'FROM items i INDEXED BY timeline JOIN')


def total(c):
    return c.execute('SELECT count(*)'+_STATS).fetchone()[0]


def _latest(c, device):
    if not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='unread_undo'").fetchone():
        return None
    now=store.now()
    row=c.execute("""SELECT u.batch,u.expires,count(*) FROM unread_undo u
            JOIN items i ON i.id=u.item JOIN sources s ON s.id=i.source JOIN state t ON t.id=i.id
            WHERE u.device=? AND u.expires>? AND i.active=1 AND s.enabled=1 AND s.category IS NOT 'hot'
              AND t.read=1 GROUP BY u.batch,u.expires ORDER BY u.expires DESC LIMIT 1""",(device,now)).fetchone()
    return dict(undo=row[0],expires_in=min(TTL,row[1]-now),changed=row[2]) if row else None


def page(c, data, device):
    if set(data) - {'group_id','source','cursor'} or ('group_id' in data and 'source' in data):
        raise ValueError()
    if 'source' in data and (type(data['source']) is not int or not 0 < data['source'] < 2**63):
        raise ValueError()
    if 'group_id' in data and (not isinstance(data['group_id'],str) or
            (data['group_id']!='ungrouped' and not _ID.fullmatch(data['group_id']))):
        raise ValueError()
    cap=c.execute('SELECT coalesce(max(seq),0) FROM items').fetchone()[0]
    before=''
    params=[]
    if 'cursor' in data:
        cursor=data['cursor']
        if not isinstance(cursor,str) or not re.fullmatch(r'[0-9]{1,19}\.-?[0-9]{1,19}\.[0-9]{1,19}',cursor):
            raise ValueError()
        cap,stamp,seq=map(int,cursor.split('.'))
        if not (0 < seq <= cap < 2**63 and -(2**63) <= stamp < 2**63):
            raise ValueError()
        before=' AND (i.published,i.seq)<(?,?)'
        params=[stamp,seq]

    # 不读取正文，不把来源地址或分组成员关系写入公共缓存。
    stats=c.execute("""SELECT s.id,s.name,coalesce(g.gid,'ungrouped') gid,
        coalesce(g.label,'未分组') label,counts.n FROM (SELECT i.source,count(*) n"""
        +_STATS+""" AND i.seq<=? GROUP BY i.source) counts JOIN sources s ON counts.source=s.id
        LEFT JOIN source_options o ON o.id=s.id LEFT JOIN source_group_ids g ON o.label=g.label
        ORDER BY counts.n DESC,s.id""",(cap,)).fetchall()
    groups={}
    sources=[]
    selected=[]
    count=0
    for row in stats:
        group=groups.setdefault(row['gid'],dict(id=row['gid'],name=row['label'],count=0))
        group['count']+=row['n']
        sources.append(dict(id=row['id'],name=row['name'],count=row['n']))
        if data.get('group_id',row['gid'])==row['gid'] and data.get('source',row['id'])==row['id']:
            selected.append(row['id'])
            count+=row['n']
    result=dict(total=sum(r['count'] for r in sources),count=count,
                groups=sorted(groups.values(),key=lambda r:-r['count']),sources=sources,items=[],next=None)
    if not before:
        result['latest']=_latest(c,device)
    if not selected:
        return result
    sql="""SELECT i.id,i.title,i.source,s.name source_name,i.published,i.seq,coalesce(t.starred,0) starred"""
    rows=c.execute(sql+_ORDERED+before+' AND i.seq<=? AND i.source IN ('+
                   ','.join('?' for _ in selected)+') ORDER BY i.published DESC,i.seq DESC LIMIT ?',
                   params+[cap,*selected,PAGE+1]).fetchall()
    for row in rows[:PAGE]:
        result['items'].append(dict(id=row['id'],title=row['title'],source=row['source'],
                                    source_name=row['source_name'],published=row['published'],starred=bool(row['starred'])))
    if len(rows)>PAGE:
        last=rows[PAGE-1]
        result['next']=f"{cap}.{last['published']}.{last['seq']}"
    return result


def _prepare(c):
    # 同步保存短期撤销标记，后续任何客户端再次指定 read 都会使原标记失效。
    c.execute("""CREATE TABLE IF NOT EXISTS unread_undo(
        item TEXT PRIMARY KEY REFERENCES items(id) ON DELETE CASCADE,
        device TEXT NOT NULL REFERENCES devices(key) ON DELETE CASCADE,
        batch TEXT NOT NULL, expires INTEGER NOT NULL)""")
    c.execute("""CREATE TRIGGER IF NOT EXISTS invalidate_unread_undo AFTER UPDATE OF read ON state
        BEGIN DELETE FROM unread_undo WHERE item=new.id; END""")
    c.execute('DELETE FROM unread_undo WHERE expires<=?',(store.now(),))


def mutate(c, device, data):
    if data.get('action')=='mark' and set(data)=={'action','ids'}:
        ids=data['ids']
        if (not isinstance(ids,list) or not 1<=len(ids)<=MAX_SELECTION or
                not all(isinstance(i,str) and _ID.fullmatch(i) for i in ids) or len(set(ids))!=len(ids)):
            raise ValueError()
        rows=c.execute('SELECT i.id'+_UNREAD+' AND i.id IN ('+','.join('?' for _ in ids)+')',ids)
        keys=[row[0] for row in rows]
        # 重复提交或其他设备已处理全部条目时，不覆盖上次真正有改动的撤销记录。
        if not keys:
            return dict(changed=0,undo='',expires_in=0,ids=[])
        _prepare(c)
        c.execute('DELETE FROM unread_undo WHERE device=?',(device,))
        token=secrets.token_hex(16)
        expires=store.now()+TTL
        c.executemany("""INSERT INTO state(id,read) VALUES(?,1)
            ON CONFLICT(id) DO UPDATE SET read=1""",[(key,) for key in keys])
        c.executemany('INSERT INTO unread_undo VALUES(?,?,?,?)',
                      [(key,device,token,expires) for key in keys])
        return dict(changed=len(keys),undo=token,expires_in=TTL,ids=keys)

    if data.get('action')=='undo' and set(data)=={'action','undo'}:
        token=data['undo']
        if not isinstance(token,str) or not _ID.fullmatch(token):
            raise ValueError()
        _prepare(c)
        keys=[row[0] for row in c.execute('SELECT i.id'+_VISIBLE+"""
            AND t.read=1 AND i.id IN (SELECT item FROM unread_undo WHERE device=? AND batch=?)""",
            (device,token))]
        c.executemany('UPDATE state SET read=0 WHERE id=?',[(key,) for key in keys])
        c.execute('DELETE FROM unread_undo WHERE device=? AND batch=?',(device,token))
        return dict(changed=len(keys),ids=keys)
    raise ValueError()
