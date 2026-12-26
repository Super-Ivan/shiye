import logging
from http.client import HTTPException as UpstreamError
import os
import ipaddress
import secrets
import sqlite3
import threading
import hashlib
import hmac
import json
import ssl
import base64
import re
from pathlib import Path
from functools import lru_cache
from contextlib import contextmanager

from flask import Flask, abort, g, request, send_from_directory, has_request_context
from werkzeug.exceptions import HTTPException
from werkzeug.datastructures import ImmutableMultiDict
from urllib.parse import parse_qsl

import feeds
import source_preview
import fetch_control
import x_sources
import fxembed
import mobile_access
import mobile_gateway
import rss_media
import manual as notes
import snapshots
import browser_auth as browser
import store
import accounts
import identity_index
import service_metrics
import login_transport
import registration
import http_networks
import hot_boards
import source_shares
import device_recovery
import agent_grants
import discovery
import unread
import agent_kit
import inbox
import inbox_protocol as wire
import lifecycle
import personal_data
import mobile_export
import quota
import throttle
from flask import Response, stream_with_context
from manage import make_code
from store import init, ingest, now, query, expose, FIELDS, JOIN

app = Flask(__name__,static_folder=None)
accounts.validate_primary()
app.wsgi_app=mobile_gateway.wrap(app.wsgi_app)
admins={}
browser_seed=secrets.token_bytes(32)
attempts={}
pair_attempts={}


@contextmanager
def db(write=False):
    # 以本次请求认证出的账号打开数据库，在业务读写所用的事务中再核对设备。
    with store.db(write) as c:
        if not accounts.enabled(c):
            if has_request_context():
                abort(401)
            raise PermissionError('disabled account')
        if has_request_context():
            if 'key' in g and not c.execute('SELECT 1 FROM devices WHERE key=?',(g.key,)).fetchone():
                abort(401)
            if 'personal' in g and mobile_access.personal_device(
                    c,request.environ['shiye.origin'],g.personal['credential'])!=g.key:
                abort(401)
            if 'admin' in g and not valid_admin(g.admin):
                abort(401)
        yield c


def allowed_network(value):
    network=ipaddress.IPv4Network(value)
    blocks=('127.0.0.1/32','10.0.0.0/8','172.16.0.0/12','192.168.0.0/16')
    if not any(network.subnet_of(ipaddress.IPv4Network(block)) for block in blocks):
        raise ValueError('HUB_NETWORK must be a private IPv4 subnet or loopback')
    return network


lan=allowed_network(os.getenv('HUB_NETWORK','127.0.0.1/32'))
app.config['MAX_CONTENT_LENGTH'] = 8192
init()
identity_index.warm()
lock = threading.Lock()
status = dict(running=False, finished=0)
manual = 0
member_jobs={}
fetch_pool=fetch_control.FetchPool()
releases=Path('/releases')
public_cert=Path('/tls/hub.crt')
packages={
    r'Shiye-[0-9]+\.[0-9]+\.[0-9]+\.apk':'拾页 · Android 8+',
}


@lru_cache(maxsize=12)
def checksum(path,mtime,size):
    digest=hashlib.sha256()
    with path.open('rb') as f:
        for block in iter(lambda:f.read(1024*1024),b''):
            digest.update(block)
    return digest.hexdigest()


def package_label(name):
    label=next((v for k,v in packages.items() if re.fullmatch(k,name)),None)
    if label:
        path=releases/name
        if not path.is_symlink() and path.is_file() and path.stat().st_nlink==1:
            return label


@app.get('/admin/source-health')
def source_health():
    with lock:
        if not valid_admin(g.admin) or store.space.get()!=accounts.OWNER:
            return {'error':'denied'},403
    import source_health as health
    return dict(health.report(),service=service_metrics.summary(fetch_pool))


@app.get('/admin/releases')
def downloads():
    entries=[]
    if releases.is_dir():
        for path in sorted(releases.iterdir(),reverse=True):
            label=package_label(path.name)
            if label:
                stat=path.stat()
                entries.append(dict(name=path.name,label=label,size=stat.st_size,
                    sha256=checksum(path,stat.st_mtime_ns,stat.st_size)))
    return {'files':entries}


@app.get('/admin/releases/<name>')
def download(name):
    if not package_label(name):
        return {'error':'missing'},404
    return send_from_directory(releases,name,as_attachment=True,mimetype='application/octet-stream')


def reserve_fetch(*,adding=False):
    if not store.original_space():
        with db(True) as c:
            quota.charge(c,adding=adding)


def refresh(source):
    if not store.original_space() and source['url'].startswith('local:'):
        return
    flags=source.get('_x_flags',x_sources.DEFAULT) if isinstance(source,dict) else x_sources.DEFAULT
    def unchanged(c):
        return not x_sources.handle(source['url']) or x_sources.preferences(c).get(source['id'],x_sources.DEFAULT)==flags
    try:
        rows = fetch_control.rows(source['url'],reserve_fetch,background=True,flags=flags)
        if source['category']=='hot' and source['url'] in hot_boards.ROUTES:
            rows=hot_boards.normalize(source['url'],rows)
        with db(True) as c:
            if unchanged(c) and c.execute('SELECT 1 FROM sources WHERE id=? AND url=? AND enabled',(source['id'],source['url'])).fetchone():
                ingest(c, source, rows)
                source_shares.complete_name(c,source["id"],source["url"],rows)
                quota.check(c)
    except fxembed.NoUpdates:
        # 空订阅快照或 204 表示相应时间范围内没有更新，不删除旧内容，也不将空来源标成首次成功。
        with db(True) as c:
            if unchanged(c):
                c.execute("""UPDATE sources SET due=?, failures=0,
                    last_success=CASE WHEN last_success>0 THEN ? ELSE 0 END,
                    error=CASE WHEN last_success>0 THEN '' ELSE 'empty_feed' END
                    WHERE id=? AND url=? AND enabled""",(now()+1800,now(),source['id'],source['url']))
    except quota.Exceeded as exc:
        # 事务回滚也会还原 due，单独推迟重试以免每分钟重复下载同一批。
        if exc.resource!='fetches':
            with db(True) as c:
                c.execute("""UPDATE sources SET due=max(due,?),error='quota_exceeded'
                             WHERE id=? AND url=? AND enabled""",(now()+1800,source['id'],source['url']))
    except Exception as exc:
        code = fetch_control.code_for(exc)
        due = now()+fetch_control.backoff(code, source['failures'])
        if isinstance(exc,fxembed.RouteLimited):due=max(due,now()+exc.retry_after)
        fetch_control.retry(source['url'],due)
        logging.warning('source=%d failure=%s',source['id'],code)
        with db(True) as c:
            if not unchanged(c):return
            c.execute('UPDATE sources SET error=?,failures=failures+1,due=? WHERE id=? AND url=? AND enabled',
                      (code,due,source['id'],source['url']))


def job_state():
    name=store.space.get()
    return status if store.original_space() else member_jobs.setdefault(name,dict(running=False,finished=0,manual=0))


def manual_ready():
    return now()-(manual if store.original_space() else job_state()['manual'])>=30


def mark_manual():
    global manual
    if store.original_space():
        manual=now()
    else:
        job_state()['manual']=now()


def _fetch(task):
    name,row=task
    with store.use(name):
        try:
            if row.get('_verify'):
                # 在共享线程池等待期间用户可能已暂停、删除或编辑此来源。
                with db() as c:
                    if not c.execute("""SELECT 1 FROM sources WHERE id=? AND url=? AND enabled
                            AND error='pending' AND failures=0 AND due<=?""",
                            (row['id'],row['url'],now())).fetchone():
                        return
            refresh(row)
        except PermissionError:
            pass  # 排队期间停用的账号不再落库。
        except Exception as exc:
            # 单源复检或写回失败不能提前释放整批的 running 标记。仍待验证的源留给定时扫描。
            logging.error('source refresh failed: %s',type(exc).__name__)


def automatic_fetch():
    return os.getenv('HUB_SCHEDULE')=='1' and __name__!='__main__'


def _fetch_source(name,kind,source):
    _fetch((name,source))


def _run_batch(force,sid,verify):
    if verify and not automatic_fetch():
        return
    with db() as c:
        if not store.original_space() and quota.info(c)['blocked']:
            return
        sources = c.execute("""SELECT * FROM sources WHERE enabled AND category NOT IN ('agent','knowledge') AND url NOT LIKE ? AND (? IS NULL OR id=?)
            AND (due<=? OR (? AND failures=0))""",(notes.PREFIX+'%',sid,sid,now(),force)).fetchall()
        if verify:
            # 导入提交与定时扫描可能重叠，只补抓还没验证过的新增来源。
            sources=[s for s in sources if s['id'] in verify and s['error']=='pending' and not s['failures']]
        prefs=x_sources.preferences(c)
        sources=[dict(s,_x_flags=prefs.get(s['id'],x_sources.DEFAULT),_verify=bool(verify)) for s in sources]
    jobs=[fetch_pool.submit(_fetch_source,store.space.get(),fetch_control.platform(s['url']),s,
                            hot=s['category']=='hot',url=s['url']) for s in sources]
    for job in jobs:
        job.result()


def run(force,sid=None,verify=None):
    while True:
        try:
            _run_batch(force,sid,verify)
        except Exception as exc:
            logging.error('refresh failed: %s',type(exc).__name__)
        # 取走新请求和释放运行标记共用同一把锁，避免任务收尾时漏掉导入。
        with lock:
            job=job_state()
            verify=job.pop('verify',None)
            if not verify:
                job.update(running=False,finished=now())
                return
            force,sid=False,None


def run_for(name,force,sid,verify=None):
    with store.use(name):
        run(force,sid,verify)


def start(force=False,sid=None,*,verify=None):
    with lock:
        job=job_state()
        if job['running']:
            if verify:
                job.setdefault('verify',set()).update(verify)
                return True
            return False
        if force and not manual_ready():
            return False
        if force:
            mark_manual()
        job['running']=True
        try:
            threading.Thread(target=run_for,args=(store.space.get(),force,sid,verify),daemon=True).start()
        except RuntimeError:
            job['running']=False
            if not verify:
                raise
            logging.warning('share verification deferred to scheduler')
            return False
        return True


def _expire_runtime():
    # 维护历史失败窗口，避免漫游设备和长期停用账号留下空记录。保留在途任务及有效限流。
    current=now()
    with lock:
        for key,entry in list(admins.items()):
            if entry[0]<=current:
                del admins[key]
        for ip,entries in list(attempts.items()):
            if not any(t>current-60 for t,_ in entries):
                del attempts[ip]
        for ip,entries in list(pair_attempts.items()):
            if not any(t>current-60 for t in entries):
                del pair_attempts[ip]
        for name,job in list(member_jobs.items()):
            if not job['running'] and not job.get('verify') and max(job['finished'],job.get('manual',0))<=current-3600:
                del member_jobs[name]


def schedule():
    started=service_metrics.monotonic()
    errors=0
    try:
        try:
            _expire_runtime()
            for name in accounts.names(active_only=False):
                try:
                    with store.use(name):
                        if not store.original_space():
                            lifecycle.purge_due(name)
                        with store.db() as c:
                            active=accounts.enabled(c)
                        if active:
                            start()
                        snapshots.daily()
                except Exception as exc:
                    errors+=1
                    logging.error('account maintenance failed: %s',type(exc).__name__)
        except Exception as exc:
            errors+=1
            logging.error('daily backup failed: %s',type(exc).__name__)
    finally:
        service_metrics.maintained(started,errors)
        timer=threading.Timer(60,schedule)
        timer.daemon=True
        timer.start()


@app.errorhandler(quota.Exceeded)
def over_limit(exc):
    return {'error':'quota_exceeded','resource':exc.resource},429


