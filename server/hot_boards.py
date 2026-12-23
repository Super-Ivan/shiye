"""可选热榜。榜单选择只修改当前阅读空间，抓取与退避仍由现有调度器负责。"""
from urllib.parse import urlsplit


BOARDS = {
    'weibo': ('微博热搜', 'route:weibo/search/hot'),
    'zhihu': ('知乎热榜', 'route:zhihu/hot'),
    'baidu': ('百度热搜', 'route:baidu/top'),
    'bilibili': ('B 站综合热门', 'route:bilibili/popular/all/noembed'),
    '36kr': ('36氪热榜', 'route:36kr/hot-list'),
    'ithome': ('IT 之家 24 小时榜', 'route:ithome/ranking/24h'),
    'coolapk': ('酷安热榜', 'route:coolapk/hot'),
}
HOSTS = {
    'weibo': 'm.weibo.cn', 'zhihu': 'www.zhihu.com', 'baidu': 'www.baidu.com',
    'bilibili': 'www.bilibili.com', '36kr': 'www.36kr.com', 'ithome': 'www.ithome.com',
    'coolapk': 'www.coolapk.com',
}
ROUTES = {route: key for key, (_, route) in BOARDS.items()}
DEFAULT_SOURCES = tuple((*BOARDS[key], 'hot') for key in ('weibo', 'zhihu', 'baidu', 'bilibili'))


def normalize(url, rows):
    """保留上游榜序与有效摘要。空榜或错误跳转不得替换上一次成功快照。"""
    import feeds
    host = HOSTS[ROUTES[url]]
    result = []
    seen = set()
    for row in rows:
        link = feeds.link(row['url'])
        if not link or urlsplit(link).hostname != host or link in seen:
            continue
        seen.add(link)
        title = row['title']
        body = row['body'].strip()
        if ''.join(body.split()) == ''.join(title.split()):
            body = ''
        layout = row.get('layout', '') if body else ''
        result.append(dict(row, body=body, url=link, image='', layout=layout,
                           fingerprint=feeds.content_fingerprint(title, body, link, '', layout)))
    if not result:
        raise ValueError('empty_feed')
    return result


def _snapshot(c):
    import feeds
    rows = {r['url']: r for r in c.execute("""
        SELECT s.id,s.url,s.enabled,coalesce(o.archived,0) archived,coalesce(o.version,0) version
        FROM sources s LEFT JOIN source_options o ON o.id=s.id WHERE s.category='hot'""")}
    boards = []
    for key, (name, url) in BOARDS.items():
        row = rows.get(url)
        boards.append(dict(key=key, name=name, id=row['id'] if row else None,
                           enabled=bool(row and row['enabled'] and not row['archived']),
                           version=row['version'] if row else 0))
    return dict(boards=boards, version=feeds.digest(str(boards)), added=[])


def handle(c, data):
    """调用方持有写事务。批量保存时校验整个选择版本，单项操作只触及指定榜单。"""
    import quota
    current = _snapshot(c)
    if data == {}:
        return current
    if not isinstance(data, dict):
        raise ValueError()
    if data.keys() == {'keys', 'version'}:
        keys = data['keys']
        if (not isinstance(keys, list) or len(keys) > len(BOARDS)
                or any(not isinstance(k, str) or k not in BOARDS for k in keys)
                or len(set(keys)) != len(keys)):
            raise ValueError()
        if current['version'] != data['version']:
            return {'error': 'stale'}, 412
        changes = {k: k in keys for k in BOARDS}
    elif (data.keys() == {'key', 'enabled'} and isinstance(data['key'], str)
          and data['key'] in BOARDS and isinstance(data['enabled'], bool)):
        changes = {data['key']: data['enabled']}
    else:
        raise ValueError()

    pending = [b for b in current['boards'] if changes.get(b['key'], b['enabled']) != b['enabled']]
    new_count = sum(b['id'] is None for b in pending)
    if new_count and c.execute('SELECT count(*) FROM sources').fetchone()[0] + new_count > 100:
        return {'error': 'source_limit', 'resource': 'total_sources'}, 409
    added = []
    for board in pending:
        key, sid = board['key'], board['id']
        enabled = changes[key]
        if sid is None:
            sid = c.execute("""INSERT INTO sources(name,url,category,error)
                               VALUES(?,?,'hot','pending')""", BOARDS[key]).lastrowid
        else:
            # 重新打开时不能清除上游失败退避。
            c.execute("""UPDATE sources SET enabled=?, due=CASE WHEN failures>0 THEN due ELSE 0 END
                         WHERE id=?""", (enabled, sid))
        c.execute("""INSERT INTO source_options(id,version) VALUES(?,1)
                     ON CONFLICT(id) DO UPDATE SET archived=0,version=version+1""", (sid,))
        if enabled:
            added.append(sid)
    if added:
        quota.check(c)
    return dict(_snapshot(c), added=added)
