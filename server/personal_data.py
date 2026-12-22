"""只导出当前阅读空间。输出白名单与 SQLite 备份相互独立。"""
import json
import re
import zipfile
from xml.etree import ElementTree as xml

import store


class Stream:
    """zipfile 使用非定位输出，逐段发送，避免将整个库写入临时盘。"""
    def __init__(self):
        self.buf=bytearray()

    def write(self,chunk):
        self.buf.extend(chunk)
        return len(chunk)

    def flush(self):
        pass

    def take(self):
        value=bytes(self.buf)
        self.buf.clear()
        return value


def encode(value):
    return (json.dumps(value,ensure_ascii=False,separators=(',',':'))+'\n').encode()


def clean(text):
    return re.sub(r'[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]','',text)


def catalog(c):
    sources=[dict(row) for row in c.execute("""SELECT s.id,s.name,s.category,s.enabled,
        CASE WHEN s.category='subscription' THEN s.url ELSE '' END url,
        coalesce(o.label,'') AS label,coalesce(o.method,'') AS method,coalesce(o.archived,0) AS archived
        FROM sources s LEFT JOIN source_options o ON o.id=s.id ORDER BY s.id""")]
    import x_sources
    flags=x_sources.preferences(c)
    for source in sources:
        if x_sources.handle(source['url']):
            source.update(zip(x_sources.FIELDS,flags.get(source['id'],x_sources.DEFAULT)))
    groups=[row[0] for row in c.execute("""SELECT label FROM source_groups UNION
        SELECT label FROM source_options WHERE label<>'' ORDER BY label""")]
    return dict(format='shiye-1',user=store.space.get(),generated=store.now(),groups=groups,sources=sources)


def opml(data):
    root=xml.Element('opml',version='2.0')
    xml.SubElement(xml.SubElement(root,'head'),'title').text='拾页订阅'
    body=xml.SubElement(root,'body')
    folders={label:xml.SubElement(body,'outline',text=clean(label)) for label in data['groups']}
    for row in data['sources']:
        if row['enabled'] and not row['archived'] and row['url'].startswith('https://'):
            xml.SubElement(folders.get(row['label'],body),'outline',type='rss',text=clean(row['name']),
                           xmlUrl=clean(row['url']))
    return xml.tostring(root,encoding='utf-8',xml_declaration=True)


def archive(c,authorized):
    data=catalog(c)
    sink=Stream()
    with zipfile.ZipFile(sink,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=3) as z:
        z.writestr('subscriptions.json',encode(data))
        z.writestr('subscriptions.opml',opml(data))
        yield sink.take()
        rows=c.execute("""SELECT i.id,i.source,i.title,i.url,coalesce(i.body,public_text(i.id,0)) body,i.published,i.collected,
            i.updated,i.revision,i.active,coalesce(s.read,0) AS read,coalesce(s.starred,0) AS starred
            FROM items i LEFT JOIN state s ON s.id=i.id ORDER BY i.seq""")
        with z.open('articles.jsonl','w',force_zip64=True) as articles:
            for row in rows:
                articles.write(encode(dict(row)))
                if len(sink.buf)>=65536:
                    if not authorized():
                        return
                    yield sink.take()
    if authorized():
        yield sink.take()
