"""可选的 Gunicorn gthread 双入口。只为受限手机端口切换解析配置。"""
from gunicorn.workers.gthread import ThreadWorker
import mobile_gateway


class _Plain:
    is_ssl=False
    certfile=keyfile=None

    def __init__(self, base):
        self.base=base

    def __getattr__(self, name):
        return getattr(self.base,name)


class MobileWorker(ThreadWorker):
    def handle(self, conn):
        # Gunicorn 27.0.1 的 TConn.init 在这里之后才包装 TLS。
        # 不修改共享配置，不依赖用户可提供的 Host 或转发头决定协议。
        if not self.cfg.is_ssl:
            raise RuntimeError('TLS required for the LAN listener')
        if mobile_gateway.proxy_http() and conn.sock.getsockname()[1]==8444:
            conn.cfg=_Plain(self.cfg)
        return super().handle(conn)
