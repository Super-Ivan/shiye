import json
import os
import sqlite3
import subprocess
import tempfile
import unittest
from contextlib import closing
from pathlib import Path

from rss_check import compare, parse

ITEM = """<item><guid isPermaLink="false">note-1</guid><title>通勤</title>
<description>摘要</description><content:encoded><![CDATA[正文 & 细节]]></content:encoded></item>"""


def feed(item=ITEM):
    return ('<rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/">'
            '<channel><title>测试</title><link>https://example.org/</link><description>测试</description>'
            + item + '</channel></rss>').encode()


class Contract(unittest.TestCase):
    def test_restart_and_edit(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "check.sqlite"
            with closing(sqlite3.connect(path)) as db:
                self.assertEqual(compare(db, "a", parse(feed()))["new"], 1)
            with closing(sqlite3.connect(path)) as db:
                self.assertEqual(compare(db, "a", parse(feed()))["unchanged"], 1)
                edited = parse(feed(ITEM.replace("正文", "修改")))
                self.assertEqual(compare(db, "a", edited)["changed"], 1)
                self.assertEqual(compare(db, "b", edited)["new"], 1)
                self.assertEqual(db.execute("SELECT count(*) FROM seen").fetchone()[0], 2)

    def test_invalid_batch(self):
        for xml in [feed(ITEM * 2), feed(ITEM.replace("note-1", "")), feed(""),
                    feed("<item><guid>x</guid><title>t</title></item>"), b"<!DOCTYPE rss>" + feed()]:
            with self.assertRaises(ValueError):
                parse(xml)

    def test_description(self):
        self.assertEqual(parse(feed(ITEM.split("<content:")[0] + "</item>"))["note-1"][1], "摘要")

    @unittest.skipUnless(os.getenv("RADIO_SRC"), "未指定 Radio 源码路径")
    def test_radio_queue(self):
        title, body = parse(feed())["note-1"]
        self.assertEqual(body, "正文 & 细节")
        with tempfile.TemporaryDirectory() as folder:
            payload = dict(dir=folder, filename="note.md", content=f"# {title}\n\n{body}")
            subprocess.run(["node", "--import", "tsx", Path(__file__).with_name("radio_probe.mjs").resolve()],
                           cwd=os.environ["RADIO_SRC"], input=json.dumps(payload).encode(), check=True, timeout=30)
            with closing(sqlite3.connect((Path(folder) / "radio.sqlite").as_uri() + "?mode=ro", uri=True)) as db:
                [(status, raw)] = db.execute("SELECT status, payload_json FROM jobs")
                self.assertEqual(status, "queued")
                self.assertEqual(json.loads(raw)["uploads"][0]["content"], payload["content"])
                self.assertEqual(db.execute("SELECT count(*) FROM programs").fetchone()[0], 1)
