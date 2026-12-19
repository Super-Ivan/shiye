"""离线导出同一 Agent、同一任务的 v1 报告。只写新文件，不访问网络。"""
import argparse
from email.utils import formatdate
from html import escape
import os
from pathlib import Path
from urllib.parse import urlsplit
from xml.etree import ElementTree as ET

import inbox_protocol as wire


MAX_BYTES = 4_000_000  # 与 Hub 的单次下载上限一致。
MAX_ITEMS = 1000
MAX_INPUT = 4 * MAX_BYTES


def _reports(paths):
    total = 0
    for path in paths:
        wire.require(path.is_file() and not path.is_symlink())
        with path.open('rb') as source:
            raw = source.read(wire.LIMIT + 1)
        total += len(raw)
        wire.require(len(raw) <= wire.LIMIT and total <= MAX_INPUT)
        yield wire.loads(raw)


def render(reports, title, link):
    wire.string(title, 180)
    wire.string(link, 2048)
    url = urlsplit(link)
    wire.require(link.startswith('https://') and url.hostname and url.username is None
                 and url.port in (None, 443) and '\\' not in link and not any(c.isspace() for c in link))
    owner, batches, revisions, latest = None, {}, {}, {}
    for report in reports:
        stamp = wire.validate(report)
        identity = (report['agent_id'], report['task_id'])
        if owner is None:
            owner = identity
        wire.require(owner == identity)
        digest = wire.digest(wire.encode(report))
        wire.require(batches.setdefault(report['batch_id'], digest) == digest)
        for item in report['items']:
            key, rev = item['id'], item['revision']
            fingerprint = wire.digest(wire.encode(item))
            saved, first = revisions.get((key, rev), (fingerprint, stamp))
            wire.require(saved == fingerprint)
            revisions[key, rev] = fingerprint, min(first, stamp)
            # 重复投递同一修订不刷新时间。更新时优先比较修订号。
            if key not in latest or (rev, -stamp) > latest[key][:2]:
                latest[key] = (rev, -stamp, item)
            wire.require(len(latest) <= MAX_ITEMS)
    wire.require(latest)
    # Hub 按时间保护已收录的版本。拒绝同一条目在版本升高时回拨发布时间。
    prior = {}
    for (key, _), (_, stamp) in sorted(revisions.items()):
        wire.require(stamp >= prior.get(key, 0))
        prior[key] = stamp

    rss = ET.Element('rss', version='2.0')
    channel = ET.SubElement(rss, 'channel')
    ET.SubElement(channel, 'title').text = title
    ET.SubElement(channel, 'link').text = link
    ET.SubElement(channel, 'description').text = title
    for key in sorted(latest, key=lambda k: (latest[k][1], k)):
        _, negative_stamp, item = latest[key]
        node = ET.SubElement(channel, 'item')
        guid = wire.digest(wire.encode([*owner, key]))
        ET.SubElement(node, 'guid', isPermaLink='false').text = guid
        ET.SubElement(node, 'title').text = item['title']
        ET.SubElement(node, 'pubDate').text = formatdate(-negative_stamp, usegmt=True)
        if item.get('url'):
            ET.SubElement(node, 'link').text = item['url']
        # 读者端会按 HTML 解释 description。先转义正文，XML 层由序列化器处理。
        text = '\n\n'.join(x for x in (item.get('summary'), item['body']) if x)
        ET.SubElement(node, 'description').text = escape(text, quote=False)
    data = ET.tostring(rss, encoding='utf-8', xml_declaration=True)
    wire.require(len(data) <= MAX_BYTES and b'\xef\xbf\xbe' not in data and b'\xef\xbf\xbf' not in data)
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--title', required=True, help='公开频道标题')
    parser.add_argument('--link', required=True, help='频道的 HTTPS 主页')
    parser.add_argument('--output', type=Path, required=True, help='新建 RSS 文件，已有文件不会覆盖')
    parser.add_argument('reports', nargs='+', type=Path, help='同一来源的 v1 JSON 文件')
    args = parser.parse_args()
    try:
        data = render(_reports(args.reports), args.title, args.link)
        with os.fdopen(os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), 'wb') as dest:
            dest.write(data)
    except FileExistsError:
        parser.exit(1, '输出已存在，请指定其他文件名。\n')
    except (ValueError, TypeError, OSError, OverflowError, RecursionError):
        parser.exit(1, '未能导出，请检查输入、来源、批次、修订、大小和文件权限。\n')
    print('RSS 已在本地生成。发布前请自行核对正文、摘要和链接是否可公开。')


if __name__ == '__main__':
    main()
