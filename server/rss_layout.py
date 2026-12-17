"""把订阅正文转换成受限的原生排版指令。保留文字，不把原始 HTML 交给 WebView。"""
import json
import re
from html.parser import HTMLParser
from urllib.parse import urljoin, urlsplit, urlunsplit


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

    def __init__(self, base, validate):
        super().__init__()
        self.base, self.validate = base, validate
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
                value = article_link(values.get('href'), self.base, self.validate)[0]
            self.marks.append((tag,mark,value))
        if tag=='img' and self.images<100:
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
        if self.hidden:
            return
        item={k:v for _,k,v in self.marks if v}
        if not item.get('pre'):
            if '\n' in text and not text.strip():
                return
            text=re.sub(r'\s+',' ',text)
            if self.gap or not self.parts or 'src' in self.parts[-1]:
                text=text.lstrip()
        if text:
            self.emit(dict(item,text=text))


def document(body, base, http, validate):
    result={'http_original':http} if http else {}
    if re.search(r'<(?:p|div|img|a|li|h[1-6]|pre|code|blockquote|strong|b|br|figure)\b',body,re.I):
        parser=Layout(base,validate)
        try:
            parser.feed(body)
            parser.close()
            if parser.parts and any(p.get('src') or p.get('text','').strip() for p in parser.parts):
                result['parts']=parser.parts
        except (OverflowError,ValueError,AssertionError,RecursionError):
            pass
    return json.dumps(result,ensure_ascii=False,separators=(',',':')) if result else ''
