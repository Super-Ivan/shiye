"""把订阅正文转换成受限的原生排版指令。保留文字，不把原始 HTML 交给 WebView。"""
import json
import re
from html.parser import HTMLParser
from urllib.parse import quote, urljoin, urlsplit, urlunsplit


BARE_LINK = re.compile(r'''(?<![a-zA-Z0-9_:/@="'])https?://[^\s<>"'，。！？、；（）【】《》“”‘’]+''', re.I)


def video_placeholder(text):
    return re.fullmatch(r'(?:\[视频无法显示\]|视频无法(?:显示|播放)|无法(?:显示|播放)视频|'
                        r'(?:您|你)的浏览器不支持(?:播放)?视频)[。！!]?', text.strip())


def body_link(raw, base, validate):
    """只生成可点击的公网域名候选，不解析 DNS、不预取。"""
    if not raw or not raw.strip() or len(raw)>2048 or re.search(r'[\x00-\x1f\x7f\\]', raw):
        return ''
    if not raw.isascii():
        # 热搜词可能直接写在查询串中。保留 URL 分隔符与已有百分号转义。
        raw=quote(raw.strip(),safe="/:?#[]@!$&'()*+,;=%")
    url = article_link(raw, base, validate)[0]
    if not url:
        return ''
    host = urlsplit(url).hostname
    if (not re.fullmatch(r'(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]*',host)
            or host.endswith(('.local','.localhost','.internal','.lan','.home','.onion'))):
        return ''
    # 正文保留楼层等片段，原文身份与图片仍沿用原来的去片段规则。
    fragment = raw.strip().partition('#')[2]
    if fragment and fragment.isascii() and not re.search(r'\s',fragment) and len(url)+len(fragment)<2048:
        return url+'#'+fragment
    return url


def article_link(raw, base, validate):
    if not raw:
        return '', ''
    try:
        p = urlsplit(urljoin(base, raw.strip()))
        if p.scheme == 'http' and p.port in (None, 80) and p.hostname and p.username is None:
            # 只是供用户点击的 HTTPS 候选，Hub 不探测正文，不在后台发出 HTTP 请求。
            url = validate(urlunsplit(('https', p.hostname, p.path, p.query, '')))
            return url, 'http://' + url[8:]
        return validate(p.geturl()), ''
    except ValueError:
        return '', ''


class Layout(HTMLParser):
    blocks = {'p', 'div', 'article', 'section', 'figure', 'figcaption', 'li', 'pre',
              'blockquote', 'tr', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6'}
    skip = {'script', 'style', 'iframe', 'object', 'svg', 'form', 'template', 'video', 'audio'}
    style = {'b':'b', 'strong':'b', 'em':'i', 'i':'i', 'code':'code', 'pre':'pre',
             'blockquote':'quote', 'figcaption':'caption', 'a':'link',
             **{'h'+str(i):'heading' for i in range(1,7)}}

    def __init__(self, base, validate, links_only=False, weibo=False):
        super().__init__()
        self.base, self.validate = base, validate
        self.links_only = links_only
        self.weibo = weibo
        self.marks, self.hidden, self.parts = [], [], []
        self.gap = 0
        self.images = 0
        self.size = 0

    def emit(self, item):
        self.size += len(item.get('text','')) + len(item.get('link','')) + len(item.get('src',''))
        if len(self.parts) >= 4096 or self.size > 180000:
            raise OverflowError()
        if self.gap and self.parts:
            item['break'] = self.gap
        self.gap = 0
        self.parts.append(item)

    def handle_starttag(self, tag, attrs):
        if tag in self.skip:
            self.hidden.append(tag)
        if self.hidden:
            return
        values = dict(attrs)
        if tag in self.blocks or tag=='hr':
            self.gap = 2
        elif tag=='br':
            self.gap = max(self.gap,1)
        if tag=='li':
            self.handle_data('• ')
        if tag in self.style:
            if len(self.marks)>=48:
                raise OverflowError()
            mark = self.style[tag]
            value = True
            if mark=='link':
                value = body_link(values.get('href'), self.base, self.validate)
            self.marks.append((tag,mark,value))
        if tag=='img' and not self.links_only and self.images<100:
            for attr in ('data-src','data-original','src'):
                src,_ = article_link(values.get(attr),self.base,self.validate)
                if src:
                    break
            if not src or any((values.get(k) or '').strip() in ('0','1','2') for k in ('width','height')):
                return
            self.emit(dict(src=src,alt=(values.get('alt') or '')[:180]))
            self.images+=1

    def handle_endtag(self, tag):
        if self.hidden:
            if tag==self.hidden[-1]:
                self.hidden.pop()
            return
        if tag in self.style:
            for n in range(len(self.marks)-1,-1,-1):
                if self.marks[n][0]==tag:
                    del self.marks[n:]
                    break
        if tag in self.blocks:
            self.gap = 2

    def handle_data(self, text):
        if self.hidden or (self.weibo and video_placeholder(text)):
            return
        item={k:v for _,k,v in self.marks if v}
        if not item.get('pre'):
            if '\n' in text and not text.strip():
                return
            text=re.sub(r'\s+',' ',text)
            if self.gap or not self.parts or 'src' in self.parts[-1]:
                text=text.lstrip()
        if not any(mark in ('link','pre','code') for _,mark,_ in self.marks):
            start = scanned = 0
            in_tag = False
            for match in BARE_LINK.finditer(text):
                # 转义成普通文字的标签属性不能被提升为可点击的链接。
                left=text.rfind('<',scanned,match.start())
                right=text.rfind('>',scanned,match.start())
                scanned=match.end()
                if left!=right:
                    in_tag=left>right
                if in_tag:
                    continue
                label = match.group().rstrip('.,;!?')
                if label.endswith(')') and label.count(')') > label.count('('):
                    label = label[:-1]
                target = body_link(label, '', self.validate)
                if target:
                    if start < match.start():
                        self.emit(dict(item,text=text[start:match.start()]))
                    self.emit(dict(item,text=label,link=target))
                    start = match.start()+len(label)
            text = text[start:]
        if text:
            self.emit(dict(item,text=text))


def document(body, base, http, validate, *, links_only=False, weibo=False):
    result={'http_original':http} if http else {}
    html = re.search(r'<(?:p|div|img|a|li|h[1-6]|pre|code|blockquote|strong|b|br|figure)\b',body,re.I)
    if html or BARE_LINK.search(body):
        parser=Layout(base,validate,links_only,weibo)
        try:
            parser.feed(body if html else '<br>'.join(body.splitlines()))
            parser.close()
            if any(p.get('link') or (html and not links_only and (p.get('src') or p.get('text','').strip()))
                   for p in parser.parts):
                result['parts']=parser.parts
        except (OverflowError,ValueError,AssertionError,RecursionError):
            pass
    return json.dumps(result,ensure_ascii=False,separators=(',',':')) if result else ''
