package cn.shiye.reader;

import android.content.Context;
import android.util.Base64;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import javax.net.ssl.*;

/** 先识别入口。公网 HTTPS 只传送端到端 TLS 记录，密码与设备凭据不在反代上解密。 */
final class PublicLogin {
    private static final int MAX=65536;
    private static final String MANAGEMENT="管理员仅用于管理网页，请用阅读账号登录";
    private PublicLogin(){}

    static final class Full extends Hub.Problem {
        final JSONArray choices;
        Full(JSONArray choices){super(429,"设备授权已满，可选择回收已过期的设备");this.choices=choices;}
    }
    // 仅信任登录响应，公网代理返回的外层 connect 错误不能发起回收。
    static Hub.Problem loginProblem(int status,JSONObject data){
        JSONArray devices=data.optJSONArray("expired_devices");
        if(status==429&&"device_limit".equals(data.optString("error"))&&devices!=null&&
                devices.length()>0&&devices.length()<=32){
            for(int i=0;i<devices.length();i++){
                JSONObject d=devices.optJSONObject(i);
                if(d==null||!d.optString("id").matches("[0-9a-f]{16}")||
                        !d.optString("ticket").matches("[0-9]{1,12}\\.[0-9a-f]{64}")||
                        d.optString("name").length()>64||d.optLong("created")<=0||d.optLong("expires")<=0)
                    return Hub.specificProblem(status,data);
            }
            return new Full(devices);
        }
        return Hub.specificProblem(status,data);
    }

    static JSONObject exchange(Context ctx,String target,String imported,String action,JSONObject body) throws Exception {
        if(!"login".equals(action)&&!"pair".equals(action)&&!"register".equals(action))throw new IOException();
        final Hub hub=new Hub(ctx);
        if(!action.equals("pair")&&!BuildConfig.SHIYE_DIRECT.isEmpty()&&
                (target.equals(BuildConfig.SHIYE_DIRECT)||target.equals(Hub.DEFAULT))&&
                (imported.isEmpty()||imported.equals(hub.identityCert(Hub.DEFAULT,"")))){
            String[] urls={Hub.DEFAULT,BuildConfig.SHIYE_DIRECT,BuildConfig.SHIYE_BACKUP};
            // 只自动重试无密码的入口探测。登录请求发出后禁止重放。
            int count=urls[2].isEmpty()?2:3;
            int first=target.equals(Hub.DEFAULT)&&!hub.publicNetwork(target)?RoutePolicy.LAN:RoutePolicy.DIRECT;
            return RoutePolicy.run(first,count-1,attempt->{
                String url=urls[attempt.route];
                if(attempt.route==RoutePolicy.DIRECT)RoutePolicy.requireDirect(InetAddress.getAllByName(new URL(url).getHost()));
                return start(hub,url,imported,action,body,attempt);
            });
        }
        return start(hub,target,imported,action,body,null);
    }

