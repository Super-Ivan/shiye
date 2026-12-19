package cn.shiye.reader;

import android.content.Context;
import android.util.Base64;
import org.json.JSONObject;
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

    static JSONObject exchange(Context ctx,String target,String imported,String action,JSONObject body) throws Exception {
        if(!"login".equals(action)&&!"pair".equals(action))throw new IOException();
        final Hub hub=new Hub(ctx);
        if(action.equals("login")&&!BuildConfig.SHIYE_DIRECT.isEmpty()&&
                (target.equals(BuildConfig.SHIYE_DIRECT)||target.equals(Hub.DEFAULT)&&imported.isEmpty())){
            String[] urls={Hub.DEFAULT,BuildConfig.SHIYE_DIRECT,BuildConfig.SHIYE_BACKUP};
            // 只自动重试无密码的入口探测。登录请求发出后禁止重放。
            int count=urls[2].isEmpty()?2:3;
            int first=target.equals(Hub.DEFAULT)?RoutePolicy.LAN:RoutePolicy.DIRECT;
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
            if(local&&factory!=null&&(e.status==404||e.status==405))
                return fetch(target,action,body,factory);
            throw e;
        }
        if(attempt!=null)attempt.sent=true;
        if(!"shiye-1".equals(entry.optString("protocol")))throw new Hub.Problem(0,"无法识别拾页服务器，请核对地址");
        if("login".equals(action)&&"admin".equalsIgnoreCase(body.optString("username"))&&
                entry.optBoolean("split_admin",true))throw new Hub.Problem(403,MANAGEMENT);
        if("lan".equals(entry.optString("mode"))){
            if(!local&&factory==null)
                throw new Hub.Problem(403,"此地址是内网入口，请先导入该 Hub 的连接配置");
            return fetch(target,action,body,factory);
        }
        if(!"remote".equals(entry.optString("mode")))throw new Hub.Problem(403,"该入口没有开启远程登录");
        if(!"login".equals(action))throw new Hub.Problem(403,"公网请使用账号密码，配对码只在内网使用");
        String cert=hub.identityCert(Hub.DEFAULT,imported);
        if(cert.isEmpty())throw new Hub.Problem(0,"首次连接此 Hub 请先导入它的服务器配置");
        return remote(target,body,cert,packet->fetch(target,"connect",packet,null)).put("entryOrigin",target);
    }

    private static Hub.Problem problem(int code,String action){
        return new Hub.Problem(code,switch(code){
            case 401 -> "pair".equals(action)?"配对码无效或已过期":"账号或密码错误，或账号已停用";
            case 403 -> "此入口不允许登录，请核对地址或联系管理员";
            case 404,405 -> "未找到拾页登录入口，请检查域名、端口及服务器版本";
            case 429 -> "尝试过于频繁，请稍后再试";
            default -> "连接未完成，请检查服务器地址和网络";
        });
    }

    static JSONObject fetch(String origin,String path,JSONObject data,SSLSocketFactory factory) throws Exception {
        HttpsURLConnection c=(HttpsURLConnection)new URL(origin+"/api/v1/"+path).openConnection(Proxy.NO_PROXY);
        try{
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setConnectTimeout(path.equals("entry")?(origin.equals(Hub.DEFAULT)?1600:3600):5500);
            c.setReadTimeout(path.equals("entry")?4000:10000);
            c.setRequestProperty("Cache-Control","no-store");
            if(factory!=null)c.setSSLSocketFactory(factory);
            else if(origin.equals(BuildConfig.SHIYE_DIRECT))
                c.setSSLSocketFactory(new RouteSocketFactory(c.getSSLSocketFactory()));
            if(data!=null){
                byte[] bytes=data.toString().getBytes(StandardCharsets.UTF_8);
                c.setRequestMethod("POST");c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/json");
                c.setFixedLengthStreamingMode(bytes.length);
                try(OutputStream out=c.getOutputStream()){out.write(bytes);}
            }
            int code=c.getResponseCode();
            if(code!=200)throw problem(code,path);
            if(c.getContentType()==null||!c.getContentType().startsWith("application/json"))throw problem(404,path);
            try(InputStream in=c.getInputStream()){
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buf=new byte[4096];int n;
                while((n=in.read(buf))!=-1){
                    if(out.size()+n>MAX)throw new IOException();
                    out.write(buf,0,n);
                }
                return new JSONObject(out.toString("UTF-8"));
            }
        }finally{c.disconnect();}
    }

    interface Transport { JSONObject send(JSONObject packet) throws Exception; }
    static JSONObject remote(String origin,JSONObject login,String certificate,Transport transport) throws Exception {
        byte[] expected=Base64.decode(certificate,Base64.DEFAULT);
        X509Certificate leaf=(X509Certificate)CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(expected));
        leaf.checkValidity();
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);
        trust.setCertificateEntry("hub",leaf);
        TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(trust);
        SSLContext context=SSLContext.getInstance("TLS");context.init(null,tm.getTrustManagers(),null);
        SSLEngine engine=context.createSSLEngine();
        engine.setUseClientMode(true);
        engine.beginHandshake();
        try{
            ByteBuffer empty=ByteBuffer.allocate(0),output=ByteBuffer.allocate(MAX),app=ByteBuffer.allocate(MAX);
            ByteBuffer input=ByteBuffer.allocate(MAX);input.flip();
            ByteBuffer request=empty;
            boolean sent=false;
            String channel="";
            for(int step=0;step<96;step++){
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
                        request=ByteBuffer.wrap((login.toString()+"\n").getBytes(StandardCharsets.UTF_8));
                        sent=true;
                        continue;
                    }
                    if(!channel.isEmpty())throw new IOException();
                    if(response.has("error"))throw problem(response.optInt("status",401),"login");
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
                if(bytes.length>MAX)throw new IOException();
                input.clear();input.put(bytes);input.flip();
            }
            throw new SSLException("TLS exchange limit");
        }finally{engine.closeOutbound();}
    }
}