@app.errorhandler(Exception)
def failure(exc):
    if isinstance(exc, HTTPException):
        return {'error':'request_error'},exc.code
    if isinstance(exc,(ValueError,OverflowError,TypeError)):
        return {'error':'invalid_input'},400
    logging.error('request failed: %s',type(exc).__name__)
    return {'error':'unavailable'},503


def payload():
    if 'personal' in g:
        return g.personal['body']
    data = request.get_json(silent=True)
    if not isinstance(data,dict):
        raise ValueError()
    return data


def local_reader():
    return (ipaddress.ip_address(request.remote_addr) in lan or
            (not request.is_secure and request.environ.get('shiye.extra_http')
             and (request.environ.get('shiye.lan_app') or request.environ.get('shiye.web'))))


@app.before_request
def auth():
    service_metrics.begin()
    request.environ['shiye.space_token']=store.space.set(accounts.OWNER)
    if request.environ.get('shiye.mobile'):
        if request.environ.get('shiye.connect') and mobile_gateway.public_login() and request.endpoint in (
                'entry','public_connect','public_delivery','agent_package'):
            return
        if request.endpoint not in ('index','detail','article_image','session_info','sources','widget','state','check_cache'):
            return {'error':'denied'},403
        for name in mobile_access.candidates(request.environ['shiye.origin'],request.headers.get('Authorization','')):
            store.space.set(name)
            with store.db() as c:
                if not accounts.enabled(c):
                    continue
                grant=mobile_access.authenticate(c,request.environ['shiye.origin'],request.headers.get('Authorization',''))
                if grant:
                    g.key=grant['device']
                    g.mobile=mobile_access.selection(c,grant)
                    return
        return {'error':'unauthorized'},401
    if any(k.lower() in ('forwarded','x-real-ip','cf-connecting-ip') or k.lower().startswith('x-forwarded-')
           for k in request.headers.keys()):
        return {'error':'proxy_not_configured'},403
    if request.environ.get('shiye.console'):
        if request.endpoint not in ('portal','login','resume','logout','change_password','revoke_browsers',
                                     'manage_accounts','source_health','change_account','invitation','downloads','download'):
            abort(403)
    elif os.getenv('HUB_SCHEDULE') == '1' and request.endpoint != 'health':
        if not local_reader():
            return {'error':'lan_only'},403
    if request.environ.get('shiye.lan_app'):
        if not local_reader() or request.is_secure:
            abort(403)
    if request.environ.get('shiye.web'):
        if (request.endpoint=='pair' or request.headers.get('Authorization','').startswith('Bearer ')
                or (request.method not in ('GET','HEAD') and request.headers.get('Origin')!='http://'+request.host)):
            return {'error':'denied'},403
    if request.endpoint=='phone_self' and (request.method not in ('GET','POST') or request.query_string):
        abort(403)
    if request.endpoint=='personal_inbox':
        if not request.headers.get('X-Shiye-Grant') or store.primary_user()==accounts.OWNER:
            abort(404)
        if (not request.is_secure and not request.environ.get('shiye.lan_app')) or request.environ.get('shiye.web') or ipaddress.ip_address(request.remote_addr) not in lan:
            abort(403)
        return
    if request.endpoint in ('health','pair','portal','login','resume','phone_login','entry','agent_package'):
        return
    value = request.headers.get('Authorization','')
    admin_only=request.path.startswith('/admin/')
    if (admin_only or request.endpoint in ('sources','index','detail','report')) and value.startswith('Admin '):
        g.admin=feeds.digest(value[6:])
        with lock:
            if g.admin in admins:
                store.space.set(admins[g.admin][4])
            if valid_admin(g.admin):
                if request.environ.get('shiye.console') and store.space.get()!=accounts.OWNER:
                    abort(403)
                if store.space.get()==accounts.OWNER and store.primary_user()!=accounts.OWNER and request.endpoint not in (
                        'manage_accounts','source_health','change_account','invitation','downloads','download','connection','logout',
                        'change_password','revoke_browsers','change_networks','change_catalog'):
                    return {'error':'management_only'},403
                if store.space.get()!=accounts.OWNER and request.endpoint in ('manage_accounts','source_health','change_account','invitation','change_catalog'):
                    return {'error':'denied'},403
                if not store.original_space() and request.endpoint in ('import_notes','withdraw_note'):
                    return {'error':'denied'},403
                return
    if admin_only:
        return {'error':'admin_required'},401
    if value.startswith('Bearer '):
        g.key = feeds.digest(value[7:])
        for name in identity_index.candidates('device',g.key):
            store.space.set(name)
            with store.db() as c:
                if accounts.enabled(c) and c.execute('SELECT 1 FROM devices WHERE key=?',(g.key,)).fetchone():
                    return
    return {'error':'unauthorized'},401


@app.after_request
def measure_request(response):
    return service_metrics.finish(response)


@app.teardown_request
def reset_space(error):
    token=request.environ.pop('shiye.space_token',None)
    if token is not None:
        store.space.reset(token)


@app.after_request
def private(response):
    response.headers['Cache-Control']='no-store'
    response.headers['Content-Security-Policy']="default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'; object-src 'none'"
    response.headers['Referrer-Policy']='same-origin' if request.environ.get('shiye.web') else 'no-referrer'
    response.headers['X-Content-Type-Options']='nosniff'
    return response


@app.get('/')
@app.get('/users.js')
@app.get('/app.js')
@app.get('/app.css')
def portal():
    return send_from_directory('web',request.path[1:] or 'index.html')


def web_scope():
    return request.environ.get('shiye.console') or bool(request.environ.get('shiye.web'))


def valid_admin(key):
    entry=admins.get(key)
    if not entry:
        return False
    expires,epoch,grant,web,name=entry
    if web!=web_scope() or name!=store.space.get():
        return False
    if request.path.startswith(browser.PATH+'/') and grant and browser.identify(browser_cookie(),browser_binding())!=grant:
        return False
    return expires>now() and epoch==feeds.digest(browser.credential()) and (not grant or grant in browser.active(now()))


def limited(name,failed=False):
    ip=request.remote_addr
    key=name if name==accounts.OWNER or store.member_name(name) else ''
    recent=[(t,user) for t,user in attempts.get(ip,[]) if t>now()-60]
    if failed:
        recent.append((now(),key))
    if recent:
        attempts[ip]=recent
    else:
        attempts.pop(ip,None)
    return len(recent)>=24 or sum(user==key for _,user in recent)>=8


def same_site():
    return ((request.is_secure or request.environ.get('shiye.web')) and request.mimetype=='application/json'
            and request.headers.get('Origin')==request.scheme+'://'+request.host
            and request.headers.get('Sec-Fetch-Site','same-origin')=='same-origin')


def browser_binding():
    if request.environ.get('shiye.console'):
        return 'console '+request.environ['shiye.console']+'\n'
    # Cookie 没有端口隔离。HTTP 还需独立的同源浏览器随机值，不能凭 Cookie 单独续期。
    if not request.environ.get('shiye.web'):
        return ''
    marker=request.headers.get('X-Shiye-Browser','')
    if re.fullmatch('[a-f0-9]{64}',marker):
        return 'http://'+request.host+'\n'+marker+'\n'
    return None


def cookie_path():
    return (mobile_gateway.CONSOLE if request.environ.get('shiye.console') else '')+browser.PATH


def cookie_name():
    if request.environ.get('shiye.console'):
        return '__Secure-shiye-console'
    return browser.HTTP_COOKIE if request.environ.get('shiye.web') else browser.COOKIE


def browser_cookie():
    return request.cookies.get(cookie_name())


def forget_cookie(response):
    if browser_cookie():
        response.delete_cookie(cookie_name(),path=cookie_path(),secure=request.is_secure,httponly=True,samesite='Strict')
    return response


def issue_session(cookie=None,grant=None,*,write_cookie=True):
    current=now()
    identity=browser.identify(cookie,browser_binding())
    if cookie:
        if not identity:
            raise ValueError()
        key=hmac.new(browser_seed,identity.encode(),hashlib.sha256).hexdigest()
        ttl=min(browser.SESSION,grant['expires']-current)
    else:
        key=secrets.token_urlsafe(32)
        ttl=1800
    for item,entry in list(admins.items()):
        if entry[0]<=current:
            del admins[item]
    if len(admins)>=64 and feeds.digest(key) not in admins:
        del admins[next(iter(admins))]
    web=request.environ.get('shiye.web')
    name=store.space.get()
    admins[feeds.digest(key)]=(current+ttl,feeds.digest(browser.credential()),identity,web_scope(),name)
    response=app.json.response(session=key,ttl=ttl,remember=bool(grant and grant['remember']),
                               split_admin=store.primary_user()!=accounts.OWNER,primary=name==store.primary_user(),
                               account=name,owner=name==accounts.OWNER,accounts_enabled=store.account_root() is not None,
                               **({'app_origin':web} if web else {}))
    if cookie and write_cookie:
        response.set_cookie(cookie_name(),cookie,path=cookie_path(),secure=request.is_secure,httponly=True,
                            samesite='Strict',max_age=browser.LIFETIME if grant['remember'] else None)
    return response


@app.post('/admin/login')
@app.post('/admin/remember/login')
def login():
    data=payload()
    name=data.get('username',accounts.OWNER)
    interactive=request.path.startswith(browser.PATH+'/')
    if request.environ.get('shiye.console'):
        if name!=accounts.OWNER or not interactive:
            return {'error':'denied'},403
        if not throttle.allow('console','login',12):
            return {'error':'slow_down'},429
    if interactive and (not same_site() or type(data.get('remember')) is not bool):
        return {'error':'denied'},403
    with lock:
        if limited(name):
            return {'error':'slow_down'},429
        if not accounts.verify(name,data.get('password')):
            limited(name,True)
            return {'error':'unauthorized'},401
        store.space.set(name)
        if not interactive:
            return issue_session()
        binding=browser_binding()
        previous=browser_cookie()
        key=browser.identify(previous,binding)
        if key:
            # 先使同浏览器旧账号的凭据作废，迟到的续期响应不能恢复它。
            for other in accounts.web_names():
                with store.use(other):
                    grants=browser.active(now())
                    if key in grants:
                        del grants[key]
                        browser.save(grants)
                        break
        if request.environ.get('shiye.web') and (not data['remember'] or binding is None):
            return forget_cookie(issue_session())
        cookie,grant=browser.issue(now(),data['remember'],previous,binding)
        return issue_session(cookie,grant)


@app.post('/admin/remember')
def resume():
    if not same_site():
        return {'error':'denied'},403
    cookie=browser_cookie()
    key=browser.identify(cookie,browser_binding())
    with lock:
        if not key:
            return {'session':None}
        for name in ([accounts.OWNER] if request.environ.get('shiye.console') else accounts.web_names()):
            store.space.set(name)
            grants=browser.active(now())
            if key in grants:
                break
        else:
            return {'session':None}
        grant=grants[key]
        renew=grant['remember'] and grant['expires']-now()<browser.LIFETIME-86400
        if renew:
            grant['expires']=now()+browser.LIFETIME
            browser.save(grants)
        return issue_session(cookie,grant,write_cookie=renew)


@app.post('/admin/remember/password')
def change_password():
    if not same_site():
        return {'error':'denied'},403
    data=payload()
    with lock:
        if not valid_admin(g.admin):
            return {'error':'unauthorized'},401
        if limited(store.space.get()):
            return {'error':'slow_down'},429
        current=browser.credential()
        if not browser.check(data.get('current'),current):
            limited(store.space.get(),True)
            return {'error':'wrong_current'},403
        secret=data.get('password')
        if secret!=data.get('confirmation') or secret==data.get('current'):
            return {'error':'new_password'},400
        if store.original_space() and store.primary_user()!=accounts.OWNER:
            with store.use(store.primary_user() if store.space.get()==accounts.OWNER else accounts.OWNER):
                if browser.check(secret,browser.credential()):
                    return {'error':'distinct_password'},400
        try:
            if store.space.get()!=accounts.OWNER:
                browser.password_record(secret,True)
                with store.db(True) as c:
                    agent_grants.revoke_all(c)
            browser.replace(secret)
        except (ValueError,UnicodeError):
            return {'error':'new_password'},400
        clear_sessions(store.space.get())
        browser.save({})
    if store.space.get()!=accounts.OWNER or store.primary_user()==accounts.OWNER:
        with store.db(True) as c:
            c.execute('DELETE FROM pairing')
    return forget_cookie(app.json.response(ok=True))


