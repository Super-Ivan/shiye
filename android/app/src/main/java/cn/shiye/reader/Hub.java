package cn.shiye.reader;

import android.content.*;
import android.security.keystore.*;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.concurrent.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.*;
import org.json.*;

final class Hub {
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    // 排队及多次请求的任务始终绑定发起时的配对，防止换号后用新凭据提交旧操作。
    private static final ThreadLocal<String> jobSession=new ThreadLocal<>();
    void execute(Runnable task){
        String session=generation();
        IO.execute(()->{
            if(!session.equals(generation()))return;
            jobSession.set(session);
            try{task.run();}finally{jobSession.remove();}
        });
    }
    static final String DEFAULT = BuildConfig.SHIYE_ORIGIN;
    String server(){return prefs.getString("origin",DEFAULT);}
    static final int AUTO=-1;
    static String enteredOrigin(String input) throws Problem {
        String raw=input.trim();
        if(!raw.isEmpty()&&!raw.contains("://"))raw="https://"+raw;
        return origin(raw);
    }
    static String origin(String input) throws Problem {
        try{
            URI u=new URI(input.trim()).parseServerAuthority();
            int port=u.getPort();
            if("https".equalsIgnoreCase(u.getScheme()) && u.getHost()!=null && u.getRawUserInfo()==null
                    && u.getRawQuery()==null && u.getRawFragment()==null && port!=0 && port<=65535
                    && ("".equals(u.getRawPath())||"/".equals(u.getRawPath())) && !u.getRawAuthority().endsWith(":"))
                return "https://"+u.getHost()+(port<0?"":":"+port);
        }catch(URISyntaxException ignored){}
        throw new Problem(0,"请填写 HTTPS 服务器地址，可带端口，不含路径、账号或参数");
    }
    static final String ALIAS = "shiye.device.v1";
    final Context ctx;
    final SharedPreferences prefs;
    private static volatile SSLSocketFactory tls;
    private static final RoutePolicy.Recent recent=new RoutePolicy.Recent();
    private static long routeEpoch;

    Hub(Context context) {
        ctx=context.getApplicationContext();
        prefs=ctx.getSharedPreferences("reader",Context.MODE_PRIVATE);
    }