    private static JSONObject start(Hub hub,String target,String imported,String action,JSONObject body,
                                    RoutePolicy.Attempt attempt) throws Exception {
        URL url=new URL(target);
        String host=url.getHost();
        boolean local=target.equalsIgnoreCase(Hub.DEFAULT)||host.matches("(10|192\\.168|127|172\\.(1[6-9]|2[0-9]|3[01]))\\.[0-9.]+");
        SSLSocketFactory factory=(target.equalsIgnoreCase(Hub.DEFAULT)||local&&!imported.isEmpty())?hub.factory(imported):null;
        JSONObject entry;
        try{
            entry=fetch(target,"entry",null,factory);
        }catch(SSLException e){
            if(imported.isEmpty()||factory!=null)throw e;
            factory=hub.factory(imported);
            entry=fetch(target,"entry",null,factory);
        }catch(Hub.Problem e){
            if(local&&factory!=null&&!action.equals("register")&&(e.status==404||e.status==405)){
                if(attempt!=null)attempt.sent=true;
                return fetch(target,action,body,factory);
            }
            throw e;
        }
        if(attempt!=null)attempt.sent=true;
        if(!"shiye-1".equals(entry.optString("protocol")))throw new Hub.Problem(0,"无法识别拾页服务器，请核对地址");
        if("register".equals(action)){
            String mode=entry.optString("registration");
            if("invite".equals(mode)&&body.optString("invite").isEmpty())
                throw new Hub.Problem(400,"请向管理员索取邀请码并填写");
            if(!"invite".equals(mode)&&!"open".equals(mode))throw problem(403,action);
        }
        if("login".equals(action)&&"admin".equalsIgnoreCase(body.optString("username"))&&
                entry.optBoolean("split_admin",true))throw new Hub.Problem(403,MANAGEMENT);
        if("lan".equals(entry.optString("mode"))){
            if(!local&&factory==null)
                throw new Hub.Problem(403,"此地址是内网入口，请先导入该 Hub 的连接配置");
            if(Hub.privateHttp(target)){
                String site=entry.optString("lan_site");
                if(!site.matches("[a-f0-9]{64}"))throw new Hub.Problem(0,"此服务暂不支持手机 HTTP 直连");
                return fetch(target,action,body,null).put("lan_site",site);
            }
            return fetch(target,action,body,factory);
        }
        if(Hub.privateHttp(target))throw new Hub.Problem(403,"HTTP 仅用于内网直连");
        if(!"remote".equals(entry.optString("mode")))throw new Hub.Problem(403,"该入口没有开启远程登录");
        if("pair".equals(action))throw new Hub.Problem(403,"公网请使用账号密码，配对码只在内网使用");
        boolean cloud=entry.optBoolean("public_only")&&!local&&factory==null
                &&!target.equals(BuildConfig.SHIYE_DIRECT)&&!target.equals(BuildConfig.SHIYE_BACKUP);
        String cert=cloud&&imported.isEmpty()?entry.getString("certificate"):hub.identityCert(Hub.DEFAULT,imported);
        if(cert.isEmpty())throw new Hub.Problem(0,"首次连接此 Hub 请先导入它的服务器配置");
        JSONObject reply=remote(target,body,cert,packet->fetch(target,"connect",packet,null));
        if(cloud&&(!reply.getJSONObject("routes").optBoolean("public_only")||!target.equals(reply.getString("lan"))))
            throw new SSLException("unexpected single site");
        return reply.put("entryOrigin",target);
    }

    private static Hub.Problem problem(int code,String action){
        if("logout".equals(action))return new Hub.Problem(code,
                "服务器未确认退出，请在本人的设备管理页核对");
        if(("entry".equals(action)||"connect".equals(action))&&code==403)
            return new Hub.Problem(403,"入口拒绝连接（403），请核对服务器地址和代理配置");
        if("register".equals(action))return new Hub.Problem(code,switch(code){
            case 400 -> "请检查账号和密码格式";
            case 401 -> "邀请码无效、已使用或过期，请向管理员获取新邀请";
            case 403 -> "服务器未开放注册，请联系管理员";
            case 409 -> "该账号已存在，请换一个账号名";
            case 422 -> "服务器账号已满，请联系管理员";
            case 429 -> "尝试过于频繁，请稍后再试";
            default -> "未确认注册结果，请先尝试用新账号登录";
        });
        if("self".equals(action))return new Hub.Problem(code,switch(code){
            case 401 -> "账号授权已失效，请重新登录";
            case 403 -> "当前设备没有操作权限，请核对登录方式和 Hub 版本";
            case 429 -> "尝试过于频繁，请稍后再试";
            case 400 -> "请核对输入内容或重新打开本页";
            default -> "暂时无法确认操作结果，请重新打开本页核对";
        },true);
        if("account".equals(action))return new Hub.Problem(code,switch(code){
            case 401 -> "当前线路授权已失效，请重新登录";
            case 400,403 -> "此设备未获完整阅读授权，请检查 Hub 版本及设备权限";
            case 404,410 -> "此内容已撤下或不可见";
            case 412 -> "内容或分组已更新，请重新读取";
            case 413 -> "内容过大，暂时无法远程读取";
            case 429 -> "读取过于频繁，请稍后再试";
            default -> "无法读取账号内容，请稍后重试";
        },true);
        if("subscriptions".equals(action))return new Hub.Problem(code,switch(code){
            case 401,403 -> "订阅管理授权失效，请使用阅读账号重新登录";
            case 409 -> "来源或分组已存在，或已达到数量上限";
            case 412 -> "订阅有更新，请刷新后重试";
            case 429 -> "超出配额或请求频繁，请在「连接」查看用量";
            case 422 -> "无法读取此来源，请检查订阅地址";
            default -> "未确认操作结果，请刷新订阅列表";
        });
        return new Hub.Problem(code,switch(code){
            case 401 -> "pair".equals(action)?"配对码无效或已过期":"账号或密码错误，或账号已停用";
            case 403 -> "此入口不允许登录，请核对地址或联系管理员";
            case 404,405 -> "未找到拾页登录入口，请检查域名、端口及服务器版本";
            case 429 -> "请稍后再试。若已登录 32 台设备，请先在网页撤销旧设备";
            default -> "连接未完成，请检查服务器地址和网络";
        });
    }