def code_ticket(issuance):
    # 仅在发码会话内有效。轮询时不再传输明文短码。
    return hmac.new(g.admin.encode(),str(issuance).encode(),hashlib.sha256).hexdigest()


@app.post('/admin/code')
def issue():
    with lock:
        if not valid_admin(g.admin):
            return {'error':'unauthorized'},401
        others={digest for name,digest in pending_codes() if name!=store.space.get()}
        for _ in range(10):
            code,issuance=make_code(with_id=True)
            if feeds.digest(code) not in others:
                break
        else:
            with db(True) as c:
                c.execute('DELETE FROM pairing')
            return {'error':'busy'},503
    return {'code':code,'ticket':code_ticket(issuance)}


@app.post('/admin/code/<action>')
def check_code(action):
    ticket=payload().get('ticket')
    if action not in ('status','cancel') or not isinstance(ticket,str) or not re.fullmatch('[0-9a-f]{64}',ticket):
        raise ValueError()
    # 取消与换码、设备兑换共用写事务，旧弹窗不能撤掉另一个码。
    with db(action=='cancel') as c:
        row=c.execute('SELECT rowid,expires,tries FROM pairing').fetchone()
        remaining=max(0,row['expires']-now()) if row else 0
        if not remaining or not row['tries'] or not secrets.compare_digest(ticket,code_ticket(row['rowid'])):
            return {'remaining':0,'cancelled':False}
        if action=='cancel':
            c.execute('DELETE FROM pairing WHERE rowid=?',(row['rowid'],))
            return {'remaining':0,'cancelled':True}
        return {'remaining':remaining,'cancelled':False}


@app.post('/admin/notes/<action>')
def import_notes(action):
    # 旧版网页可能仍有尚未提交的导入预览。拒绝写入，保留原笔记的撤下入口。
    return {'error':'import_retired'},410


@app.post('/admin/notes/<key>/withdraw')
def withdraw_note(key):
    data=payload()
    revision=data.get('revision')
    if type(revision) is not int or data.get('confirm') is not True:
        raise ValueError()
    with db(True) as c:
        changed=c.execute("""UPDATE items SET active=0 WHERE id=? AND revision=? AND active=1
            AND source IN (SELECT id FROM sources WHERE url LIKE ?)""",
            (key,revision,notes.PREFIX+'%')).rowcount
        if not changed:
            return {'error':'not_current'},409
    return {'ok':True}


@app.get('/admin/connection')
def connection():
    # 只取第一张公开证书，绝不把整个 TLS 文件或私钥返回给浏览器。
    pem=public_cert.read_text(encoding='ascii')
    match=re.search(r'-----BEGIN CERTIFICATE-----\s+[A-Za-z0-9+/=\s]+-----END CERTIFICATE-----',pem)
    if not match:
        return {'error':'invalid_certificate'},503
    der=ssl.PEM_cert_to_DER_cert(match.group())
    return {'format':'shiye-1','certificate':base64.b64encode(der).decode('ascii'),
            'sha256':hashlib.sha256(der).hexdigest()}


@app.post('/admin/logout')
@app.post('/admin/remember/logout')
def logout():
    if request.path!= '/admin/logout' and not same_site():
        return {'error':'denied'},403
    with lock:
        entry=admins.pop(g.admin,None)
        if entry and entry[2]:
            grants=browser.active(now())
            grants.pop(entry[2],None)
            browser.save(grants)
    return forget_cookie(app.json.response(ok=True))


@app.post('/admin/remember/revoke')
def revoke_browsers():
    if not same_site():
        return {'error':'denied'},403
    with lock:
        if not valid_admin(g.admin):
            return {'error':'unauthorized'},401
        browser.save({})
        clear_sessions(store.space.get())
    return forget_cookie(app.json.response(ok=True))


def clear_sessions(name):
    for key,entry in list(admins.items()):
        if entry[4]==name:
            del admins[key]


def can_manage_networks():
    return (os.getenv('HUB_WEB_HOST') and not request.environ.get('shiye.console')
            and (request.is_secure or request.environ.get('shiye.web'))
            and ipaddress.ip_address(request.remote_addr) in lan and store.space.get()==accounts.OWNER)


def can_manage_catalog():
    return (not request.environ.get('shiye.console') and store.space.get()==accounts.OWNER
            and (request.is_secure or request.environ.get('shiye.web'))
            and ipaddress.ip_address(request.remote_addr) in lan)


@app.post('/admin/accounts/discovery/catalog')
def change_catalog():
    if not can_manage_catalog() or not same_site():
        abort(403)
    with lock:
        if not valid_admin(g.admin):
            abort(403)
        result=discovery.save(payload())
        if result is None:
            return {'error':'stale_catalog'},409
        return result


@app.post('/admin/accounts/http-networks')
def change_networks():
    if not can_manage_networks() or not same_site():
        abort(403)
    with lock:
        if not valid_admin(g.admin):
            abort(403)
        try:
            result=http_networks.save(lan,payload())
        except ValueError:
            return {'error':'invalid_networks'},400
        if result is None:
            return {'error':'stale_networks'},409
        return result


@app.route('/admin/accounts',methods=['GET','POST'])
def manage_accounts():
    if store.account_root() is None:
        return {'error':'disabled'},403
    with lock:
        if not valid_admin(g.admin) or store.space.get()!=accounts.OWNER:
            return {'error':'denied'},403
        if request.method=='POST':
            data=payload()
            if set(data)!={'username','password'}:
                raise ValueError()
            error=accounts.create(data['username'],data['password'])
            if error:
                return {'error':error},409
            return {'ok':True}
        rows=[]
        if store.primary_user()!=accounts.OWNER:
            with store.use(store.primary_user()),store.db() as c:
                rows.append(dict(usage=registration.usage(c),username=store.primary_user(),enabled=True,primary=True,
                                 needs_password=not browser.credential()))
        for name in accounts.members():
            try:
                with store.use(name),store.db() as c:
                    row=dict(username=name,enabled=accounts.enabled(c))
                    if store.primary_user()!=accounts.OWNER:
                        state=lifecycle.status(c)
                        row.update(usage=registration.usage(c),quota=quota.info(c),
                                   closure=dict(requested=state['requested'],expires=state['deadline'],
                                                purged=bool(state['purged'])) if state else None)
                        if not state and not row['enabled'] and c.execute("SELECT enabled FROM profile").fetchone()[0]:
                            row=dict(username=name,enabled=False,unavailable=True)
                    rows.append(row)
            except (sqlite3.Error,OSError,ValueError,RuntimeError):
                rows.append(dict(username=name,enabled=False,unavailable=True))
        result=dict(accounts=rows)
        if store.primary_user()!=accounts.OWNER:
            result.update(registration=registration.mode(),invitations=registration.invitations())
        if can_manage_catalog():
            result['discovery']=discovery.settings()
        if can_manage_networks():
            result['http_networks']=http_networks.describe(lan)
        return result


@app.post('/admin/invitations')
@app.post('/admin/invitations/<key>')
def invitation(key=None):
    with lock:
        if store.space.get()!=accounts.OWNER or store.primary_user()==accounts.OWNER or not valid_admin(g.admin):
            abort(403)
        if key is None and not payload():
            return registration.issue()
        if key and payload()=={'revoke':True}:
            return registration.revoke(key)
        raise ValueError()


@app.post('/admin/accounts/<username>')
def change_account(username):
    with lock:
        if not valid_admin(g.admin) or store.space.get()!=accounts.OWNER:
            return {'error':'denied'},403
        if username==store.primary_user() and username!=accounts.OWNER:
            error=accounts.change_primary(payload())
            if error:
                return {'error':error},409 if error=='account_changed' else 400
        else:
            changes=payload()
            if username not in accounts.members():
                raise ValueError()
            if set(changes)=={'restore','password'} and changes['restore'] is True:
                lifecycle.restore(username,changes['password'])
            else:
                with store.use(username),store.db(True) as c:
                    if lifecycle.status(c):
                        return {'error':'account_closed'},409
                    if set(changes)=={'limits'}:
                        return {'quota':quota.set_limits(c,changes['limits'])}
                accounts.update(username,changes)
        clear_sessions(username)
    return {'ok':True}


@app.post(wire.PATH,provide_automatic_options=False)
def personal_inbox():
    # 此路由只接收独立凭据，既不复用网页授权也不接收指定账号。反代端口先行拒绝。
    if (request.query_string or request.environ.get('RAW_URI')!=wire.PATH or
            request.mimetype!='application/json' or request.content_length is None or
            any(h in request.headers for h in ('Cookie','Origin','Authorization','Content-Encoding','Transfer-Encoding'))):
        abort(400)
    request.max_content_length=wire.LIMIT
    if request.content_length>wire.LIMIT:
        abort(413)
    if not throttle.allow('site','personal_inbox',180):
        return {'error':'slow_down'},429
    return agent_grants.submit(request.headers.get('X-Shiye-Grant',''),request.headers,request.get_data())


@app.get(agent_kit.PATH)
def agent_package():
    if request.query_string or request.headers.get('Authorization'):
        abort(400)
    raw,_=agent_kit.bundle()
    return Response(raw,mimetype='application/zip',headers={'Content-Disposition':'attachment; filename="agent-kit.zip"'})


def _delivery():
    if request.environ.get('shiye.extra_http'):
        return dict(delivery_mode='unavailable',endpoint='')
    # 远程域名来自已校验的代理和内层通道。绝不把未经验证的 Host 拼进授权。
    remote=request.environ.get('shiye.origin')
    if remote or (mobile_gateway.public_only() and not request.environ.get('shiye.lan_app')
                  and not request.environ.get('shiye.web')):
        origin=remote or mobile_gateway.origins()[0]
        if not origin or origin not in mobile_gateway.origins() or not mobile_gateway.feature('DELIVERY'):
            return dict(delivery_mode='unavailable',endpoint='')
        return dict(delivery_mode='remote',endpoint=origin+wire.PATH,remote_origin=origin)
    origin=request.environ.get('shiye.lan_app')
    if not origin and request.environ.get('shiye.web'):
        origin='http://'+os.environ['HUB_WEB_HOST']
    if not origin:
        origin=os.getenv('HUB_LOGIN_LAN','')
        if not origin:
            host=os.getenv('HUB_WEB_HOST','').split(':')[0] or request.host.split(':')[0]
            if host=='localhost':
                host='127.0.0.1'
            if ipaddress.IPv4Address(host) not in lan:
                raise ValueError()
            origin='https://'+host+':'+os.getenv('HUB_PORT','18443')
    return dict(delivery_mode='lan',endpoint=origin+wire.PATH)


def _inbox_endpoint():
    return _delivery()['endpoint']


@app.route('/admin/grants',methods=['GET','POST'])
@app.post('/admin/grants/<gid>')
def personal_grants(gid=None):
    name=store.space.get()
    if name==accounts.OWNER or store.primary_user()==accounts.OWNER:
        abort(403)
    if request.method in ('GET','HEAD'):
        with db() as c:
            return dict(**agent_grants.overview(c),delivery_controls=True,**_delivery())
    return grant_response(gid,payload(),name)