    private static X509Certificate certificate(String encoded) throws Exception {
        byte[] bytes=Base64.decode(encoded,Base64.NO_WRAP);
        X509Certificate cert=(X509Certificate)CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(bytes));
        if(!MessageDigest.isEqual(bytes,cert.getEncoded()))throw new IOException();
        cert.checkValidity();
        return cert;
    }

    JSONObject profile(android.net.Uri uri) throws Exception {
        try{
            if(!"content".equals(uri.getScheme()))throw new IOException();
            byte[] bytes=new byte[16385];
            int size=0;
            try(InputStream in=ctx.getContentResolver().openInputStream(uri)){
                while(size<bytes.length){
                    int n=in.read(bytes,size,bytes.length-size);
                    if(n<0)break;
                    size+=n;
                }
            }
            if(size>=bytes.length)throw new IOException();
            JSONObject data=new JSONObject(new String(bytes,0,size,StandardCharsets.UTF_8));
            if(!"shiye-1".equals(data.getString("format")))throw new IOException();
            String target=origin(data.getString("origin"));
            X509Certificate cert=certificate(data.getString("certificate"));
            StringBuilder hash=new StringBuilder();
            for(byte b:MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()))
                hash.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
            if(!hash.toString().equals(data.getString("sha256")))throw new IOException();
            return data.put("origin",target);
        }catch(Exception e){
            throw new Problem(0,"配置无效或证书已过期，请从目标服务器重新下载");
        }
    }

    private SSLSocketFactory factory(String imported) throws Exception {
        if(tls==null||!imported.isEmpty()){
            KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());
            trust.load(null);
            if(imported.isEmpty()){
                int id=ctx.getResources().getIdentifier(BuildConfig.SHIYE_CERT_RESOURCE,"raw",ctx.getPackageName());
                if(id==0)throw new IOException("请先导入自己服务器的证书配置");
                try(InputStream input=ctx.getResources().openRawResource(id)){
                    trust.setCertificateEntry("local",CertificateFactory.getInstance("X.509").generateCertificate(input));
                }
            }else{
                trust.setCertificateEntry("imported",certificate(imported));
            }
            TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            managers.init(trust);
            SSLContext ssl=SSLContext.getInstance("TLS");
            ssl.init(null,managers.getTrustManagers(),null);
            if(!imported.isEmpty())return ssl.getSocketFactory();
            tls=ssl.getSocketFactory();
        }
        return tls;
    }

    private SecretKey key() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if(store.containsAlias(ALIAS)) return (SecretKey)store.getKey(ALIAS,null);
        KeyGenerator gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }

    boolean paired(){return prefs.contains("device");}
    String generation(){return prefs.getString("iv","");}
    String account(){return prefs.getString("account","");}
    // 组件及恢复状态只携带会话标识，不携带令牌或密文。
    String sessionTag(){
        String iv=generation();
        return iv.isEmpty()?"":java.util.UUID.nameUUIDFromBytes(iv.getBytes(StandardCharsets.UTF_8)).toString();
    }
    private String binding(){return prefs.getString("routeIv","");}
    boolean routesDisabled(){return prefs.getBoolean("lanOnly",false);}
    boolean routesEnabled(){return paired()&&!routesDisabled()&&!binding().isEmpty();}
    private long network(){
        android.net.ConnectivityManager cm=ctx.getSystemService(android.net.ConnectivityManager.class);
        android.net.Network net=cm==null?null:cm.getActiveNetwork();
        return net==null?0:net.getNetworkHandle();
    }
    int preference(){return routesDisabled()?RoutePolicy.LAN:prefs.getInt("preferredRoute",AUTO);}
    private int activeRoute(){
        if(!routesEnabled())return RoutePolicy.LAN;
        int chosen=preference();
        return chosen==AUTO?recent.first(binding(),network(),android.os.SystemClock.elapsedRealtime()):chosen;
    }
    boolean remoteActive(){return activeRoute()!=RoutePolicy.LAN;}
    String routeLabel(){
        return switch(activeRoute()){
            case RoutePolicy.DIRECT -> "IPv6 直连";
            case RoutePolicy.BACKUP -> "Cloudflare 备用";
            default -> "家庭内网";
        };
    }
    void enableRoutes(){
        synchronized(Hub.class){
            if(jobSession.get()!=null&&!jobSession.get().equals(generation()))return;
            routeEpoch++;prefs.edit().remove("lanOnly").remove("preferredRoute").apply();
        }
    }
    void disableRoutes(){removeRoutes(true);}
    void clearRoutes(){removeRoutes(false);}
    private void removeRoutes(boolean disable){
        synchronized(Hub.class){
            if(jobSession.get()!=null&&!jobSession.get().equals(generation()))return;
            routeEpoch++;
            SharedPreferences.Editor editor=prefs.edit().remove("routeIv").remove("routeData").remove("routeBackup")
                    .remove("routeCount").remove("followAll");
            if(disable||preference()!=RoutePolicy.LAN)editor.remove("preferredRoute");
            if(disable)editor.putBoolean("lanOnly",true);
            editor.apply();
        }
    }

    private static RoutePolicy routes(JSONObject data) throws Exception {
        return new RoutePolicy(data.getString("direct"),data.getString("backup"),
                data.getString("direct_token"),data.getString("backup_token"),data.optBoolean("signed",false));
    }
    private static byte[] routeContext(String target,String session){
        return ("shiye.routes.v1\n"+target+"\n"+session).getBytes(StandardCharsets.UTF_8);
    }

    // 只能通过已配对的原始入口领取。密文与本次配对绑定，远程配置不继承到其他服务器。
    void syncRoutes() throws Exception {
        final String session,target,imported;
        final long epoch;
        synchronized(Hub.class){
            if(!paired()||routesDisabled())return;
            session=generation();target=server();imported=prefs.getString("certificate","");epoch=routeEpoch;
        }
        JSONObject config=request(target,imported,"mobile-config","GET",null,session);
        if(Boolean.FALSE.equals(config.opt("enabled"))){
            synchronized(Hub.class){if(epoch==routeEpoch&&session.equals(generation()))clearRoutes();}
            return;
        }
        if(!Boolean.TRUE.equals(config.opt("enabled")))throw new IOException();
        RoutePolicy checked=routes(config);
        String lan=token();
        if(lan.equals(checked.directToken)||lan.equals(checked.backupToken))throw new IOException();
        String current=binding();
        if(!current.isEmpty()){
            try{
                RoutePolicy old=decryptRoutes(target,session,current);
                if(old.signed==checked.signed&&old.direct.equals(checked.direct)&&old.backup.equals(checked.backup)&&
                   old.directToken.equals(checked.directToken)&&old.backupToken.equals(checked.backupToken)
                   &&prefs.getInt("routeCount",-1)==config.optInt("count",-1)
                   &&prefs.getBoolean("followAll",false)==config.optBoolean("follow",false))return;
            }catch(Exception unavailable){/* 已认证的内网响应可替换损坏的远程配置。 */}
        }
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,key());
        cipher.updateAAD(routeContext(target,session));
        byte[] encrypted=cipher.doFinal(config.toString().getBytes(StandardCharsets.UTF_8));
        synchronized(Hub.class){
            if(epoch!=routeEpoch||routesDisabled()||!session.equals(generation())||!target.equals(server()))return;
            routeEpoch++;
            SharedPreferences.Editor update=prefs.edit();
            if(checked.backup.isEmpty()&&preference()==RoutePolicy.BACKUP)update.remove("preferredRoute");
            update.putString("routeIv",Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP))
                .putString("routeData",Base64.encodeToString(encrypted,Base64.NO_WRAP))
                .putInt("routeCount",config.optInt("count",-1)).putBoolean("followAll",config.optBoolean("follow",false))
                .putBoolean("routeBackup",!checked.backup.isEmpty()).apply();
        }
    }

    String[] addresses() throws Exception {
        String base=server();
        if(!routesEnabled())return new String[]{base};
        RoutePolicy r=decryptRoutes(base,generation(),binding());
        return r.backup.isEmpty()?new String[]{base,r.direct}:new String[]{base,r.direct,r.backup};
    }

    // 只试已配对入口和它下发的两个地址，绝不将凭据发送到输入框中的新域名。
    JSONObject inspectRoute(int choice,boolean save) throws Exception {
        String session=generation(),iv=binding(),target=server();
        Reply reply=receive(target,prefs.getString("certificate",""),"session","GET",null,session,choice);
        JSONObject info=new JSONObject(new String(reply.bytes,StandardCharsets.UTF_8));
        String id=info.getString("id");
        if(!id.matches("[a-f0-9]{16}"))throw new IOException();
        synchronized(Hub.class){
            if(!session.equals(generation())||!iv.equals(binding())||!id.equals(prefs.getString("deviceId",id)))
                throw new IOException();
            SharedPreferences.Editor e=prefs.edit().putString("deviceId",id);
            String user=info.optString("account","");
            if(!user.isEmpty()){
                if(!account().isEmpty()&&!user.equals(account()))throw new IOException();
                e.putString("account",user);
            }
            if(reply.route==RoutePolicy.LAN)e.putString("localWeb",info.optString("local_web",""));
            if(save)e.putInt("preferredRoute",choice);
            e.apply();
        }
        return info.put("line",reply.route);
    }

    private RoutePolicy decryptRoutes(String target,String session,String iv) throws Exception {
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP)));
        cipher.updateAAD(routeContext(target,session));
        byte[] plain=cipher.doFinal(Base64.decode(prefs.getString("routeData",""),Base64.NO_WRAP));
        return routes(new JSONObject(new String(plain,StandardCharsets.UTF_8)));
    }
    void forget(){
        // 旧版 Android 对 clear() 不发送逐键通知，显式写入退出标志。
        synchronized(Hub.class){routeEpoch++;prefs.edit().clear().putBoolean("lanOnly",routesDisabled()).putBoolean("signedOut",true).apply();}
        Pictures.clear();
        ArticlePicture.clear(this);
        Shelf.redrawAfterPair(this);
    }

    void pair(String address,String code,String imported) throws Exception {
        finishPair(preparePair(address,code,imported,generation()));
    }

    JSONObject preparePair(String address,String code,String imported,String previous) throws Exception {
        return prepare(address,"pair",new JSONObject().put("code",code),imported,previous);
    }
    JSONObject prepareLogin(String address,String username,String password,String imported,String previous) throws Exception {
        return prepare(address,"login",new JSONObject().put("username",username).put("password",password),imported,previous);
    }
    private JSONObject prepare(String address,String action,JSONObject body,String imported,String previous) throws Exception {
        if(!previous.equals(generation()))throw new IOException();
        String target=origin(address);
        JSONObject response=request(target,imported,action,"POST",body,previous);
        String token=response.getString("token");
        String user=response.optString("account","");
        if(action.equals("login")&&(user.isEmpty()||!user.equalsIgnoreCase(body.getString("username"))))throw new IOException();
        if(!token.matches("[A-Za-z0-9_-]{43}"))throw new IOException();
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key());
        return new JSONObject().put("previous",previous).put("origin",target).put("certificate",imported)
                .put("account",user)
                .put("iv",Base64.encodeToString(c.getIV(),Base64.NO_WRAP))
                .put("device",Base64.encodeToString(c.doFinal(token.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP));
    }

    void finishPair(JSONObject pending) throws Exception {
        synchronized(Hub.class){
            if(!generation().equals(pending.getString("previous")))throw new IOException();
            routeEpoch++;
            prefs.edit().clear().putBoolean("lanOnly",routesDisabled()).putString("origin",pending.getString("origin"))
                .putString("account",pending.getString("account"))
                .putString("certificate",pending.getString("certificate")).putString("iv",pending.getString("iv"))
                .putString("device",pending.getString("device")).apply();
        }
        Pictures.clear();
        ArticlePicture.clear(this);
        Shelf.redrawAfterPair(this);
    }

    private String token() throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(prefs.getString("iv",""),0)));
        return new String(c.doFinal(Base64.decode(prefs.getString("device",""),0)),StandardCharsets.UTF_8);
    }

    static class Problem extends IOException {
        final int status;
        Problem(int s,String msg){super(msg);status=s;}
    }

    // 将来源标记留在内存里，异步回调保存结果时不依赖可能已改变的当前线路。
    private static final class RemoteResult extends JSONObject {
        RemoteResult(String raw) throws JSONException {super(raw);}
    }
    static boolean remoteResult(JSONObject result){return result instanceof RemoteResult;}

    JSONObject get(String path) throws Exception {
        String session=generation();
        JSONObject result=call(path,"GET",null,session);
        if(!remoteResult(result)&&(path.startsWith("items?")||path.startsWith("items/")))
            LocalCache.observe(this,session,result);
        return result;
    }

    JSONObject call(String path,String method,JSONObject data) throws Exception {
        return call(path,method,data,generation());
    }
    JSONObject call(String path,String method,JSONObject data,String session) throws Exception {
        if(!session.equals(generation()))throw new IOException();
        JSONObject result=request(server(),prefs.getString("certificate",""),path,method,data,session);
        if(remoteResult(result))return result;
        // 网络写入成功即更新桌面，即使用户已离开编辑页、回调被丢弃。
        if(path.equals("sources")||path.startsWith("sources/")||path.startsWith("source-groups/")){
            if(method.equals("GET"))Shelf.sources(this,session,result);
            else Shelf.changed(this,session,path,data);
        }
        return result;
    }
    // 批量导入沿用单源接口，整批结束后统一通知桌面。
    void importRss(String generation,JSONObject body) throws Exception {
        if(generation.isEmpty()||!generation.equals(generation()))throw new IOException();
        request(server(),prefs.getString("certificate",""),"sources","POST",body,generation);
    }
    private static boolean anonymous(String path,String method){
        return method.equals("POST")&&(path.equals("pair")||path.equals("login"));
    }
    private JSONObject request(String target,String imported,String path,String method,JSONObject data,String session) throws Exception {
        Reply reply=receive(target,imported,path,method,data,session);
        String text=new String(reply.bytes,StandardCharsets.UTF_8);
        return reply.remote?new RemoteResult(text):new JSONObject(text);
    }
    byte[] picture(String path,String session) throws Exception {
        if(!path.matches("items/[0-9a-f]{32}/images/[0-9]+/[0-9]+")||session.isEmpty())throw new IOException();
        return receive(server(),prefs.getString("certificate",""),path,"GET",null,session).bytes;
    }

    private static final class Reply {
        final byte[] bytes;
        final boolean remote;
        final int route;
        Reply(byte[] bytes,int route){this.bytes=bytes;this.route=route;this.remote=route!=RoutePolicy.LAN;}
    }

    private Reply receive(String target,String imported,String path,String method,JSONObject data,String session) throws Exception {
        return receive(target,imported,path,method,data,session,null);
    }
    private Reply receive(String target,String imported,String path,String method,JSONObject data,String session,Integer probe) throws Exception {
        if(jobSession.get()!=null&&!session.equals(jobSession.get()))throw new IOException();
        boolean anonymous=anonymous(path,method);
        String iv=binding();
        int last=RoutePolicy.LAN;
        if(!anonymous&&!iv.isEmpty()&&routesEnabled()&&RoutePolicy.canSwitch(path,method))
            last=prefs.getBoolean("routeBackup",false)?RoutePolicy.BACKUP:RoutePolicy.DIRECT;
        long handle=last==RoutePolicy.LAN?0:network();
        int first=last==RoutePolicy.LAN?RoutePolicy.LAN:recent.first(iv,handle,android.os.SystemClock.elapsedRealtime());
        boolean switching=last!=RoutePolicy.LAN;
        if(switching||probe!=null){
            int mode=probe==null?preference():probe;
            if(mode<AUTO||mode>last)throw new Problem(0,"请在家同步远程授权");
            if(mode!=AUTO)first=last=mode;
            else if(probe!=null)first=RoutePolicy.LAN;
        }
        byte[] payload=data==null?null:data.toString().getBytes(StandardCharsets.UTF_8);
        return RoutePolicy.run(first,last,attempt->{
            boolean remote=attempt.route!=RoutePolicy.LAN;
            HttpsURLConnection conn=null;
            try{
                boolean signed=false;
                String endpoint=target,credential="";
                if(!anonymous){
                    if(remote){
                        RoutePolicy policy=decryptRoutes(target,session,iv);
                        signed=policy.signed;
                        boolean direct=attempt.route==RoutePolicy.DIRECT;
                        endpoint=direct?policy.direct:policy.backup;
                        credential=direct?policy.directToken:policy.backupToken;
                    }else credential=token();
                    checkSession(target,imported,session,remote?iv:null);
                }
                URL url=new URL(endpoint+"/api/v1/"+path);
                if(attempt.route==RoutePolicy.DIRECT){
                    RoutePolicy.requireDirect(InetAddress.getAllByName(url.getHost()));
                    checkSession(target,imported,session,iv);
                }
                conn=(HttpsURLConnection)(remote?url.openConnection(Proxy.NO_PROXY):url.openConnection());
                if(attempt.route==RoutePolicy.DIRECT)
                    conn.setSSLSocketFactory(new RouteSocketFactory(conn.getSSLSocketFactory()));
                if(!remote&&(DEFAULT.equals(target)||!imported.isEmpty()))conn.setSSLSocketFactory(factory(imported));
                if(path.equals("mobile-config")){
                    conn.setRequestProperty("X-Shiye-Mobile","1");
                    conn.setRequestProperty("X-Shiye-Roam","1");
                }
                if(signed){
                    String stamp=System.currentTimeMillis()/1000+"."+java.util.UUID.randomUUID().toString().replace("-","");
                    conn.setRequestProperty("Authorization",RoutePolicy.proof(credential,stamp,endpoint,method,path,
                            payload==null?new byte[0]:payload));
                }else if(!credential.isEmpty())conn.setRequestProperty("Authorization","Bearer "+credential);
                byte[] bytes=exchange(conn,path,method,payload,session,attempt,switching,target,imported,iv);
                if(!anonymous)checkSession(target,imported,session,remote?iv:null);
                if(switching)recent.remember(attempt.route,iv,handle,android.os.SystemClock.elapsedRealtime());
                return new Reply(bytes,attempt.route);
            }catch(Exception failed){
                if(remote)recent.invalidate(iv,handle);
                throw failed;
            }finally{if(conn!=null)conn.disconnect();}
        });
    }

    private void checkSession(String target,String imported,String session,String iv) throws IOException {
        if(session.isEmpty()||!session.equals(generation())||!target.equals(server())
                ||!imported.equals(prefs.getString("certificate",""))
                ||iv!=null&&(!iv.equals(binding())||!routesEnabled()))throw new IOException();
    }

    private byte[] exchange(HttpsURLConnection conn,String path,String method,byte[] payload,String session,
                            RoutePolicy.Attempt attempt,boolean switching,String target,String imported,String iv) throws Exception {
        boolean config=path.equals("mobile-config"),remote=attempt.route!=RoutePolicy.LAN;
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(config?1200:switching?(remote?3200:1400):4500);
        boolean mutation=payload!=null&&(path.equals("sources")||path.endsWith("/edit"));
        conn.setReadTimeout(config?1800:path.contains("/images/")?15000:mutation?30000:6500);
        conn.setRequestMethod(method);
        if(payload!=null){
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type","application/json");
            conn.setFixedLengthStreamingMode(payload.length);
            conn.connect();
            if(!anonymous(path,method))checkSession(target,imported,session,remote?iv:null);
            else if(!session.equals(generation()))throw new IOException();
            // 一旦有机会写入正文，就不能在其他入口重放请求。
            attempt.sent=true;
            try(OutputStream out=conn.getOutputStream()){out.write(payload);}
        }
        int status=conn.getResponseCode();
        if(status<200 || status>=300){
            if(config)throw new Problem(status,"无法获取远程阅读配置，请连接家庭网络后重试");
            if(remote&&(status==401||status==403||status==404||status==410||status==412))
                throw new Problem(403,"远程阅读未获授权或内容不可用，请回到家庭网络核对");
            if(path.equals("login"))throw new Problem(status,switch(status){
                case 401 -> "账号或密码错误";
                case 404,405 -> "此服务器不支持账号登录，请使用配对码";
                case 429 -> "登录尝试过多，请稍后再试";
                default -> "登录失败，请核对账号和家庭服务器地址";
            });
            if(status==401 && !anonymous(path,method)){
                synchronized(Hub.class){if(session.equals(generation()))forget();}
            }
            throw new Problem(status, switch(status){
                case 401 -> path.equals("pair")?"配对码无效或已过期":"设备已退出，请重新配对";
                case 404 -> path.startsWith("source")?"找不到此来源或服务器尚未升级":"这篇内容已撤回";
                case 409 -> path.startsWith("source-groups/")?"分组同名或已达到 100 组上限":"订阅重复或已达上限，请检查来源和分组";
                case 412 -> "其他设备已修改，请重新打开订阅源再试";
                case 429 -> "刚刚刷新过，请稍后再试";
                case 400 -> "请检查来源类型和地址或账号格式";
                case 422 -> "暂时读不到内容，请核对来源或稍后重试";
                default -> "服务暂不可用，请稍后重试";
            });
        }
        try(InputStream in=conn.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];
            for(int n;(n=in.read(buf))!=-1;){
                if(out.size()+n>(config?16384:4000000))throw new IOException();
                out.write(buf,0,n);
            }
            return out.toByteArray();
        }
    }

    static String message(Exception e){
        if(e instanceof SSLException||e instanceof java.security.cert.CertificateException)
            return "证书验证失败，请核对服务器地址及证书";
        return e instanceof Problem ? e.getMessage() : "连接失败，请检查服务器地址和网络";
    }
    JSONObject cached(String k){
        try{return new JSONObject(prefs.getString(k,"{}"));}catch(Exception e){return new JSONObject();}
    }
    void save(String k,JSONObject obj){
        if(remoteResult(obj)&&(k.startsWith("items?")||k.equals("sources")))return;
        prefs.edit().putString(k,obj.toString()).putLong(k+".at",System.currentTimeMillis()).apply();
    }
}

