"""单进程内的短期限流，长期抓取预算另存于成员库。"""
from collections import deque
import threading
import time

_guard=threading.Lock()
_recent={}


def allow(account,action,maximum,period=60):
    # 仅供已验证身份和固定操作名使用，不按用户提交的 URL 或 IP 建表。
    with _guard:
        now=time.monotonic()
        key=(account,action)
        events=_recent.setdefault(key,deque())
        while events and events[0]<=now-period:
            events.popleft()
        if len(events)>=maximum:
            return False
        events.append(now)
        return True