def grant_response(gid,data,name):
    config=None
    if not gid or data.get('action') in ('rotate','reauthorize'):
        delivery=_delivery()
        if not delivery['endpoint']:
            return {'error':'delivery_unavailable'},403
        origin=delivery['endpoint'].removesuffix(wire.PATH)
        if origin.startswith('http://'):
            config=dict(format='shiye-1',certificate='',sha256='')
        else:
            config=connection()
            if not isinstance(config,dict):
                return config
        config['origin']=origin
        if 'remote_origin' in delivery:
            config['remote_origin']=origin
        _,digest=agent_kit.bundle()
    result=edit_grant(gid,data,name)
    if config and isinstance(result,dict) and 'key' in result:
        result.update(connection=config,kit_sha256=digest,**delivery)
    return result


def edit_grant(gid,data,name):
    expected={'action','password'} if gid else {'agent','task','name','password'}
    if gid and data.get('action')=='reminder':
        expected.add('hours')
    if set(data)!=expected:
        raise ValueError()
    with lock:
        if 'admin' in g and not valid_admin(g.admin):
            abort(401)
        if limited(name) or not throttle.allow(name,'grants',20):
            return {'error':'slow_down'},429
        if not browser.check(data['password'],browser.credential()):
            limited(name,True)
            return {'error':'wrong_current'},400
        try:
            with db(True) as c:
                if gid:
                    return agent_grants.change(c,gid,data['action'],hours=data.get('hours'))
                return agent_grants.create(c,data['agent'],data['task'],data['name'])
        except inbox.Conflict as exc:
            return {'error':str(exc)},409


@app.get('/admin/profile')
def my_profile():
    with db() as c:
        return dict(username=store.space.get(),primary=store.original_space(),quota=quota.info(c),
                    usage=registration.usage(c))


_export_slot=threading.BoundedSemaphore(1)


@app.post('/admin/profile/export')
@app.post('/admin/profile/close')
def personal_action():
    name=store.space.get()
    closing=request.path.endswith('/close')
    data=payload()
    if name==accounts.OWNER or (closing and store.original_space()):
        abort(403)
    if set(data)!=({'password','username'} if closing else {'password'}) or data.get('username',name)!=name:
        raise ValueError()
    with lock:
        if not valid_admin(g.admin):
            abort(401)
        if limited(name) or not throttle.allow(name,'confirm',8):
            return {'error':'slow_down'},429
        if closing:
            try:
                state=lifecycle.close(name,data['password'])
            except PermissionError:
                limited(name,True)
                return {'error':'wrong_current'},400
            clear_sessions(name)
            return forget_cookie(app.json.response(ok=True,expires=state['deadline']))
        if not browser.check(data['password'],browser.credential()):
            limited(name,True)
            return {'error':'wrong_current'},400
        if not throttle.allow(name,'export',3):
            return {'error':'slow_down'},429

    if not _export_slot.acquire(False):
        return {'error':'slow_down'},429

    @stream_with_context
    def download_personal():
        with store.use(name),db() as c:
            yield from personal_data.archive(c,lambda:valid_admin(g.admin))

    response=Response(download_personal(),mimetype='application/zip')
    response.headers['Content-Disposition']='attachment; filename="shiye-data.zip"'
    response.call_on_close(_export_slot.release)
    return response


def site_view(source_id,data):
    # 只有原阅读账号可调整本站收件偏好，绝不触碰站点任务、来源地址或发送密钥。
    name=store.space.get()
    if name==accounts.OWNER or not store.original_space():
        abort(403)
    action=data.get('action')
    if set(data)!=({'action','hours'} if action=='reminder' else {'action'}):
        raise ValueError()
    if not throttle.allow(name,'grants',20):
        return {'error':'slow_down'},429
    with db(True) as c:
        if 'key' in g and not mobile_access.password_device(c,g.key):
            abort(403)
        return agent_grants.change_site(c,source_id,action,hours=data.get('hours'))


@app.post('/admin/site-channels/<int:source_id>')
def web_site_preferences(source_id):
    data=payload()
    password=data.pop('password',None)
    name=store.space.get()
    if not store.original_space() or name==accounts.OWNER:
        abort(403)
    with lock:
        if not valid_admin(g.admin):
            abort(401)
        if limited(name):
            return {'error':'slow_down'},429
        if not isinstance(password,str) or not browser.check(password,browser.credential()):
            limited(name,True)
            return {'error':'wrong_current'},400
    return site_view(source_id,data)


@app.get('/api/v1/self/profile')
@app.post('/api/v1/self/profile/close')
@app.post('/api/v1/self/profile/export')
@app.get('/api/v1/self/grants')
@app.post('/api/v1/self/grants')
@app.post('/api/v1/self/grants/<gid>')
@app.post('/api/v1/self/site-channels/<gid>')
def phone_self(gid=None):
    if ((not request.is_secure and not request.environ.get('shiye.lan_app')) or request.environ.get('shiye.web') or request.query_string
            or not local_reader()):
        abort(403)
    return self_action(request.path[8:],request.method,payload() if request.method=='POST' else {})


def self_action(path,method,data):
    name=store.space.get()
    if name==accounts.OWNER or store.primary_user()==accounts.OWNER or 'key' not in g:
        abort(403)
    with db() as c:
        if not mobile_access.password_device(c,g.key):
            return {'error':'login_required'},403
    if path=='self/profile' and method=='GET' and not data:
        return my_profile()
    site=re.fullmatch('self/site-channels/([1-9][0-9]{0,9})',path)
    if site and method=='POST':
        return site_view(int(site[1]),data)
    if path=='self/grants' or re.fullmatch('self/grants/[a-f0-9]{32}',path):
        gid=path[12:] or None
        if method=='GET' and not gid and not data:
            with db() as c:
                return dict(**agent_grants.overview(c),delivery_controls=True,**_delivery())
        if method!='POST':
            abort(403)
        if gid and set(data)=={'action'} and data['action'] in ('widget_on','widget_off','revoke'):
            # 已登录的本人设备可收紧投递授权或改变个人桌面偏好。签发与换钥仍须重新验密。
            if not throttle.allow(name,'grants',20):
                return {'error':'slow_down'},429
            with db(True) as c:
                if not mobile_access.password_device(c,g.key):
                    abort(403)
                return agent_grants.change(c,gid,data['action'])
        return grant_response(gid,data,name)
    if method!='POST' or path not in ('self/profile/close','self/profile/export'):
        abort(403)
    closing=path.endswith('/close')
    continuing=not closing and set(data)=={'cursor'}
    if continuing:
        if not isinstance(data['cursor'],str) or not re.fullmatch('[a-f0-9]{48}',data['cursor']):
            raise ValueError()
    elif set(data)!=({'password','username'} if closing else {'password'}) or data.get('username',name)!=name:
        raise ValueError()
    with lock:
        with db() as c:
            if not mobile_access.password_device(c,g.key):
                abort(403)
        if not continuing and (limited(name) or not throttle.allow(name,'confirm',8)):
            return {'error':'slow_down'},429
        if closing:
            if store.original_space():
                return {'error':'primary_protected'},403
            try:
                state=lifecycle.close(name,data['password'])
            except PermissionError:
                limited(name,True)
                return {'error':'wrong_current'},400
            clear_sessions(name)
            return dict(ok=True,expires=state['deadline'])
        record=browser.credential()
        if not continuing:
            if not browser.check(data['password'],record):
                limited(name,True)
                return {'error':'wrong_current'},400
            if not throttle.allow(name,'export',3):
                return {'error':'slow_down'},429
        owner=(name,g.key,feeds.digest(record))
    with db() as c:
        result=mobile_export.download(c,owner,data.get('cursor'))
    with db():
        if not hmac.compare_digest(record,browser.credential()):
            abort(401)
    return result


def device_id(key):
    return feeds.digest('device:'+key)[:16]


@app.get('/admin/devices')
def devices():
    with db() as c:
        rows=c.execute("""SELECT d.key,d.created,coalesce(n.name,'') name FROM devices d
            LEFT JOIN device_names n ON n.key=d.key ORDER BY d.created DESC,d.key""")
        result={'devices':[dict(id=device_id(r['key']),created=r['created'],name=r['name']) for r in rows]}
        direct,backup=mobile_gateway.origins()
        if direct:
            grants=c.execute('SELECT * FROM mobile_grants').fetchall()
            result['remote']=dict(direct=direct,backup=backup,
                paired_roam=os.getenv('HUB_PAIRED_ROAM')=='1',
                account_devices=[device_id(r[0]) for r in c.execute('SELECT key FROM devices')
                                 if mobile_access.account_device(c,r[0])],
                blocked=[device_id(row['device']) for row in grants if row['sources']=='{}'],
                sources=[dict(id=k,name=v['name']) for k,v in mobile_access.eligible(c).items()],
                following=[device_id(row['device']) for row in grants if mobile_access.following(row)],
                grants={device_id(row['device']):mobile_access.selection(c,row) for row in grants if row['sources']!='{}'})
        return result


@app.post('/admin/devices/<identifier>')
def edit_device(identifier):
    data=payload()
    with db(True) as c:
        keys=[r['key'] for r in c.execute('SELECT key FROM devices') if device_id(r['key'])==identifier]
        if len(keys)!=1:
            return {'error':'missing'},404
        if set(data)=={'revoke'} and data['revoke'] is True:
            c.execute('DELETE FROM devices WHERE key=?',(keys[0],))
        elif set(data)=={'mobile_sources'}:
            mobile_access.authorize(c,keys[0],data['mobile_sources'])
        elif set(data)=={'mobile_follow'} and data['mobile_follow'] is True:
            mobile_access.follow(c,keys[0])
        elif set(data)=={'name'} and isinstance(data['name'],str) and 0<len(data['name'].strip())<=32:
            c.execute('INSERT OR REPLACE INTO device_names VALUES(?,?)',(keys[0],data['name'].strip()))
        else:
            raise ValueError()
    return {'ok':True}


@app.get('/api/v1/session')
def session_info():
    result={'id':device_id(g.key),'account':store.space.get()}
    with reading_db() as c:
        result.update(mobile_access.route_info(c,g.key))
        if not store.original_space() and ('mobile' not in g or mobile_access.can_manage(
                c,g.key,c.execute('SELECT * FROM mobile_grants WHERE device=?',(g.key,)).fetchone())):
            result['quota']=quota.info(c)
    if store.original_space() and store.space.get()!=accounts.OWNER:
        result['previous_account']=accounts.OWNER
    if 'mobile' not in g and os.getenv('HUB_WEB_HOST'):
        result['local_web']='http://'+os.environ['HUB_WEB_HOST']
    return result


@app.get('/api/v1/mobile-config')
def mobile_config():
    # 只向家庭入口已配对的设备下发凭据，管理会话和外网入口均不能换取。
    if not mobile_gateway.origins()[0] or (mobile_gateway.proxy_http() and request.headers.get('X-Shiye-Mobile')!='1'):
        return {'enabled':False}
    with db(True) as c:
        # 设备须经已配对内网 TLS 会话领取。旧客户端、明确关闭和自定义授权均不自动扩权。
        if (os.getenv('HUB_PAIRED_ROAM')=='1' and request.is_secure
                and ipaddress.ip_address(request.remote_addr) in lan
                and request.headers.get('X-Shiye-Roam')=='1'
                and request.headers.get('X-Shiye-Mobile')=='1'
                and not c.execute('SELECT 1 FROM mobile_grants WHERE device=?',(g.key,)).fetchone()):
            if not c.execute('SELECT 1 FROM devices WHERE key=?',(g.key,)).fetchone():
                return {'error':'unauthorized'},401
            mobile_access.follow(c,g.key)
        return mobile_access.config(c,g.key,request.headers['Authorization'][7:])


@app.get('/health')
def health():
    with db() as c:
        c.execute('SELECT id FROM sources LIMIT 1')
    return {'ok':True,'version':1}


