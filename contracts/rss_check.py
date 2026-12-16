"""Offline acceptance checks for UTF-8 RSS 2.0 snapshots from one source."""
import argparse
import hashlib
import sqlite3
import xml.etree.ElementTree as ET
from pathlib import Path

FULL = "{http://purl.org/rss/1.0/modules/content/}encoded"
LIMIT = 8 * 1024 * 1024


def parse(data):
    if len(data) > LIMIT or b"\0" in data:
        raise ValueError("快照过大或含空字节")
    xml = data.decode("utf-8-sig")
    if "<!DOCTYPE" in xml:
        raise ValueError("不接受 DTD")
    root = ET.fromstring(xml)
    items = root.findall("channel/item")
    if root.tag != "rss" or root.get("version") != "2.0" or not items:
        raise ValueError("需要非空 RSS 2.0 快照")
    result = {}
    for item in items:
        guid = (item.findtext("guid") or "").strip()
        title = (item.findtext("title") or "").strip()
        body = (item.findtext(FULL) or "").strip() or (item.findtext("description") or "").strip()
        if not guid or guid in result or not title or not body:
            raise ValueError("缺少 GUID、标题、正文或同批 GUID 重复")
        result[guid] = (title, body)
    return result


def compare(db, source, items):
    """Store fingerprints only. Disappearance from a rolling feed is not deletion."""
    if not source.strip():
        raise ValueError("来源不能为空")
    counts = dict(new=0, changed=0, unchanged=0)
    with db:
        db.execute("CREATE TABLE IF NOT EXISTS seen (key TEXT PRIMARY KEY, digest TEXT NOT NULL)")
        for guid, (title, body) in items.items():
            key = hashlib.sha256(f"{source}\0{guid}".encode()).hexdigest()
            digest = hashlib.sha256(f"{title}\0{body}".encode()).hexdigest()
            old = db.execute("SELECT digest FROM seen WHERE key=?", (key,)).fetchone()
            status = "new" if not old else "unchanged" if old[0] == digest else "changed"
            counts[status] += 1
            db.execute("INSERT OR REPLACE INTO seen VALUES (?,?)", (key, digest))
    return counts


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("snapshots", type=Path, nargs="+")
    parser.add_argument("--single-edit", action="store_true", help="同一篇笔记修改前后两份单条快照")
    args = parser.parse_args()
    if args.single_edit and len(args.snapshots) != 2:
        parser.error("需要两份快照")
    db = sqlite3.connect(":memory:")
    for n, path in enumerate(args.snapshots, 1):
        try:
            with path.open("rb") as fp:
                items = parse(fp.read(LIMIT + 1))
            counts = compare(db, "sample", items)
        except (OSError, ValueError, ET.ParseError):
            parser.error(f"第 {n} 份快照无法读取或不符合约定")
        print(n, counts)
        if args.single_edit and (len(items) != 1 or (n == 2 and counts["changed"] != 1)):
            parser.error("应为同一 GUID 且标题或正文发生变化")
