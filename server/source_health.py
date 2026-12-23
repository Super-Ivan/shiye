"""管理员可见的单进程观测值。只读平台汇总，不列举订阅、用户或登录材料。"""
import http.client
import json
import os
import stat
import time

import fetch_control
import fxembed

PLATFORMS = {
    'x': ('X', 'FxEmbed 公共接口优先，RSSHub 访客备用。渠道为最近成功记录'),
    'bili_dynamic': ('B 站动态', '仅公开动态，空结果不代表账号失效'),
    'bili_video': ('B 站视频', '公开投稿'),
    'youtube': ('YouTube', '官方订阅源，暂时故障时尝试公开视频页'),
    'weibo': ('微博', '公开主页'),
    'coolapk_user': ('酷安用户', '公开动态'),
    'coolapk_topic': ('酷安话题', '公开话题'),
    'coolapk_hot': ('酷安热榜', '公开榜单'),
    'telegram': ('Telegram', '公开频道'),
    'rss': ('RSS / Atom', '直接读取订阅地址'),
}
ERRORS = {
    'guest_unavailable': '平台没有向访客提供可读内容',
    'empty_feed': '平台暂未返回可读条目',
    'timeout': '请求超时',
    'rate_limited': '上游限制了访问频率',
    'auth_required': '上游限制访问，请核对公开范围',
    'invalid_feed': '返回内容无法解析为订阅',
    'quota_exceeded': '已达配额',
    'unavailable': '暂时无法获取内容',
}
SAMPLE = '/run/routes-status/memory.json'


def _memory(now):
    # RSSHub 的健康检查每分钟写入一次，Hub 只读这个文件，不接触 Docker 套接字。
    try:
        with open(SAMPLE, 'rb', opener=lambda name,flags: os.open(
                name, flags | getattr(os,'O_NOFOLLOW',0) | getattr(os,'O_NONBLOCK',0))) as f:
            meta = os.fstat(f.fileno())
            if not stat.S_ISREG(meta.st_mode) or meta.st_size > 256:
                return None, None
            data = json.loads(f.read(257))
        stamp, used, limit = data['at'], data['used'], data['limit']
        if (all(type(x) is int for x in (stamp,used,limit)) and 0 <= now-stamp <= 150
                and 0 < used <= limit <= 2**50):
            return round(used/1048576), round(limit/1048576)
    except (OSError, KeyError, ValueError, TypeError, RecursionError):
        pass
    return None, None


def _healthy():
    c = http.client.HTTPConnection('routes',1200,timeout=2)
    try:
        c.request('GET','/healthz')
        reply = c.getresponse()
        return reply.status == 200 and reply.read(16).strip() == b'ok'
    except (OSError, http.client.HTTPException):
        return False
    finally:
        c.close()


def report():
    healthy = _healthy()
    now = int(time.time())
    used, limit = _memory(now) if healthy else (None,None)
    rows = []
    stats = fetch_control.snapshot()
    for kind,(label,auth) in PLATFORMS.items():
        data = stats[kind]
        detail = {}
        if kind=='x':
            detail=dict(path=data.get('path',''),partial=data.get('partial',False),
                        api_cooldown_until=fxembed.snapshot()['api_cooldown_until'])
        rows.append(dict(kind=kind,label=label,auth=auth,provider=data.get('provider',''),error=ERRORS.get(data['last_error'],''),**detail,
                         **{k:data[k] for k in ('last_success','failures','avg_ms','next_retry',
                                               'running','queued','reused')}))
    return dict(now=now,platforms=rows,rsshub=dict(healthy=healthy,memory_mb=used,limit_mb=limit))