@app.post('/api/v1/login')
@app.post('/api/v1/register')
def phone_login():
    if (not request.is_secure and not request.environ.get('shiye.lan_app')) or request.environ.get('shiye.web') or not local_reader():
        return {'error':'lan_only'},403
    data=payload()
    fields={'username','password'}
    if request.path.endswith('/register'):
        fields.add('invite')
    elif 'reclaim' in data:
        fields.add('reclaim')
    if set(data)!=fields:
        raise ValueError()
    result=reader_login(data,False)
    status_code=result.pop('status',200)
    return result,status_code


@lru_cache(maxsize=1)
def lan_site():
    try:
        public=connection()
        if isinstance(public,dict):
            return public['sha256']
    except (OSError,ValueError):
        pass
    # 没有 TLS 证书的独立 HTTP 站点只在当前服务进程中复用此标记。
    return secrets.token_hex(32)


@app.get('/api/v1/entry')
def entry():
    if request.environ.get('shiye.connect'):
        info={'protocol':'shiye-1','registration':registration.mode(),'mode':'remote'}
        if mobile_gateway.public_only():
            # 仅适用于公开单域名部署，由外层系统信任的 HTTPS 确认首次访问的站点。
            config=connection()
            if not isinstance(config,dict):
                return config
            info.update(public_only=True,certificate=config['certificate'])
        return info
    if (not request.is_secure and not request.environ.get('shiye.lan_app')) or request.environ.get('shiye.web') or not local_reader():
        return {'error':'lan_only'},403
    info={'protocol':'shiye-1','registration':registration.mode(),'mode':'lan','split_admin':store.primary_user()!=accounts.OWNER}
    if request.environ.get('shiye.lan_app'):
        # 仅防换网后误连另一台同地址 Hub。HTTP 无法防止主动冒充。
        info['lan_site']=lan_site()
    return info


@app.post('/api/v1/deliver')
def public_delivery():
    if not request.environ.get('shiye.connect') or not mobile_gateway.feature('DELIVERY'):
        abort(403)
    request.max_content_length=1024*1024
    return login_transport.exchange(request.environ['shiye.origin'],payload(),receive_delivery,delivery=True)


def receive_delivery(data):
    headers=data['headers']
    fields={'Content-Type','X-Agent-Id','X-Agent-Time','X-Agent-Nonce','X-Agent-Signature'}
    if (not isinstance(headers,dict) or set(headers)!=fields or
            not all(isinstance(v,str) and len(v)<=128 for v in headers.values()) or
            headers['Content-Type']!='application/json' or not isinstance(data['body'],str)):
        return {'status':400,'error':'invalid_input'}
    try:
        raw=base64.b64decode(data['body'],validate=True)
    except ValueError:
        return {'status':400,'error':'invalid_input'}
    if not throttle.allow('site','personal_inbox',180):
        return {'status':429,'error':'slow_down'}
    result,status=agent_grants.submit(data['grant'],headers,raw)
    if status>=400:
        result['status']=status
    return result


@app.post('/api/v1/connect')
def public_connect():
    if not request.environ.get('shiye.connect') or not mobile_gateway.public_login():
        abort(403)
    return login_transport.exchange(request.environ['shiye.origin'],payload(),remote_request)


def source_operation(path,method):
    if method=='POST' and path in ('sources','discover','source-groups/edit'):
        return {'sources':add,'discover':discover,'source-groups/edit':edit_group}[path],()
    match=re.fullmatch(r'sources/([1-9][0-9]{0,9})(/edit)?',path)
    if match and method==('POST' if match[2] else 'PATCH'):
        return (edit_source if match[2] else toggle),(int(match[1]),)
    return None,()


def account_operation(path,method,body):
    """只选择当前账号的阅读和来源管理动作。不转发 HTTP、请求头或客户端指定的身份。"""
    route,sep,raw=path.partition('?')
    if sep and (not raw or '?' in raw or '#' in raw or not mobile_gateway.valid_query('/api/v1/'+route,raw)):
        return None,()
    if method=='GET' and not body:
        if route in ('items','widget/highlights'):
            params=ImmutableMultiDict(parse_qsl(raw,strict_parsing=True,errors='strict',max_num_fields=6))
            return (index if route=='items' else widget),(params,)
        if route=='sources' and not sep:
            return sources,()
        match=re.fullmatch(r'(items|reports)/([a-f0-9]{32})',path)
        if match:
            return (detail if match[1]=='items' else report),(match[2],)
    if method=='POST' and path=='unread':
        return unread_desk,()
    if method=='PATCH':
        match=re.fullmatch(r'items/([a-f0-9]{32})/state',path)
        if match:
            return state,(match[1],)
    return source_operation(path,method)


def remote_request(data):
    if 'credential' not in data:
        return reader_login(data,True)
    path,method,body=data['path'],data['method'],data['body']
    if not isinstance(path,str) or not isinstance(method,str) or not isinstance(body,dict):
        raise ValueError()
    if path=='session' and method=='DELETE' and not body:
        # 仅在内层 TLS 中用当前线路凭据定位设备，不接收目标账号或设备编号。
        for name in mobile_access.candidates(request.environ['shiye.origin'],data['credential'],personal=True):
            with store.use(name),store.db(True) as c:
                device=mobile_access.personal_device(c,request.environ['shiye.origin'],data['credential'],logout=True)
                if device and accounts.enabled(c):
                    if c.execute('DELETE FROM devices WHERE key=?',(device,)).rowcount==1:
                        return {'ok':True}
        return {'status':401,'error':'unauthorized'}
    action={('GET','sources'):sources,('POST','sources/resolve'):resolve_source,
            ('POST','subscription-share'):source_share,('POST','hot-boards'):boards,
            ('POST','source-groups/rename'):rename_group}.get((method,path))
    args=()
    account_read=path.startswith('account/')
    if account_read:
        try:
            action,args=account_operation(path[len('account/'):],method,body)
        except (ValueError,UnicodeError):
            return {'status':400,'error':'invalid_input'}
    elif not action:
        action,args=source_operation(path,method)
    # 手机个人操作复用可信内层 TLS，不转发到管理路由。站点可分别关闭。
    if path.startswith('self/'):
        policy=os.getenv('HUB_MOBILE_SELF','off')
        if policy!='all' and not (policy=='data' and path.startswith('self/profile')):
            return {'error':'local_required','status':403}
        action,args=self_action,(path,method,body)
    if not action or (method=='GET' and body):
        return {'status':403,'error':'denied'}
    for name in mobile_access.candidates(request.environ['shiye.origin'],data['credential'],personal=True):
        with store.use(name):
            with store.db() as c:
                device=mobile_access.personal_device(c,request.environ['shiye.origin'],data['credential'])
                if not device or not accounts.enabled(c):
                    continue
            g.key,g.personal=device,data
            g.account_read=account_read
            try:
                result=action(*args)
                if isinstance(result,tuple):
                    value,status=result
                    if status>=400:
                        value['status']=status
                    return value
                return result
            except quota.Exceeded as exc:
                return {'status':429,'error':'quota_exceeded','resource':exc.resource}
            except (TypeError,ValueError,OverflowError):
                return {'status':400,'error':'invalid_input'}
            except HTTPException as exc:
                return {'status':exc.code,'error':'denied'}
    return {'status':401,'error':'unauthorized'}


def reader_login(data,remote):
    if data['username']==accounts.OWNER and store.primary_user()!=accounts.OWNER:
        return {'error':'management_only','status':403}
    if not isinstance(data['username'],str) or not isinstance(data['password'],str):
        raise ValueError()
    with lock:
        if limited(data['username']):
            return {'error':'slow_down','status':429}
        if 'invite' in data:
            failure=registration.register(**data)
            if failure:
                limited(data['username'],True)
                return {'error':failure[0],'status':failure[1]}
        elif not accounts.verify(data['username'],data['password']):
            limited(data['username'],True)
            return {'error':'unauthorized','status':401}
        with store.use(data['username']),db(True) as c:
            failure=device_recovery.check(c,data,remote,device_limit(c))
            if failure:return failure
            result=accounts.new_device(c,account_login=True)
            if remote:
                device=feeds.digest(result['token'])
                mobile_access.follow(c,device)
                result.update(lan=mobile_gateway.origins()[0] if mobile_gateway.public_only() else os.environ['HUB_LOGIN_LAN'],
                              routes=mobile_access.config(c,device,result['token']))
                if not result['routes']['enabled']:
                    raise ValueError()
            return result


def device_limit(c):
    return not store.original_space() and c.execute('SELECT count(*) FROM devices').fetchone()[0]>=32


def pending_codes():
    entries=[]
    for name in accounts.readers():
        with store.use(name),store.db() as c:
            row=c.execute('SELECT key FROM pairing WHERE expires>? AND tries>0',(now(),)).fetchone()
            if row:
                entries.append((name,row[0]))
    return entries


@app.post('/api/v1/pair')
def pair():
    code = payload().get('code')
    if not isinstance(code,str) or not re.fullmatch('[0-9]{8}',code):
        raise ValueError()
    with lock:
        key=feeds.digest(code)
        ip=request.remote_addr
        attempts_left=[t for t in pair_attempts.get(ip,[]) if t>now()-60]
        if len(attempts_left)>=5:
            return {'error':'slow_down'},429
        active=pending_codes()
        matches=[name for name,digest in active if secrets.compare_digest(key,digest)]
        if len(matches)!=1:
            if active:
                pair_attempts[ip]=attempts_left+[now()]
            if len(active)==1:
                with store.use(active[0][0]),store.db(True) as c:
                    c.execute('UPDATE pairing SET tries=tries-1 WHERE key=?',(active[0][1],))
            return {'error':'wrong_code'},401
        with store.use(matches[0]),db(True) as c:
            if device_limit(c):
                return {'error':'device_limit'},429
            if c.execute('DELETE FROM pairing WHERE key=? AND tries>0 AND expires>?',(key,now())).rowcount!=1:
                return {'error':'expired'},401
            return accounts.new_device(c)


@app.delete('/api/v1/session')
def revoke():
    with db(True) as c:
        c.execute('DELETE FROM devices WHERE key=?',(g.key,))
    return {'ok':True}


def describe(row, usage=None, filters=None, partial=()):
    result=expose(row)
    if row['category']=='subscription':
        error=row['error']
        result['status']=('paused' if not row['enabled'] else fetch_control.classify(error)
                          if error else 'ok' if row['last_success'] else 'pending')
        result['next_retry']=row['due'] if row['enabled'] and error else 0
        if row['enabled'] and error:
            result['automatic']=automatic_fetch()
            if usage and usage['blocked']:
                result['quota_blocked']=True
                result['next_retry']=(max(row['due'],usage['reset_at'])
                    if usage['used']['fetches']>=usage['limits']['fetches'] and usage['reset_at'] else 0)
            if result['status']=='pending':
                # 手机时钟可能慢数秒，是否已到首次验证时间由调度端判断。
                result['verification_due']=row['due']<=now()
    result['platform_url']=feeds.platform_url(row['url'])
    result['manual_import']=row['category']=='knowledge'
    result['can_delete']=row['category']=='subscription'
    if 'method' in result:
        url=result['url']
        method=result.pop('method')
        kind,value='fixed',''
        if result['category']=='subscription':
            if url.startswith('https://'):
                kind,value='rss',url
            if method!='rss':
                kind,value=feeds.channel(url) or (kind,value)
        result.update(kind=kind,value=value,archived=bool(result['archived']))
        if kind=='x':
            result['x_partial']=row['id'] in partial
            result.update(zip(x_sources.FIELDS,(filters or {}).get(row['id'],x_sources.DEFAULT)))
    return result


def private_groups(c):
    return {r[0] for r in c.execute("""SELECT DISTINCT o.label FROM source_options o
        JOIN sources s ON s.id=o.id WHERE o.label<>'' AND s.category IS NOT 'subscription'""")}


def subscriptions_only():
    # 旧版内层请求只提交订阅成员，不允许覆盖含其他来源的分组。
    return 'personal' in g and not g.get('account_read')


def check_personal_groups(c,*labels):
    if subscriptions_only() and private_groups(c).intersection(labels):
        abort(403)


