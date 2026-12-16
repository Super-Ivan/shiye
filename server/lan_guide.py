"""只含固定 HTTPS 导航，不导入 Hub，也不转发请求。"""
import logging
import ipaddress
import os
from flask import Flask,request,Response

LINKS={
    '/reader/':('拾页信息中心','https://192.168.0.42:18443/','阅读、配对和管理订阅'),
    '/radio/':('个人电台','https://192.168.0.42:18080/','播放节目和查看收件箱'),
    '/bridge/':('FeedBridge','https://192.168.0.42:18481/','选择笔记并确认投递'),
}
app=Flask(__name__,static_folder=None)
LAN=os.getenv('GUIDE_LAN')=='1'
NETWORK=ipaddress.ip_network('192.168.0.0/24' if LAN else '127.0.0.1/32')
HOST='192.168.0.42:19545' if LAN else '127.0.0.1:19545'


@app.before_request
def route():
    # 同 IP 不同端口的网页可能附带普通 Cookie。本页无需任何身份信息。
    request.environ.pop('HTTP_COOKIE',None)
    target=request.environ.get('RAW_URI',request.environ.get('REQUEST_URI',''))
    if (not request.remote_addr or ipaddress.ip_address(request.remote_addr) not in NETWORK or request.host!=HOST or
        request.method!='GET' or target!=request.path or request.query_string or request.content_length
        or any(k.lower().startswith(('x-forwarded-','cf-')) for k in request.headers.keys())
        or any(k in request.headers for k in ('Authorization','Forwarded','X-Real-IP','Transfer-Encoding'))):
        return Response(status=403)
    if target in LINKS:
        return Response(status=302,headers={'Location':LINKS[target][1]})
    if target!='/':
        return Response(status=404)
    cards=''.join(f'<a href="{url}"><b>{name} ↗</b><small>{hint}</small></a>' for name,url,hint in LINKS.values())
    return Response("""<!doctype html><html lang="zh"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>家庭信息服务</title>
<style>body{max-width:480px;margin:8vh auto;padding:20px;background:#f4f8f6;color:#17392e;font:16px/1.6 system-ui}
a{display:block;padding:20px;border-radius:14px;background:white;margin:12px 0;text-decoration:none;color:#076751}
small{display:block;color:#546a63}h1{font-size:26px}</style>
<h1>家庭信息服务</h1><p>仅供家庭内网导航。请在核对过的 HTTPS 页面登录。</p>"""+cards+"</html>",mimetype='text/html')


@app.after_request
def headers(response):
    response.headers.update({'Content-Security-Policy':"default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
                             'Referrer-Policy':'no-referrer','Cache-Control':'no-store','X-Content-Type-Options':'nosniff'})
    return response


if __name__=='__main__':
    logging.getLogger('werkzeug').disabled=True
    app.run(host='127.0.0.1',port=19545,debug=False)

