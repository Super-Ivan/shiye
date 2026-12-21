"""从本站固定的个人投递客户端文件生成无配置工具包。"""
import hashlib
import io
import json
from functools import lru_cache
from pathlib import Path
import zipfile

PATH = '/api/v1/agent-kit.zip'
README = """# 拾页个人投递

本包由签发授权的 Hub 生成，仅使用 Python 3.11 及以上版本的标准库。
先核对授权说明中的本站地址和工具包 SHA-256，摘要不一致时不要执行。
把 grant.json、hub.json 和队列放在工具目录外的私有目录，只有使用者本人可读写。
将 sample.json 复制为 report.json，按授权替换 agent_id 和 task_id。
替换 published_at 为 UTC 时间，每批使用唯一 batch_id；同批重试不得更改内容。
按授权说明执行 agent_sender.py。公网方式使用 --remote，实际传输经本站 /api/v1/deliver，
内网直投 /inbox/v1/submit。明文 HTTP 只适用于用户指定的可信局域网。
先用虚构样本确认签名回执，未确认时保留原队列，不能把超时当成成功。
不要将授权文件、口令、密钥或队列交给第三方。泄露时由本人在拾页撤销或轮换。
"""
SAMPLE = dict(version=1,agent_id='assistant',task_id='daily',batch_id='sample-001',
              published_at='2026-01-01T08:00:00Z',title='样例日报',
              items=[dict(id='entry-001',revision=1,title='测试条目',body='虚构内容，仅用于验证投递。')])


@lru_cache(maxsize=1)
def bundle():
    root=Path(__file__).resolve().parent
    files={name:(root/name).read_bytes() for name in
           ('agent_sender.py','agent_remote.py','inbox_protocol.py')}
    files['README.md']=README.encode()
    files['sample.json']=json.dumps(SAMPLE,ensure_ascii=False,indent=2).encode()
    buf=io.BytesIO()
    with zipfile.ZipFile(buf,'w') as z:
        for name,body in files.items():
            z.writestr(zipfile.ZipInfo(name),body,compress_type=zipfile.ZIP_DEFLATED)
    raw=buf.getvalue()
    return raw,hashlib.sha256(raw).hexdigest()