def group_snapshot(c,*,legacy=False):
    groups=[r[0] for r in c.execute("""SELECT label FROM source_groups
               UNION SELECT label FROM source_options WHERE label<>'' ORDER BY label""")]
    members=[tuple(r) for r in c.execute("""SELECT s.id,coalesce(o.label,''),coalesce(o.version,0),
        coalesce(o.archived,0) FROM sources s LEFT JOIN source_options o ON s.id=o.id
        WHERE coalesce(o.archived,0)<>2 ORDER BY s.id""")]
    if legacy or (has_request_context() and subscriptions_only()):
        editable={row[0] for row in c.execute("SELECT id FROM sources WHERE category='subscription'")}
        members=[m for m in members if m[0] in editable]
        hidden=private_groups(c)-{m[1] for m in members}
        groups=[label for label in groups if label not in hidden]
    return groups,members,feeds.digest(json.dumps([groups,members],separators=(',',':')))


def register_labels(c,*labels):
    c.executemany('INSERT OR IGNORE INTO source_groups VALUES(?)',[(name,) for name in labels if name])


@contextmanager
def reading_db():
    # 设备和来源在请求期间可能被撤销或换址。用读取正文的同一快照重新确认。
    with db() as c:
        if 'mobile' in g:
            grant=mobile_access.authenticate(c,request.environ['shiye.origin'],request.headers.get('Authorization',''))
            if not grant:
                abort(401)
            g.mobile=mobile_access.selection(c,grant)
        yield c


@app.get('/api/v1/sources')
def sources():
    with reading_db() as c:
        if 'mobile' in g:
            rows=c.execute("""SELECT s.id,s.name,s.category,s.enabled,s.last_success,
                coalesce(o.label,'') label,count(i.seq) count FROM sources s
                LEFT JOIN source_options o ON o.id=s.id LEFT JOIN items i ON s.id=i.source AND i.active
                WHERE s.id IN ("""+','.join('?' for _ in g.mobile)+') GROUP BY s.id ORDER BY s.id',g.mobile)
            visible=[expose(r) for r in rows]
            groups=sorted({r['label'] for r in visible if r['label']})
            keys={r['label']:r['gid'] for r in c.execute('SELECT label,gid FROM source_group_ids') if r['label'] in groups}
            return dict(sources=visible,groups=groups,group_ids=keys)
        rows=c.execute("""SELECT s.id,s.name,s.url,s.category,s.enabled,s.last_success,s.error,s.failures,s.due,
            coalesce(o.label,'') label,coalesce(o.version,0) version,coalesce(o.archived,0) archived,
            coalesce(o.method,'') method,count(i.seq) count FROM sources s
            LEFT JOIN source_options o ON o.id=s.id LEFT JOIN items i ON s.id=i.source AND i.active
            WHERE coalesce(o.archived,0)<>2
            GROUP BY s.id HAVING s.url<>? OR count(i.seq)>0 ORDER BY s.id""",(feeds.BRIDGE,))
        groups,_,version=group_snapshot(c)
        keys=dict(c.execute('SELECT label,gid FROM source_group_ids'))
        personal='personal' in g
        usage=quota.info(c)
        filters=x_sources.preferences(c)
        partial=x_sources.partial_ids(c)
        alerts={'supports_discovery':True}
        if ('key' in g and (not personal or g.get('account_read')) and mobile_access.password_device(c,g.key)):
            alerts['account_group_version']=version
            overdue=agent_grants.overdue_count(c)
            if overdue:
                alerts['agent_overdue']=overdue
        if g.get('account_read'):
            # 旧 App 仅识别订阅版本和只读标记。新版显式使用全成员版本和 account/ 写入口。
            _,_,legacy_version=group_snapshot(c,legacy=True)
            protected=private_groups(c)
            entries=[]
            for row in rows:
                entry=describe(row,usage,filters,partial)
                if row['category']!='subscription':
                    for field_name in ('url','value','platform_url','error'):
                        entry.pop(field_name,None)
                    entry['read_only']=True
                entries.append(entry)
            return dict(sources=entries,groups=groups,group_version=legacy_version,
                        group_ids={name:keys[name] for name in groups if name in keys},
                        read_only_groups=sorted(protected),account_read=True,manage=True,supports_pending=True,supports_x_filters=True,**alerts)
        return {'supports_pending':True,'supports_x_filters':True,'sources':[describe(r,usage,filters,partial) for r in rows if not personal or r['category']=='subscription'],
                **alerts,**({'manage':True} if personal else {}),'groups':groups,'group_version':version,
                'group_ids':{name:keys[name] for name in groups if name in keys}}


def field(value,limit,optional=False):
    if not isinstance(value,str) or len(value.strip())>limit or (not optional and not value.strip()) or re.search(r'[\x00-\x1f\x7f]',value):
        raise ValueError()
    return value.strip()


@app.post('/api/v1/discover')
def discover():
    data=payload()
    if not data:
        with db() as c:
            return discovery.listing(c)
    key=data.get('id')
    if not isinstance(key,str) or not re.fullmatch('[a-z0-9-]{1,48}',key):
        raise ValueError()
    try:
        if set(data)=={'id'}:
            if not throttle.allow(store.space.get(),'discover-preview',30):
                return {'error':'rate_limited'},429
            result=discovery.preview(key)
            # 上游请求可能耗时数秒。交付前重新核对设备及站点目录。
            with db():
                discovery.entry(key)
            return result
        if set(data)!={'action','id','label'} or data['action']!='subscribe':
            raise ValueError()
        item=discovery.entry(key)
    except KeyError:
        return {'error':'not_listed'},404
    if not throttle.allow(store.space.get(),'discover-subscribe',20):
        return {'error':'rate_limited'},429
    # 地址由目录唯一确定。复用订阅限额、分组权限、已删除来源恢复和入库后的验证队列。
    result,status=add_source(dict(kind=item['kind'],url=item['value'],name=item['name'],
                                  label=data['label'],pending=True),catalog_id=key)
    if status==201:
        result['automatic']=automatic_fetch()
        result['queued']=result['automatic'] and start(verify=[result['id']])
    return result,status


@app.post('/api/v1/subscription-share')
def source_share():
    result=source_shares.handle(db,payload())
    if isinstance(result,dict) and 'added_ids' in result:
        result['automatic']=automatic_fetch()
        result['queued']=result['automatic'] and bool(result['added_ids']) and start(verify=result['added_ids'])
    return result


@app.post('/api/v1/hot-boards')
def boards():
    data=payload()
    with db(bool(data)) as c:
        result=hot_boards.handle(c,data)
    if isinstance(result,dict) and result.get('added') and os.getenv('HUB_SCHEDULE')=='1':
        start()
    return result


@app.post('/api/v1/sources/resolve')
def resolve_source():
    data=payload()
    if set(data)!={'kind','url'}:
        raise ValueError()
    kind=field(data['kind'],20)
    value=source_preview.identifier(kind,field(data['url'],2048))
    if not throttle.allow(store.space.get(),'source_preview',20):
        return {'error':'rate_limited'},429
    try:
        result=source_preview.lookup(kind,value,reserve_fetch)
    except source_preview.Unavailable:
        return {'error':'feed_unavailable'},422
    with db():
        return result


@app.post('/admin/sources')
@app.post('/api/v1/sources')
def add():
    return add_source(payload())


def add_source(data,*,catalog_id=None):
    if not all(isinstance(data.get(k),str) for k in ('name','url')):
        raise ValueError()
    name=field(data['name'],60)
    label=field(data.get('label',''),30,True)
    kind=data.get('kind','rss')
    if kind=='bili_dynamic':
        return {'error':'video_only'},400
    url=feeds.subscription(kind,data['url'].strip())
    with db() as c:
        match='url=? COLLATE NOCASE' if kind in ('telegram','x') else 'url=?'
        existing=c.execute("""SELECT s.id,s.url,coalesce(o.archived,0),coalesce(o.version,0)
            FROM sources s LEFT JOIN source_options o ON s.id=o.id WHERE """+match,(url,)).fetchone()
        if existing and existing[2]!=2:
            return {'error':'duplicate'},409
        if existing:
            url=existing['url']
        elif c.execute('SELECT count(*) FROM sources').fetchone()[0]>=100:
            return {'error':'source_limit','resource':'total_sources'},409
    flags=x_sources.options(data,kind)
    pending=data.get('pending',False)
    if type(pending)!=bool:
        raise ValueError()
    if not pending:
        try:
            rows=fetch_control.rows(url,lambda: reserve_fetch(adding=True),flags=flags)
        except (quota.Exceeded,HTTPException):
            raise
        except Exception as exc:
            return {'error':'feed_unavailable','supports_pending':True,
                    'reason':fetch_control.classify(fetch_control.code_for(exc))},422
    with db(True) as c:
        if catalog_id is not None:
            try:
                discovery.entry(catalog_id)
            except KeyError:
                return {'error':'not_listed'},404
        if not existing and c.execute('SELECT 1 FROM sources WHERE '+match,(url,)).fetchone():
            return {'error':'duplicate'},409
        groups,_,_=group_snapshot(c)
        check_personal_groups(c,label)
        if label and label not in groups and len(set(groups)|private_groups(c))>=100:
            return {'error':'group_limit'},409
        if existing:
            sid=existing['id']
            if not c.execute("""UPDATE source_options SET archived=0,label=?,method=?,version=version+1
                    WHERE id=? AND archived=2 AND version=?""",(label,kind,sid,existing[3])).rowcount:
                return {'error':'stale'},412
            c.execute("UPDATE sources SET name=?,enabled=1,failures=0,error='' WHERE id=?",(name,sid))
        else:
            if c.execute('SELECT count(*) FROM sources').fetchone()[0]>=100:
                return {'error':'source_limit','resource':'total_sources'},409
            try:
                sid=c.execute("INSERT INTO sources(name,url,category) VALUES(?,?,'subscription')",(name,url)).lastrowid
            except sqlite3.IntegrityError:
                return {'error':'duplicate'},409
            c.execute('INSERT INTO source_options(id,label,method) VALUES(?,?,?)',(sid,label,kind))
        if kind=='x':x_sources.save(c,sid,flags)
        register_labels(c,label)
        if pending:
            # 与既有分钟调度共用 due，实际抓取时才计入下载预算。
            c.execute("UPDATE sources SET error='pending',due=? WHERE id=?",(now(),sid))
            quota.check(c)
            return {'id':sid,'pending':True},201
        ingest(c,dict(id=sid,url=url,category='subscription'),rows)
        c.execute('UPDATE sources SET due=? WHERE id=?',(now()+1800,sid))
        quota.check(c)
        return {'id':sid},201


@app.post('/api/v1/source-groups/rename')
def rename_group():
    data=payload()
    before=field(data.get('before'),30)
    after=field(data.get('after'),30,True)
    with db(True) as c:
        groups,_,_=group_snapshot(c)
        check_personal_groups(c,before,after)
        if before not in groups:
            return {'error':'stale'},412
        register_labels(c,*groups)
        if after and after not in groups:
            c.execute('UPDATE source_group_ids SET label=? WHERE label=?',(after,before))
        count=c.execute('UPDATE source_options SET label=?,version=version+1 WHERE label=?',(after,before)).rowcount
        if before!=after:
            c.execute('DELETE FROM source_groups WHERE label=?',(before,))
        register_labels(c,after)
    return {'count':count}