    static JSONObject fetch(String origin,String path,JSONObject data,SSLSocketFactory factory) throws Exception {
        return fetch(origin,path,data,factory,origin.equals(BuildConfig.SHIYE_DIRECT));
    }
    private static JSONObject fetch(String origin,String path,JSONObject data,SSLSocketFactory factory,boolean direct) throws Exception {
        boolean plain=Hub.privateHttp(origin);
        if(plain&&(direct||factory!=null||!path.matches("entry|login|register|pair")))throw new IOException();
        HttpURLConnection c=plain?Hub.lanHttp(origin,path):
                (HttpsURLConnection)new URL(origin+"/api/v1/"+path).openConnection(Proxy.NO_PROXY);
        try{
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setConnectTimeout(path.equals("entry")?(origin.equals(Hub.DEFAULT)?1600:3600):5500);
            c.setReadTimeout(path.equals("entry")?4000:path.equals("connect")?35000:10000);
            c.setRequestProperty("Cache-Control","no-store");
            if(factory!=null)((HttpsURLConnection)c).setSSLSocketFactory(factory);
            else if(direct)
                ((HttpsURLConnection)c).setSSLSocketFactory(new RouteSocketFactory(((HttpsURLConnection)c).getSSLSocketFactory()));
            if(data!=null){
                byte[] bytes=data.toString().getBytes(StandardCharsets.UTF_8);
                c.setRequestMethod("POST");c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/json");
                c.setFixedLengthStreamingMode(bytes.length);
                try(OutputStream out=c.getOutputStream()){out.write(bytes);}
            }
            int code=c.getResponseCode();
            if(code==410&&path.equals("connect")&&data.optString("channel").startsWith("r."))
                throw new ExpiredRead();
            if(code!=200){
                Hub.Problem specific=Hub.specificProblem(code,c,"login".equals(path));
                if(specific!=null)throw specific;
                throw problem(code,path);
            }
            if(c.getContentType()==null||!c.getContentType().startsWith("application/json"))throw problem(404,path);
            try(InputStream in=c.getInputStream()){
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buf=new byte[4096];int n;
                while((n=in.read(buf))!=-1){
                    if(out.size()+n>(path.equals("connect")?48*MAX:MAX))throw new IOException();
                    out.write(buf,0,n);
                }
                return new JSONObject(out.toString("UTF-8"));
            }
        }finally{c.disconnect();}
    }

    static byte[] manage(Context ctx,String endpoint,String imported,String credential,String path,
                         String method,JSONObject data,RoutePolicy.Attempt attempt,boolean publicOnly) throws Exception {
        if(!RoutePolicy.personal(path,method)||attempt.route==RoutePolicy.LAN)throw new IOException();
        String cert=new Hub(ctx).identityCert(Hub.DEFAULT,imported);
        if(cert.isEmpty())throw new Hub.Problem(403,"请重新导入服务器配置");
        JSONObject request=new JSONObject().put("path",path).put("method",method).put("credential",credential)
                .put("body",data==null?new JSONObject():data);
        if(request.toString().getBytes(StandardCharsets.UTF_8).length>=4096)
            throw new Hub.Problem(413,path.startsWith("account/")?"查询条件过长，请缩短后重试":"本次修改太大，请分批操作");
        Transport transport=packet->fetch(endpoint,"connect",packet,null,!publicOnly&&attempt.route==RoutePolicy.DIRECT);
        JSONObject result;
        if(method.equals("GET")&&path.startsWith("account/")){
            Hub h=new Hub(ctx);
            result=read(endpoint,request,cert,transport,attempt,h.network(),h.routeBinding());
        }else result=remote(endpoint,request,cert,transport,attempt);
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }

    // One idle read connection. Never shared concurrently or used for mutations.
    private static final class ExpiredRead extends IOException {}
    private static final class Read {
        final String origin,cert,binding,credentialHash;
        final long network,expires;
        SSLEngine engine;
        String channel;
        Read(String origin,String cert,String binding,String credentialHash,long network){
            this.origin=origin;this.cert=cert;this.binding=binding;
            this.credentialHash=credentialHash;this.network=network;
            expires=android.os.SystemClock.elapsedRealtime()+45000;
        }
        void close(){if(engine!=null)engine.closeOutbound();}
    }
    private static Read idle;
    static synchronized void clearReads(){
        if(idle!=null)idle.close();
        idle=null;
    }
    static JSONObject read(String origin,JSONObject request,String cert,Transport transport,
                           RoutePolicy.Attempt attempt,long network,String binding) throws Exception {
        String hash=Base64.encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(request.getString("credential").getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
        Read current;
        synchronized(PublicLogin.class){
            current=idle;idle=null;
        }
        if(current!=null){
            if(network!=0&&network==current.network&&origin.equals(current.origin)&&cert.equals(current.cert)
                    &&binding.equals(current.binding)&&hash.equals(current.credentialHash)
                    &&android.os.SystemClock.elapsedRealtime()<current.expires){
                try{return exchangeFrame(origin,request,cert,transport,attempt,current);}
                catch(ExpiredRead expired){ /* 410 before dispatch. Retry a read only, using a new session. */ }
            }else current.close();
        }
        return exchangeFrame(origin,request,cert,transport,attempt,
                network==0?null:new Read(origin,cert,binding,hash,network));
    }

    interface Transport { JSONObject send(JSONObject packet) throws Exception; }
    static JSONObject remote(String origin,JSONObject login,String certificate,Transport transport) throws Exception {
        return remote(origin,login,certificate,transport,null);
    }
    static JSONObject remote(String origin,JSONObject login,String certificate,Transport transport,
                                     RoutePolicy.Attempt attempt) throws Exception {
        return exchangeFrame(origin,login,certificate,transport,attempt,null);
    }
    private static JSONObject exchangeFrame(String origin,JSONObject login,String certificate,Transport transport,
                                             RoutePolicy.Attempt attempt,Read read) throws Exception {
        // 大响应按实际包长分配，预留 TLS 记录开销。
        String path=login.optString("path");
        boolean large=path.equals("self/profile/export")||path.equals("account/sources")||path.matches("account/items/[a-f0-9]{32}");
        int capacity=attempt==null?MAX:large?34*MAX:12*MAX;
        boolean resume=read!=null&&read.engine!=null;
        boolean retained=false;
        byte[] expected=Base64.decode(certificate,Base64.DEFAULT);
        SSLEngine engine;
        if(resume)engine=read.engine;
        else{
            X509Certificate leaf=(X509Certificate)CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(expected));
            leaf.checkValidity();
            KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);
            trust.setCertificateEntry("hub",leaf);
            TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tm.init(trust);
            SSLContext context=SSLContext.getInstance("TLS");context.init(null,tm.getTrustManagers(),null);
            engine=context.createSSLEngine();
            engine.setUseClientMode(true);
            engine.beginHandshake();
        }
        try{
            ByteBuffer empty=ByteBuffer.allocate(0),output=ByteBuffer.allocate(MAX),app=ByteBuffer.allocate(MAX);
            ByteBuffer input=empty;
            ByteBuffer request=empty;
            boolean sent=resume;
            String channel=resume?read.channel:"";
            boolean reusable=resume;
            if(resume){
                request=readFrame(login);
                attempt.sent=true;
            }
            for(int step=0;step<192;step++){
                SSLEngineResult.HandshakeStatus state=engine.getHandshakeStatus();
                if(state==SSLEngineResult.HandshakeStatus.NEED_TASK){
                    Runnable task;
                    while((task=engine.getDelegatedTask())!=null)task.run();
                    continue;
                }
                if(state==SSLEngineResult.HandshakeStatus.NEED_WRAP||
                        state==SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING&&request.hasRemaining()){
                    SSLEngineResult result=engine.wrap(state==SSLEngineResult.HandshakeStatus.NEED_WRAP?empty:request,output);
                    if(result.getStatus()!=SSLEngineResult.Status.OK)throw new SSLException("TLS write failed");
                    continue;
                }
                if(input.hasRemaining()){
                    SSLEngineResult result=engine.unwrap(input,app);
                    if(result.getStatus()!=SSLEngineResult.Status.OK)throw new SSLException("TLS read failed");
                    continue;
                }
                if(state==SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING&&app.position()>0){
                    if(app.get(app.position()-1)!='\n')throw new IOException();
                    JSONObject response=new JSONObject(new String(app.array(),0,app.position(),StandardCharsets.UTF_8));
                    app.clear();
                    if(!sent){
                        if(!MessageDigest.isEqual(expected,engine.getSession().getPeerCertificates()[0].getEncoded())
                                ||!origin.equals(response.getString("origin"))||!response.getBoolean("ready"))
                            throw new SSLException("Hub identity mismatch");
                        reusable=read!=null&&response.optInt("read_reuse")==1;
                        request=reusable?readFrame(login):ByteBuffer.wrap((login.toString()+"\n").getBytes(StandardCharsets.UTF_8));
                        if(attempt!=null)attempt.sent=true;
                        sent=true;
                        continue;
                    }
                    if(!channel.isEmpty()&&(!reusable||!channel.matches("r[.][a-zA-Z0-9_-]{32}")))throw new IOException();
                    if(response.has("error")){
                        int code=response.optInt("status",401);
                        Hub.Problem specific=login.has("username")&&!login.has("invite")?
                                loginProblem(code,response):Hub.specificProblem(code,response);
                        if(specific!=null)throw specific;
                        throw problem(code,"DELETE".equals(login.optString("method"))?"logout":
                                login.optString("path").startsWith("self/")?"self":
                                login.optString("path").startsWith("account/")?"account":
                                attempt!=null?"subscriptions":login.has("invite")?"register":"login");
                    }
                    if(!channel.isEmpty()){
                        read.engine=engine;read.channel=channel;
                        synchronized(PublicLogin.class){clearReads();idle=read;}
                        retained=true;
                    }
                    if(attempt!=null)return response;
                    String lan=Hub.origin(response.getString("lan"));
                    JSONObject routes=response.getJSONObject("routes");
                    if(!routes.optBoolean("enabled")||(!origin.equals(routes.optString("direct"))&&
                            !origin.equals(routes.optString("backup"))))throw new SSLException("Hub route mismatch");
                    return response.put("lan",lan).put("certificate",certificate);
                }
                if(output.position()==0)throw new SSLException("TLS incomplete");
                String record=Base64.encodeToString(output.array(),0,output.position(),Base64.NO_WRAP);
                output.clear();
                JSONObject packet=transport.send(new JSONObject().put("channel",channel).put("data",record));
                channel=packet.getString("channel");
                byte[] bytes=Base64.decode(packet.getString("data"),Base64.NO_WRAP);
                if(bytes.length>capacity)throw new IOException();
                input=ByteBuffer.wrap(bytes);
                // 每个握手完成后的服务端响应是一整帧，可能包含多条 TLS 记录。
                if(app.position()==0&&app.capacity()<bytes.length+MAX)
                    app=ByteBuffer.allocate(bytes.length+MAX);
            }
            throw new SSLException("TLS exchange limit");
        }finally{if(!retained)engine.closeOutbound();}
    }
    private static ByteBuffer readFrame(JSONObject login) throws Exception {
        JSONObject copy=new JSONObject(login.toString()).put("reuse",true);
        return ByteBuffer.wrap((copy.toString()+"\n").getBytes(StandardCharsets.UTF_8));
    }
}
