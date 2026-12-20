"""手机个人导出。单 worker 内一次保留一份未完成的匿名临时 ZIP。"""
import base64
import hashlib
import secrets
import tempfile
import threading
import time

import personal_data

MAX_SIZE=48*1024*1024
CHUNK=900*1024
IDLE=90
LIFETIME=1200
_lock=threading.Lock()
_pending=None


class Export:
    def __init__(self,owner):
        self.owner=owner
        self.file=tempfile.TemporaryFile()
        self.end=time.monotonic()+LIFETIME
        self.timer=None
        self.cursor=None
        self.digest=hashlib.sha256()

    def close(self):
        if self.timer:
            self.timer.cancel()
        self.file.close()

    def expire(self,token):
        global _pending
        with _lock:
            if _pending is self and self.cursor==token:
                self.close()
                _pending=None

    def more(self):
        if self.timer:
            self.timer.cancel()
        self.cursor=secrets.token_hex(24)
        self.deadline=min(self.end,time.monotonic()+IDLE)
        self.timer=threading.Timer(IDLE,self.expire,args=(self.cursor,))
        self.timer.daemon=True
        self.timer.start()
        return self.cursor


def download(c,owner,cursor=None):
    """owner 只由核验过的账号、设备及当前口令版本构成。游标一次一换。"""
    global _pending
    if not _lock.acquire(False):
        return {'error':'slow_down'},429
    try:
        if _pending and time.monotonic()>=_pending.deadline:
            _pending.close()
            _pending=None
        if cursor is None:
            if _pending and _pending.owner!=owner:
                return {'error':'slow_down'},429
            if _pending:
                _pending.close()
                _pending=None
            stream=Export(owner)
            try:
                for part in personal_data.archive(c,lambda:True):
                    if stream.file.tell()+len(part)>MAX_SIZE:
                        stream.close()
                        return {'error':'export_large'},413
                    stream.digest.update(part)
                    stream.file.write(part)
                stream.size=stream.file.tell()
                stream.file.seek(0)
            except BaseException:
                stream.close()
                raise
        else:
            stream=_pending
            if not stream or stream.owner!=owner or not secrets.compare_digest(cursor,stream.cursor):
                return {'error':'export_expired'},410
        _pending=None
        try:
            chunk=stream.file.read(CHUNK)
            result=dict(chunk=base64.b64encode(chunk).decode(),size=stream.size,
                        sha256=stream.digest.hexdigest(),cursor='')
            if stream.file.tell()<stream.size:
                result['cursor']=stream.more()
                _pending=stream
            return result
        finally:
            if not _pending:
                stream.close()
    finally:
        _lock.release()