@app.post('/api/v1/source-groups/edit')
def edit_group():
    data=payload()
    action=data.get('action')
    if action not in ('create','save','delete','merge'):
        raise ValueError()
    before=field(data.get('before',''),30,action=='create')
    after=field(data.get('after',''),30,action=='delete')
    if (action=='create' and before) or (action=='delete' and after):
        raise ValueError()
    with db(True) as c:
        groups,members,version=group_snapshot(c)
        check_personal_groups(c,before,after)
        if data.get('version')!=version or (before and before not in groups):
            return {'error':'stale'},412
        if action=='merge':
            if after not in groups or before==after or 'members' in data:
                raise ValueError()
        elif after and after!=before and after in groups:
            return {'error':'duplicate_group'},409
        if action=='create' and len(set(groups)|private_groups(c))>=100:
            return {'error':'group_limit'},409
        selected=set()
        if action in ('create','save'):
            ids=data.get('members')
            if not isinstance(ids,list) or len(ids)>100 or any(type(i)!=int for i in ids):
                raise ValueError()
            selected=set(ids)
            if len(selected)!=len(ids) or not selected<={sid for sid,_,_,archived in members if not archived}:
                raise ValueError()
        elif 'members' in data:
            raise ValueError()
        register_labels(c,*groups)
        # 仅改名沿用桌面订阅。合并或删除时旧组件需重选，避免扩大可见范围。
        if action=='save' and before!=after:
            c.execute('UPDATE source_group_ids SET label=? WHERE label=?',(after,before))
        register_labels(c,after)
        if before and before!=after:
            c.execute('DELETE FROM source_groups WHERE label=?',(before,))
        changed=0
        for sid,old,_,archived in members:
            if sid in selected:
                new=after
            elif before and old==before:
                new=after if archived or action=='merge' else ''
            else:
                continue
            if old==new:
                continue
            c.execute("""INSERT INTO source_options(id,label,version) VALUES(?,?,1)
                ON CONFLICT(id) DO UPDATE SET label=excluded.label,version=version+1""",(sid,new))
            changed+=1
        return {'changed':changed,'name':after}


@app.post('/admin/sources/<int:sid>/edit')
@app.post('/api/v1/sources/<int:sid>/edit')
def edit_source(sid):
    data=payload()
    if 'delete' in data:
        if set(data)!={'delete','version'} or data['delete'] is not True or type(data['version'])!=int:
            raise ValueError()
        with db(True) as c:
            row=c.execute("""SELECT coalesce(o.version,0) FROM sources s LEFT JOIN source_options o ON s.id=o.id
                WHERE s.id=? AND s.category='subscription' AND coalesce(o.archived,0)<>2""",(sid,)).fetchone()
            if not row:
                return {'error':'missing'},404
            if row[0]!=data['version']:
                return {'error':'stale'},412
            # 2 为已删除。旧版将其视作归档，保留文章、收藏和地址身份供重新订阅。
            c.execute('UPDATE sources SET enabled=0 WHERE id=?',(sid,))
            c.execute("""INSERT INTO source_options(id,archived,version) VALUES(?,2,1)
                ON CONFLICT(id) DO UPDATE SET archived=2,label='',version=version+1""",(sid,))
            # 再次订阅不应恢复旧设备对单个来源的显式授权。
            for grant in c.execute('SELECT device,sources FROM mobile_grants').fetchall():
                allowed=json.loads(grant['sources'])
                if str(sid) in allowed:
                    del allowed[str(sid)]
                    c.execute('UPDATE mobile_grants SET sources=? WHERE device=?',(json.dumps(allowed),grant['device']))
        return {'id':sid,'deleted':True}
    name=field(data.get('name'),60)
    label=field(data.get('label'),30,True)
    version=data.get('version')
    if type(version)!=int:
        raise ValueError()
    with db() as c:
        row=c.execute('SELECT * FROM sources WHERE id=? AND id NOT IN (SELECT id FROM source_options WHERE archived=2)',(sid,)).fetchone()
        if not row or (subscriptions_only() and row['category']!='subscription'):
            return {'error':'missing'},404
        old=row['url']
        previous=x_sources.preferences(c).get(sid,x_sources.DEFAULT)
        kind,url='',old
        if row['category']=='subscription':
            kind=field(data.get('kind'),30)
            url=feeds.subscription(kind,field(data.get('url'),2048))
            if kind=='bili_dynamic' and url!=old:
                return {'error':'video_only'},400
            if kind in ('telegram','x') and url.lower()==old.lower():
                url=old
        elif set(data)!={'name','label','version'}:
            raise ValueError()
        match='url=? COLLATE NOCASE' if kind in ('telegram','x') else 'url=?'
        if c.execute('SELECT 1 FROM sources WHERE id<>? AND '+match,(sid,url)).fetchone():
            return {'error':'duplicate'},409
        if c.execute('SELECT coalesce((SELECT version FROM source_options WHERE id=?),0)',(sid,)).fetchone()[0]!=version:
            return {'error':'stale'},412
    flags=x_sources.options(data,kind,previous if old==url else x_sources.DEFAULT)
    if url!=old:
        try:
            rows=fetch_control.rows(url,reserve_fetch,flags=flags)
            if not rows:
                raise ValueError()
        except (quota.Exceeded,HTTPException):
            raise
        except Exception:
            return {'error':'feed_unavailable'},422
    with db(True) as c:
        if c.execute('SELECT 1 FROM sources WHERE id<>? AND '+match,(sid,url)).fetchone():
            return {'error':'duplicate'},409
        groups,_,_=group_snapshot(c)
        check_personal_groups(c,label)
        if label and label not in groups and len(set(groups)|private_groups(c))>=100:
            return {'error':'group_limit'},409
        register_labels(c,*groups)
        c.execute('INSERT OR IGNORE INTO source_options(id) VALUES(?)',(sid,))
        if not c.execute("""UPDATE source_options SET label=?,method=?,version=version+1,
            original=CASE WHEN original='' AND ?<>? THEN ? ELSE original END
            WHERE id=? AND version=?""",(label,kind,old,url,old,sid,version)).rowcount:
            return {'error':'stale'},412
        register_labels(c,label)
        c.execute('UPDATE sources SET name=?,url=? WHERE id=?',(name,url,sid))
        if flags!=previous:
            x_sources.save(c,sid,flags)
            if url==old:
                c.execute("""UPDATE sources SET due=?, failures=0,
                    error=CASE WHEN error='empty_feed' THEN 'pending' ELSE error END
                    WHERE id=? AND (failures=0 OR error='empty_feed')""",(now(),sid))
        if url!=old:
            ingest(c,dict(id=sid,url=url,category='subscription'),rows)
            quota.check(c)
    return {'id':sid,'version':version+1}


@app.post('/admin/sources/<int:sid>')
@app.patch('/api/v1/sources/<int:sid>')
def toggle(sid):
    data=payload()
    enabled=data.get('enabled')
    archive=data.get('archived',False)
    if not isinstance(enabled,bool) or not isinstance(archive,bool) or (enabled and archive):
        raise ValueError()
    with db(True) as c:
        if subscriptions_only() and not c.execute("SELECT 1 FROM sources WHERE id=? AND category='subscription'",(sid,)).fetchone():
            return {'error':'missing'},404
        if not c.execute('''UPDATE sources SET enabled=?,due=CASE WHEN failures>0 THEN due ELSE 0 END
                WHERE id=? AND id NOT IN (SELECT id FROM source_options WHERE archived=2)''',(enabled,sid)).rowcount:
            return {'error':'missing'},404
        # 暂停也使在途编辑失效。重复暂停不能把已归档来源移回活动列表。
        c.execute('''INSERT INTO source_options(id,archived,version) VALUES(?,?,1)
            ON CONFLICT(id) DO UPDATE SET archived=CASE WHEN ? THEN excluded.archived ELSE archived END,
            version=version+1''',(sid,archive,enabled or archive))
        if enabled:
            quota.check(c)
    return {'enabled':enabled}


history_pages = {}
history_slot = threading.Lock()


def history_source(c, sid):
    return c.execute("""SELECT s.id,s.url,s.category,s.failures,s.due,coalesce(o.version,0) version
        FROM sources s LEFT JOIN source_options o ON o.id=s.id
        WHERE s.id=? AND s.enabled AND s.category='subscription' AND s.url LIKE 'https://%'
        AND coalesce(o.archived,0)=0""", (sid,)).fetchone()


@app.post('/admin/history')
def history():
    """管理页每次只读一页，下一地址仅在服务端短期保存。"""
    data = payload()
    sid, cursor = data.get('source'), data.get('cursor','')
    if type(sid) is not int or sid<=0 or not isinstance(cursor,str) or set(data)-{'source','cursor'}:
        raise ValueError()
    if not history_slot.acquire(False):
        return {'error':'slow_down'},429
    try:
        with db() as c:
            source = history_source(c,sid)
        if not source:
            return {'error':'unsupported_history'},400
        if source['failures'] and source['due']>now():
            return {'error':'backoff','due':source['due']},429
        for key in list(history_pages):
            if history_pages[key]['expires']<=now():
                del history_pages[key]
        identity = (sid, source['url'], source['version'], g.admin)
        if cursor:
            state = history_pages.get(cursor)
            if not state or state['owner']!=identity:
                return {'error':'stale_history'},409
            if state.get('retry_at',0)>now():
                return {'error':'slow_down'},429
            page, seen, size = state['page'],state['seen'],state['size']
            signatures = state['signatures']
        else:
            with lock:
                if job_state()['running'] or not manual_ready():
                    return {'error':'slow_down'},429
                mark_manual()
            page, seen, size = feeds.public_url(source['url']),set(),0
            signatures = set()
        try:
            raw = fetch_control.coordinated(fetch_control.platform(page),'history:'+page,
                    lambda: feeds.download(page, redirects=0),reserve_fetch)
            size += len(raw)
            if size>4*feeds.LIMIT:
                history_pages.pop(cursor,None)
                return {'added':0,'cursor':'','limit':True,'skipped':True}
            following = feeds.archive_link(raw,page)
            rows = feeds.parse(raw,page,allow_empty_page=True)
            # 有些站点忽略页码，重复返回首页，但自指链接和生成时间随请求改变。
            signature = feeds.digest(json.dumps(sorted(
                (r['native_id'],r['published'],r['fingerprint']) for r in rows)))
            repeated = signature in signatures
            signatures.add(signature)
        except (OSError,ValueError,UpstreamError,feeds.ElementTree.ParseError) as error:
            if cursor and isinstance(error,ValueError) and str(error) in ('http_404','http_410'):
                history_pages.pop(cursor,None)
                return {'added':0,'cursor':'','limit':False,'skipped':True}
            if cursor:
                state['retry_at'] = now()+30
            return {'error':'feed_unavailable'},422
        seen.add(page)
        history_pages.pop(cursor,None)
        with lock, db(True) as c:
            if not valid_admin(g.admin):
                return {'error':'unauthorized'},401
            current = history_source(c,sid)
            if not current or (sid,current['url'],current['version'],g.admin)!=identity:
                return {'error':'stale_history'},409
            if cursor and (not rows or repeated):
                return {'added':0,'cursor':'','limit':False,'skipped':True}
            added = ingest(c,current,rows,history=True) if cursor and rows else 0
            if added:
                quota.check(c)
        next_cursor = ''
        limited = len(seen)>=41 or size>=4*feeds.LIMIT
        if following and following not in seen and not limited:
            next_cursor = secrets.token_urlsafe(24)
            history_pages[next_cursor] = dict(owner=identity,page=following,seen=seen,signatures=signatures,
                                              size=size,expires=now()+600)
        return {'added':added,'cursor':next_cursor,'limit':limited}
    finally:
        history_slot.release()


@app.post('/admin/refresh')
@app.post('/api/v1/refresh')
def update():
    sid=payload().get('source') if request.get_data() else None
    if request.path=='/admin/refresh' and sid is None:
        raise ValueError()
    if sid is not None:
        if type(sid) is not int or sid<=0:
            raise ValueError()
        with db() as c:
            row=c.execute('SELECT * FROM sources WHERE id=? AND enabled',(sid,)).fetchone()
            if not row:
                return {'error':'missing'},404
            if row['category']=='agent':
                return {'running':False,'agent_inbox':True}
            if row['category']=='knowledge':
                return {'running':False,'manual_import':True}
            if row['failures'] and row['due']>now():
                return {'error':'backoff','due':row['due']},429
    if not store.original_space():
        with db() as c:
            budget=quota.info(c)
            if budget['blocked']:
                return {'error':'quota_exceeded'},429
    return ({'running':True},202) if start(True,sid) else ({'error':'slow_down'},429)


@app.get('/admin/sync')
@app.get('/api/v1/sync')
def sync():
    with lock:
        return {k:v for k,v in job_state().items() if k in ('running','finished')}


@app.get('/api/v1/items')
def index(args=None):
    if args is None:
        args=request.args
    with reading_db() as c:
        page=query(c,args,allowed=g.get('mobile'))
        if ('mobile' not in g and 'key' in g and args.get('filter')=='following' and not page['items']
                and not any(args.get(k) for k in ('cursor','source','group','q'))):
            rows=c.execute("""SELECT s.enabled,s.last_success,s.error,s.failures FROM sources s
                LEFT JOIN source_options o ON o.id=s.id
                WHERE s.category IN ('subscription','agent') AND coalesce(o.archived,0)=0""").fetchall()
            enabled=[r for r in rows if r['enabled']]
            page['onboarding']=dict(sources=len(rows),enabled=len(enabled),
                pending=sum(not r['last_success'] and not r['failures'] and r['error'] in ('pending','') for r in enabled),
                failed=sum(bool(r['failures']) for r in enabled),discovery=True)
        rss_media.advertise(c,page['items'])
        if 'mobile' not in g:
            private={r[0] for r in c.execute("SELECT id FROM sources WHERE url LIKE 'local:personal-agent:%'")}
            for item in page['items']:
                if item['source'] in private:
                    item['private_agent']=True
        if 'mobile' in g or g.get('account_read'):
            for item in page['items']:
                mobile_access.item(item)
            if 'mobile' in g:
                return page
        if args.get('filter')=='unread' and not any(args.get(k) for k in ('cursor','source','group','q')):
            page['unread_total']=unread.total(c)
        if args.get('source'):
            row=c.execute('SELECT * FROM sources WHERE id=?',(int(args['source']),)).fetchone()
            if row:
                page['source_status']=describe(row,quota.info(c))
                page['source_status'].pop('url')
                if g.get('account_read'):
                    for field_name in ('value','platform_url','error'):
                        page['source_status'].pop(field_name,None)
        return page


def current_layout(c,key,revision,*,for_image=False):
    # 回退旧版后，旧写入器可能只更新 items，不会维护 rss_layouts。
    # 在同一读事务核对已存摘要，避免把旧布局和图片绑定到新修订。
    row=c.execute("""SELECT i.title,coalesce(i.body,public_text(i.id,0)) body,i.url,i.image,i.fingerprint,
        coalesce(nullif(r.layout,''),public_text(i.id,1)) layout,
        s.enabled,s.url AS source_url FROM items i JOIN rss_layouts r ON r.item=i.id
        JOIN sources s ON s.id=i.source WHERE i.id=? AND i.revision=? AND i.active=1
        AND (s.category='subscription' OR (s.category='hot' AND NOT ?))""",(key,revision,for_image)).fetchone()
    if not row or (for_image and (not row['enabled'] or not row['source_url'].startswith('https://'))):
        return None
    if row['fingerprint']!=feeds.content_fingerprint(row['title'],row['body'],row['url'],row['image'],row['layout']):
        return None
    return json.loads(row['layout'])


@app.get('/api/v1/items/<key>')
def detail(key):
    with reading_db() as c:
        row=c.execute('SELECT '+FIELDS+',coalesce(i.body,public_text(i.id,0)) body'+JOIN+' AND i.id=?',(key,)).fetchone()
        if not row or ('mobile' in g and row['source'] not in g.mobile):
            return {'error':'missing'},404
        data=expose(row)
        rss_media.advertise(c,[data])
        if row['category']=='agent' and c.execute(
                "SELECT 1 FROM sources WHERE id=? AND url LIKE 'local:personal-agent:%'",(row['source'],)).fetchone():
            data['private_agent']=True
        if 'mobile' in g or g.get('account_read'):
            mobile_access.item(data)
        if row['category'] in ('subscription','hot'):
            page=current_layout(c,key,row['revision'])
            if page:
                enabled=row['category']=='subscription' and rss_media.enabled(c,row['source'])
                if enabled:
                    rss_media.decorate(row,page)
                for idx,part in enumerate(page.get('parts',[])):
                    if 'src' in part:
                        part.pop('src')
                        if enabled:
                            part['image']=idx
                data['layout']=page
        if row['category']=='agent':
            data['reports']=[dict(r) for r in c.execute("""SELECT r.id,r.title,r.published,m.revision
                FROM inbox_reports r JOIN inbox_members m ON r.id=m.report WHERE m.item=?
                ORDER BY r.published DESC,r.id LIMIT 20""",(key,))]
        return data


_image_slots=threading.BoundedSemaphore(3)


def permitted_picture(c,key,revision,index):
    if 'mobile' in g:
        row=c.execute("SELECT i.source,s.category FROM items i JOIN sources s ON s.id=i.source WHERE i.id=?",(key,)).fetchone()
        if not row:
            return None
        if row['source'] not in g.mobile:
            if row['category']!='hot' or not mobile_access.can_manage(c,g.key,
                    c.execute("SELECT * FROM mobile_grants WHERE device=?",(g.key,)).fetchone()):
                return None
    return rss_media.resolve(c,key,revision,index)


@app.get('/api/v1/items/<key>/images/<int:revision>/<int:index>')
def article_image(key,revision,index):
    if request.args or request.method!='GET':
        return {'error':'invalid_image'},400
    with reading_db() as c:
        src=permitted_picture(c,key,revision,index)
    if not src:
        return {'error':'missing'},404
    if not store.original_space() and not throttle.allow(store.space.get(),'image',180):
        return {'error':'slow_down'},429
    if not _image_slots.acquire(timeout=2):
        return {'error':'busy'},429
    try:
        blob,mime=rss_media.download(src)
        with reading_db() as c:
            if permitted_picture(c,key,revision,index)!=src:
                return {'error':'missing'},404
        return app.response_class(blob,mimetype=mime,headers={'X-Content-Type-Options':'nosniff'})
    except (OSError,ValueError,UpstreamError):
        return {'error':'image_unavailable'},502
    finally:
        _image_slots.release()


@app.get('/api/v1/reports/<key>')
def report(key):
    with db() as c:
        row=c.execute('SELECT id,title,source,published,markdown FROM inbox_reports WHERE id=?',(key,)).fetchone()
        if not row:
            return {'error':'missing'},404
        items=c.execute("""SELECT i.id,i.title,i.revision,m.revision batch_revision FROM inbox_members m
            JOIN items i ON i.id=m.item WHERE m.report=? AND i.active ORDER BY m.rowid""",(key,))
        return dict(row,items=[dict(item) for item in items])


@app.post('/api/v1/cache/check')
def check_cache():
    ids=payload().get('ids')
    if not isinstance(ids,list) or not 1<=len(ids)<=200 or not all(
            isinstance(k,str) and re.fullmatch('[a-f0-9]{32}',k) for k in ids):
        raise ValueError()
    # 只返回请求过的元数据。null 表示已不可读，网络错误不能推断为撤下。
    states=dict.fromkeys(ids)
    with reading_db() as c:
        marks=','.join('?' for _ in states)
        rows=c.execute("""SELECT i.id,i.source,i.revision,coalesce(t.read,0) read,
            coalesce(t.starred,0) starred, ("""+store.widget_criteria(c)+") widget "+JOIN+" AND i.id IN ("+marks+')',tuple(states))
        for row in rows:
            if 'mobile' in g and row['source'] not in g.mobile:
                continue
            states[row['id']]=dict(revision=row['revision'],read=bool(row['read']),
                                    starred=bool(row['starred']),widget=bool(row['widget']))
    if 'mobile' in g:
        states={k:v for k,v in states.items() if v is not None}
    return {'states':states}


@app.post('/api/v1/unread')
def unread_desk():
    data=payload()
    writing='action' in data
    if 'mobile' in g or 'key' not in g:
        abort(403)
    if writing and not throttle.allow(store.space.get(),'unread-write',30):
        return {'error':'rate_limited'},429
    with db(writing) as c:
        if writing:
            return unread.mutate(c,g.key,data)
        return unread.page(c,data,g.key)


@app.post('/admin/items/<key>/state')
@app.patch('/api/v1/items/<key>/state')
def state(key):
    data=payload()
    if not data or set(data)-{'read','starred'} or not all(isinstance(v,bool) for v in data.values()):
        raise ValueError()
    with db(True) as c:
        row=c.execute('SELECT source FROM items WHERE active AND id=?',(key,)).fetchone()
        if 'mobile' in g:
            grant=mobile_access.authenticate(c,request.environ['shiye.origin'],request.headers.get('Authorization',''))
            if not grant:
                return {'error':'unauthorized'},401
            if not row or row['source'] not in mobile_access.selection(c,grant):
                return {'error':'missing'},404
        if not row:
            return {'error':'missing'},404
        c.execute('INSERT OR IGNORE INTO state(id) VALUES(?)',(key,))
        # 仅修改收藏不会覆盖阅读状态的撤销权。
        if 'read' in data:
            c.execute('UPDATE state SET read=? WHERE id=?',(data['read'],key))
        if 'starred' in data:
            c.execute('UPDATE state SET starred=? WHERE id=?',(data['starred'],key))
        return expose(c.execute('SELECT * FROM state WHERE id=?',(key,)).fetchone())


@app.get('/api/v1/widget/highlights')
def widget(args=None):
    if args is None:
        args=request.args
    mode=args.get('mode','picks')
    limit=min(30,max(1,int(args.get('limit',5))))
    gid=args.get('group_id')
    if mode not in ('latest','picks','group') or (mode=='group')!=(gid is not None):
        raise ValueError()
    if gid is not None and (not re.fullmatch('[0-9a-f]{32}',gid) or len(args.getlist('group_id'))!=1):
        raise ValueError()
    order = 'rank,published DESC,seq DESC' if mode=='picks' else 'published DESC,seq DESC'
    with reading_db() as c:
        meta={}
        criteria=store.widget_criteria(c)
        params=[]
        if 'mobile' in g:
            criteria+=' AND s.id IN ('+','.join('?' for _ in g.mobile)+')'
            params.extend(g.mobile)
        if mode=='latest':
            criteria+=" AND s.category!='hot'"
        elif mode=='group':
            group=c.execute('SELECT label FROM source_group_ids WHERE gid=?',(gid,)).fetchone()
            if group and 'mobile' in g and not c.execute('SELECT 1 FROM source_options WHERE label=? AND id IN ('+
                    ','.join('?' for _ in g.mobile)+')',(group[0],*g.mobile)).fetchone():
                group=None
            meta=dict(group_id=gid,group_name=group[0] if group else '')
            criteria+=' AND s.id IN (SELECT id FROM source_options WHERE label=? AND archived=0)'
            params.append(group[0] if group else None)
        sql="""SELECT id,revision,source,title,source_name,published,last_success FROM (
        SELECT i.id,i.revision,i.source,i.seq,substr(i.title,1,100) title,s.name source_name,i.published,s.last_success,
        row_number() OVER (PARTITION BY i.source ORDER BY coalesce(t.read,0),i.published DESC,i.seq DESC)
        +100000*coalesce(t.read,0) rank""" + JOIN + " AND "+criteria+" ) ORDER BY "+order+' LIMIT ?'
        rows=c.execute(sql,(*params,limit)).fetchall()
        updated=max((r['last_success'] for r in rows),default=0)
        return {'items':[dict(r,widget=True) for r in rows],'widget_policy':2,'updated':updated,'limit':limit,**meta}


if __name__ != '__main__' and os.getenv('HUB_SCHEDULE') == '1':
    schedule()


