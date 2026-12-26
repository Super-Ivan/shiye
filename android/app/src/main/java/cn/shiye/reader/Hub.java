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
    // 目录预览只读，慢源不能阻塞确认订阅或页面切换。
    static final ExecutorService PREVIEWS = Executors.newFixedThreadPool(2);
    // 排队及多次请求的任务始终绑定发起时的配对，防止换号后用新凭据提交旧操作。
    private static final ThreadLocal<String> jobSession=new ThreadLocal<>();
    void execute(Runnable task){execute(IO,task);}
    void execute(Executor executor,Runnable task){
        String session=generation();
        executor.execute(()->{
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
        URI preset=URI.create(DEFAULT);
        if(raw.regionMatches(true,0,"http://",0,7)){
            String value=raw.endsWith("/")?raw.substring(0,raw.length()-1):raw;
            if(value.indexOf(':',7)<0)value+=":18445";
            return origin(value);
        }
        if(preset.getPort()==18443 && raw.matches("(?i)(?:https?://)?"+
                java.util.regex.Pattern.quote(preset.getHost())+":18445/?"))return DEFAULT;
        if(raw.matches("(?i)(?:https?://)?[0-9.]+:18444/?"))
            throw new Problem(0,"此端口仅供反向代理使用，请填写服务器 IP 或公网域名");
        if(!raw.isEmpty()&&!raw.contains("://"))raw="https://"+raw;
        String target=origin(raw).toLowerCase(java.util.Locale.ROOT);
        URI uri=URI.create(target);
        String host=uri.getHost();
        if(host.matches("[0-9.]+")||host.contains(":"))return uri.getPort()<0?target+":18443":target;
        if(uri.getPort()<0&&!BuildConfig.SHIYE_DIRECT.isEmpty()
                &&host.equals(URI.create(BuildConfig.SHIYE_DIRECT).getHost()))return BuildConfig.SHIYE_DIRECT;
        return uri.getPort()==443?"https://"+host:target;
    }
    static boolean privateHttp(String target){
        if(target==null||!target.startsWith("http://"))return false;
        try{
            URI uri=new URI(target).parseServerAuthority();
            String host=uri.getHost();
            int port=uri.getPort();
            if(host==null||port<1||port>65535||port==18444||!target.equals("http://"+host+":"+port))return false;
            String[] parts=host.split("[.]");
            if(parts.length!=4)return false;
            for(String part:parts)if(!part.matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(part)>255)return false;
            return host.startsWith("10.")||host.startsWith("192.168.")||host.equals("127.0.0.1")||
                    parts[0].equals("172")&&Integer.parseInt(parts[1])>=16&&Integer.parseInt(parts[1])<=31;
        }catch(URISyntaxException e){return false;}
    }

    static HttpURLConnection lanHttp(String origin,String path)throws IOException{
        if(!privateHttp(origin)||!path.matches("[a-zA-Z0-9].*")||path.startsWith("mobile-config")||
                path.equals("connect")||path.equals("deliver"))throw new IOException();
        HttpURLConnection c=(HttpURLConnection)new URL(origin+"/api/v1/"+path).openConnection(Proxy.NO_PROXY);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("X-Shiye-LAN","1");
        return c;
    }
    static String origin(String input) throws Problem {
        String target=input.trim().toLowerCase(java.util.Locale.ROOT);
        if(privateHttp(target))return target;
        if(target.startsWith("http://"))throw new Problem(0,"HTTP 仅限局域网 IPv4 地址，请检查端口");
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
    private volatile String lastLan="";
    private void checkLan(String target,String site) throws Exception {
        if(!site.matches("[a-f0-9]{64}"))throw new IOException();
        long net=network();
        String key=target+"|"+site+"|"+net;
        if(net!=0&&key.equals(lastLan))return;
        JSONObject info=PublicLogin.fetch(target,"entry",null,null);
        if(net!=network()||!site.equals(info.optString("lan_site"))||!"lan".equals(info.optString("mode")))
            throw new Problem(0,"局域网或服务器已更换，请核对地址后重新登录");
        if(net!=0)lastLan=key;
    }
    static final String ALIAS = "shiye.device.v1";
    final Context ctx;
    final SharedPreferences prefs;
    final SavedAccounts saved=new SavedAccounts(this);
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
            if(privateHttp(target))throw new IOException();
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

    String identityCert(String target,String imported) throws Exception {
        if(!target.equalsIgnoreCase(DEFAULT)||!imported.isEmpty())return imported;
        int id=ctx.getResources().getIdentifier(BuildConfig.SHIYE_CERT_RESOURCE,"raw",ctx.getPackageName());
        if(id==0)return "";
        try(InputStream input=ctx.getResources().openRawResource(id)){
            return Base64.encodeToString(CertificateFactory.getInstance("X.509").generateCertificate(input)
                    .getEncoded(),Base64.NO_WRAP);
        }
    }

    SSLSocketFactory factory(String imported) throws Exception {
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

    synchronized SecretKey key() throws Exception {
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
    boolean publicOnly(){return prefs.getBoolean("publicOnly",false);}
    boolean routesDisabled(){return privateHttp(server())||prefs.getBoolean("lanOnly",false);}
    boolean routesEnabled(){return paired()&&!routesDisabled()&&!binding().isEmpty();}
    long network(){
        android.net.ConnectivityManager cm=ctx.getSystemService(android.net.ConnectivityManager.class);
        android.net.Network net=cm==null?null:cm.getActiveNetwork();
        return net==null?0:net.getNetworkHandle();
    }
    boolean publicNetwork(String target){
        // 默认移动数据上无需等待家庭 IP 超时。VPN、Wi-Fi、以太网及未知网络照常探测。
        String host=android.net.Uri.parse(target).getHost();
        if(host==null||!host.matches("(10|192\\.168|172\\.(1[6-9]|2[0-9]|3[01]))\\.[0-9.]+"))return false;
        android.net.ConnectivityManager cm=ctx.getSystemService(android.net.ConnectivityManager.class);
        if(cm==null)return false;
        android.net.Network net=cm.getActiveNetwork();
        if(net==null)return false;
        android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(net);
        if(caps==null||!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ||!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
                ||caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                ||caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
                ||caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN))return false;
        android.net.LinkProperties lp=cm.getLinkProperties(net);
        if(lp==null)return false;
        try{
            InetAddress lan=InetAddress.getByName(host);
            for(android.net.RouteInfo route:lp.getRoutes())
                if(!route.isDefaultRoute()&&route.matches(lan))return false;
        }catch(Exception unavailable){return false;}
        return true;
    }

    int preference(){return routesDisabled()?RoutePolicy.LAN:prefs.getInt("preferredRoute",AUTO);}
    int loginRoute(){return prefs.getInt("loginRoute",RoutePolicy.LAN);}
    boolean publicLogin(){return publicOnly()||loginRoute()!=RoutePolicy.LAN;}
    int activeRoute(){
        if(publicOnly())return RoutePolicy.DIRECT;
        if(!routesEnabled())return RoutePolicy.LAN;
        int chosen=preference();
        if(chosen!=AUTO)return chosen;
        int cached=recent.first(binding(),network(),android.os.SystemClock.elapsedRealtime());
        return RoutePolicy.automatic(loginRoute(),cached,prefs.getBoolean("routeBackup",false)?
                RoutePolicy.BACKUP:RoutePolicy.DIRECT,!publicLogin()&&cached==RoutePolicy.LAN&&publicNetwork(server()));
    }
    boolean remoteActive(){return activeRoute()!=RoutePolicy.LAN;}
    String routeLabel(){
        return switch(activeRoute()){
            case RoutePolicy.DIRECT -> publicOnly()?"公网":"IPv6 直连";
            case RoutePolicy.BACKUP -> "Cloudflare 备用";
            default -> "内网";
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
                    .remove("routeCount").remove("followAll").remove("loginRoute");
            if(disable||preference()!=RoutePolicy.LAN)editor.remove("preferredRoute");
            if(disable)editor.putBoolean("lanOnly",true);
            editor.apply();
        }
    }

    private static RoutePolicy routes(JSONObject data) throws Exception {
        return new RoutePolicy(data.getString("direct"),data.getString("backup"),
                data.getString("direct_token"),data.getString("backup_token"),data.optBoolean("signed"),
                data.optBoolean("manage"),!data.has("account_read")||Boolean.TRUE.equals(data.opt("account_read")));
    }
    private static byte[] routeContext(String target,String session){
        return ("shiye.routes.v1\n"+target+"\n"+session).getBytes(StandardCharsets.UTF_8);
    }

    // 只能通过已配对的原始入口领取。密文与本次配对绑定，远程配置不继承到其他服务器。
    void syncRoutes() throws Exception {
        final String session,target,imported;
        final long epoch;
        synchronized(Hub.class){
            if(!paired()||routesDisabled()||publicOnly())return;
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
                if(old.signed==checked.signed&&old.manage==checked.manage&&old.accountRead==checked.accountRead&&
                   old.direct.equals(checked.direct)&&old.backup.equals(checked.backup)&&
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
            if(checked.backup.isEmpty()){
                if(preference()==RoutePolicy.BACKUP)update.remove("preferredRoute");
                if(loginRoute()==RoutePolicy.BACKUP)update.putInt("loginRoute",RoutePolicy.DIRECT);
            }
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
        String known=prefs.getString("deviceId","");
        if(known.isEmpty()&&"admin".equals(account())&&"admin".equals(info.optString("previous_account")))
            known=deviceId(token());
        synchronized(Hub.class){
            if(!session.equals(generation())||!iv.equals(binding())||!id.equals(prefs.getString("deviceId",id)))
                throw new IOException();
            SharedPreferences.Editor e=prefs.edit().putString("deviceId",id);
            String user=info.optString("account","");
            if(!user.isEmpty()){
                verifyAccount(account(),known,info);
                e.putString("account",user);
            }
            if(reply.route==RoutePolicy.LAN)e.putString("localWeb",info.optString("local_web",""));
            if(save)e.putInt("preferredRoute",choice);
            e.apply();
        }
        return info.put("line",reply.route);
    }

    // 旧配对可能从未打开过连接页，按 Hub 的公开设备编号规则核对同一令牌。
    private static String digest(String value) throws Exception {
        StringBuilder hash=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))
            hash.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        return hash.toString();
    }
    private static String deviceId(String token) throws Exception {
        return digest("device:"+digest(token)).substring(0,16);
    }
    static void verifyAccount(String expected,String deviceId,JSONObject info) throws Exception {
        String user=info.getString("account");
        if(!deviceId.isEmpty()&&!deviceId.equals(info.getString("id")))throw new IOException();
        if(expected.isEmpty()||user.equals(expected))return;
        if(!deviceId.isEmpty()&&expected.equals("admin")&&user.matches("[a-z][a-z0-9_]{2,23}")&&
                expected.equals(info.optString("previous_account")))return;
        throw new Problem(0,"账号与设备授权不匹配，请重新登录");
    }

    private RoutePolicy decryptRoutes(String target,String session,String iv) throws Exception {
        return routes(routeConfig(target,session,iv));
    }
    private JSONObject routeConfig(String target,String session,String iv) throws Exception {
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP)));
        cipher.updateAAD(routeContext(target,session));
        byte[] plain=cipher.doFinal(Base64.decode(prefs.getString("routeData",""),Base64.NO_WRAP));
        return new JSONObject(new String(plain,StandardCharsets.UTF_8));
    }
    // 撤权回执属于设备会话。页面重建、返回或结束都不能取消已确认的清理。
    boolean endSession(String session,JSONObject close) throws Exception {
        String credential;
        synchronized(Hub.class){
            if(session.isEmpty()||!session.equals(generation()))throw new IOException();
            credential=token();
        }
        receive(server(),prefs.getString("certificate",""),close==null?"session":"self/profile/close",
                close==null?"DELETE":"POST",close,session,null,null,true);
        synchronized(Hub.class){
            if(session.equals(generation())){
                forget();
                return true;
            }
        }
        // 换号期间发起设备可能已移入记住列表。保留同账号的新授权。
        saved.removeDevice(credential);
        return false;
    }

    void forget(){
        // 旧版 Android 对 clear() 不发送逐键通知，显式写入退出标志。
        synchronized(Hub.class){
            routeEpoch++;
            SharedPreferences.Editor editor=prefs.edit().clear().putBoolean("signedOut",true);
            saved.preserve(editor);
            editor.apply();
        }
        PublicLogin.clearReads();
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
    JSONObject reclaimLogin(String address,String username,String password,String imported,String previous,String ticket) throws Exception {
        return prepare(address,"login",new JSONObject().put("username",username).put("password",password)
                .put("reclaim",ticket),imported,previous);
    }
    JSONObject prepareRegistration(String address,String username,String password,String invite,String imported,String previous) throws Exception {
        return prepare(address,"register",new JSONObject().put("username",username).put("password",password)
                .put("invite",invite),imported,previous);
    }
    private JSONObject prepare(String address,String action,JSONObject body,String imported,String previous) throws Exception {
        if(!previous.equals(generation()))throw new IOException();
        String target=origin(address);
        if(privateHttp(target)&&!imported.isEmpty())throw new Problem(0,"HTTP 不使用证书，请手动填写局域网地址");
        long loginNetwork=network();
        JSONObject response=PublicLogin.exchange(ctx,target,imported,action,body);
        if(privateHttp(target)&&(response.has("lan")||response.has("routes")))throw new IOException();
        String user=response.optString("account","");
        if(!action.equals("pair")&&(user.isEmpty()||!user.equalsIgnoreCase(body.getString("username"))))
            throw new Problem(0,"服务器返回的账号不一致");
        String base=origin(response.optString("lan",target));
        if(privateHttp(base)&&!base.equals(target))throw new IOException();
        String cert=response.has("lan")?response.getString("certificate"):imported;
        if(!base.equals(target)&&cert.isEmpty())throw new Problem(0,"缺少内网证书，已取消登录");
        String token=response.getString("token");
        int line=RoutePolicy.LAN;
        if(response.has("lan")){
            RoutePolicy remote=routes(response.getJSONObject("routes"));
            target=response.optString("entryOrigin",target);
            if(target.equals(remote.direct))line=RoutePolicy.DIRECT;
            else if(target.equals(remote.backup))line=RoutePolicy.BACKUP;
            else throw new Problem(0,"登录域名与服务器线路不一致");
        }
        return stage(new JSONObject().put("origin",base).put("certificate",cert)
                .put("lanSite",privateHttp(base)?response.getString("lan_site"):"")
                .put("token",token).put("deviceId",deviceId(token)).put("account",user)
                .put("routes",response.optJSONObject("routes")).put("loginRoute",line).put("verifiedRoute",line).put("verifiedNetwork",loginNetwork)
                .put("lanOnly",privateHttp(target)||!response.has("lan")&&
                        base.equals(server())&&routesDisabled()),previous);
    }

    // 取出时只在内存中使用，绝不把旧缓存、阅读位置、密码或待发送任务加入账号列表。
    private JSONObject currentProfile() throws Exception {
        if(!paired()||account().isEmpty()||!remember())return null;
        JSONObject profile=new JSONObject().put("origin",server()).put("certificate",prefs.getString("certificate",""))
                .put("account",account()).put("token",token()).put("deviceId",prefs.getString("deviceId",""))
                .put("lanSite",prefs.getString("lanSite",""))
                .put("lanOnly",routesDisabled()).put("preferredRoute",preference());
        JSONObject layout=cached(prefs.contains(ReadingSections.DRAFT)?ReadingSections.DRAFT:ReadingSections.PREF);
        profile.put(ReadingSections.DRAFT,ReadingSections.draft(layout,false));
        if(routesEnabled())profile.put("routes",routeConfig(server(),generation(),binding()))
                .put("loginRoute",prefs.getInt("loginRoute",RoutePolicy.LAN));
        return profile;
    }
    boolean remember(){return prefs.getBoolean("remember",false);}
    static final class SavedExpired extends Problem {
        final String server,user,certificate;
        SavedExpired(String server,String user,String certificate){
            super(401,"此设备授权已失效，请重新登录");
            this.server=server;this.user=user;this.certificate=certificate;
        }
    }
    JSONObject prepareSaved(String id,String previous) throws Exception {
        if(!previous.equals(generation()))throw new IOException();
        JSONObject profile=saved.open(id);
        String target=profile.getString("origin"),imported=profile.getString("certificate");
        long loginNetwork=network();
        Reply reply;
        try{
            reply=receive(target,imported,"session","GET",null,previous,null,profile);
        }catch(Problem denied){
            if(denied.status==401&&!denied.remote){
                saved.remove(id,profile.getString("savedEntry"));
                throw new SavedExpired(target,profile.getString("account"),imported);
            }
            throw denied;
        }
        JSONObject info=new JSONObject(new String(reply.bytes,StandardCharsets.UTF_8));
        if(!info.getString("id").matches("[a-f0-9]{16}"))throw new IOException();
        String known=profile.optString("deviceId");
        if(known.isEmpty())known=deviceId(profile.getString("token"));
        verifyAccount(profile.getString("account"),known,info);
        return stage(profile.put("deviceId",info.getString("id")).put("account",info.getString("account"))
                .put("verifiedRoute",reply.route).put("verifiedNetwork",loginNetwork),previous);
    }

    // 重新生成会话和线路 IV。切回同一设备后，之前窗口的请求及组件点击仍然失效。
    private JSONObject stage(JSONObject profile,String previous) throws Exception {
        String target=profile.getString("origin"),token=profile.getString("token");
        if(!token.matches("[A-Za-z0-9_-]{43}"))throw new IOException();
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key());
        String iv=Base64.encodeToString(c.getIV(),Base64.NO_WRAP);
        JSONObject pending=new JSONObject().put("previous",previous).put("origin",target)
                .put("certificate",profile.getString("certificate")).put("account",profile.getString("account"))
                .put("deviceId",profile.optString("deviceId","")).put("remember",true)
                .put("lanSite",profile.optString("lanSite",""))
                .put("lanOnly",profile.optBoolean("lanOnly")).put("iv",iv)
                .put("device",Base64.encodeToString(c.doFinal(token.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP));
        if(profile.has("savedId"))pending.put("savedId",profile.getString("savedId"))
                .put("savedEntry",profile.getString("savedEntry"));
        JSONObject config=profile.optJSONObject("routes");
        if(config!=null){
            RoutePolicy checked=routes(config);
            if(token.equals(checked.directToken)||token.equals(checked.backupToken))throw new IOException();
            Cipher rc=Cipher.getInstance("AES/GCM/NoPadding");
            rc.init(Cipher.ENCRYPT_MODE,key());
            rc.updateAAD(routeContext(target,iv));
            if(config.optBoolean("public_only")&&(!target.equals(checked.direct)||!checked.backup.isEmpty()||!checked.signed))
                throw new IOException();
            pending.put("publicOnly",config.optBoolean("public_only"))
                    .put("loginRoute",profile.optInt("loginRoute",RoutePolicy.LAN))
                    .put("verifiedRoute",profile.getInt("verifiedRoute")).put("verifiedNetwork",profile.optLong("verifiedNetwork",-1))
                    .put("routeIv",Base64.encodeToString(rc.getIV(),Base64.NO_WRAP))
                    .put("routeData",Base64.encodeToString(rc.doFinal(config.toString()
                            .getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP))
                    .put("routeCount",config.optInt("count",-1)).put("followAll",config.optBoolean("follow"))
                    .put("preferredRoute",profile.optInt("preferredRoute",AUTO)).put("routeBackup",!checked.backup.isEmpty());
        }
        long epoch;
        synchronized(Hub.class){epoch=routeEpoch;}
        pending.put("wasRemembered",remember());
        saved.stage(pending,currentProfile());
        if(!previous.equals(generation()))throw new IOException();
        return pending.put("epoch",epoch);
    }

    void finishPair(JSONObject pending) throws Exception {
        synchronized(Hub.class){
            if(!generation().equals(pending.getString("previous"))||routeEpoch!=pending.getLong("epoch")||
                    remember()!=pending.getBoolean("wasRemembered"))throw new IOException();
            SharedPreferences.Editor editor=prefs.edit().clear().putBoolean("lanOnly",pending.getBoolean("lanOnly"))
                    .putBoolean("remember",pending.getBoolean("remember")).putString("origin",pending.getString("origin"))
                    .putString("account",pending.getString("account")).putString("certificate",pending.getString("certificate"))
                    .putString("lanSite",pending.optString("lanSite",""))
                    .putString("iv",pending.getString("iv")).putString("device",pending.getString("device"));
            if(!pending.getString("deviceId").isEmpty())editor.putString("deviceId",pending.getString("deviceId"));
            if(pending.has("routeIv"))editor.putBoolean("publicOnly",pending.optBoolean("publicOnly")).putInt("loginRoute",pending.getInt("loginRoute"))
                    .putString("routeIv",pending.getString("routeIv"))
                    .putString("routeData",pending.getString("routeData")).putBoolean("routeBackup",pending.getBoolean("routeBackup"))
                    .putInt("routeCount",pending.getInt("routeCount")).putBoolean("followAll",pending.getBoolean("followAll"))
                    .putInt("preferredRoute",pending.getInt("preferredRoute"));
            saved.apply(editor,pending);
            long verified=pending.optLong("verifiedNetwork",-1);
            if(verified>0&&verified==network())recent.remember(pending.getInt("verifiedRoute"),
                    pending.getString("routeIv"),verified,android.os.SystemClock.elapsedRealtime());
            routeEpoch++;
            editor.apply();
        }
        PublicLogin.clearReads();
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
        final boolean remote;
        Problem(int s,String msg){this(s,msg,false);}
        final String reason;
        final boolean supportsPending;
        Problem(int s,String msg,boolean remote){this(s,msg,remote,"",false);}
        Problem(int s,String msg,boolean remote,String reason,boolean supportsPending){
            super(msg);status=s;this.remote=remote;this.reason=reason;this.supportsPending=supportsPending;
        }
        Problem asRemote(){return new Problem(status,getMessage(),true,reason,supportsPending);}
        boolean denied(){return status==401||status==403||status==404||status==410||status==412;}
    }

    // 仅识别协议约定的错误码。不把代理返回的正文、地址或授权信息显示给用户。
    static Problem specificProblem(int status,HttpURLConnection connection){
        return specificProblem(status,connection,false);
    }
    static Problem specificProblem(int status,HttpURLConnection connection,boolean login){
        if(status<400||status>=500)return null;
        try(InputStream in=connection.getErrorStream()){
            if(in==null)return null;
            byte[] buffer=new byte[login&&status==429?32768:1024];
            int size=0,n;
            while(size<buffer.length&&(n=in.read(buffer,size,buffer.length-size))!=-1)size+=n;
            JSONObject data=new JSONObject(new String(buffer,0,size,StandardCharsets.UTF_8));
            return login?PublicLogin.loginProblem(status,data):specificProblem(status,data);
        }catch(Exception ignored){return null;}
    }
    static Problem specificProblem(int status,JSONObject result){
        if(status==422&&"feed_unavailable".equals(result.optString("error"))){
            String reason=result.optString("reason");
            return new Problem(status,SourceStatus.explain(reason),false,reason,
                Boolean.TRUE.equals(result.opt("supports_pending")));
        }
        if(status==409&&"duplicate".equals(result.optString("error")))
            return new Problem(status,"已订阅，请在「按来源」或「已归档」查看",false,"duplicate",false);
        String message=switch(result.optString("error")){
            case "not_listed" -> "此来源已下架，请重新加载目录";
            case "group_limit" -> "分组数量已达上限，请选择现有分组";
            case "rate_limited" -> "操作频繁，请稍后再试";
            case "local_required" -> "站点未开放这项个人操作，请联系管理员核对站点设置";
            case "wrong_current" -> "密码不正确，请重新输入";
            case "duplicate_grant" -> "此任务已有授权，请在列表中查看或换钥";
            case "grant_limit" -> "可用授权已满，请先撤销不用的授权";
            case "primary_protected" -> "主阅读账号不能注销";
            case "login_required" -> "请用阅读账号和密码登录后操作";
            case "export_expired" -> "导出已过期，请重新导出";
            case "export_large" -> "数据量超过手机导出限制，请在 Hub 网页导出";
            case "device_limit" -> "设备授权已满，请先在网页撤销旧设备";
            case "reclaim_stale" -> "设备状态已变更或确认已过期，请重新登录核对";
            case "source_limit","limit" -> "来源总数已满。归档和保留历史的已删除来源仍占名额";
            case "quota_exceeded" -> switch(result.optString("resource")){
                case "fetches" -> "近一小时抓取已达上限，请稍后重试";
                case "items" -> "入库文章已达上限，请联系管理员调整配额";
                case "mib" -> "存储已达上限，请联系管理员调整配额";
                case "sources" -> "启用订阅已达上限，请先暂停其他订阅或联系管理员";
                default -> "已达个人配额，请在「连接」查看用量";
            };
            default -> null;
        };
        return message==null?null:new Problem(status,message);
    }

    // 将来源标记留在内存里，异步回调保存结果时不依赖可能已改变的当前线路。
    private static final class RemoteResult extends JSONObject {
        final boolean complete;
        RemoteResult(String raw,boolean complete) throws JSONException {super(raw);this.complete=complete;}
    }
    static boolean remoteResult(JSONObject result){return result instanceof RemoteResult;}
    // 仅内网或经内层 TLS 认证的完整账号读取能恢复本机保存的私人栏目名称。
    static boolean completeRead(JSONObject result){return !(result instanceof RemoteResult r)||r.complete;}
    boolean offlineNames(){return !routesEnabled()&&canReadLocalList();}
    String routeBinding(){return binding();}

    // 内网快照可能含私人报告。不能因为 25 秒选路缓存到期就恢复旧标题。
    boolean canReadLocalList(){
        return !prefs.getBoolean("localListBlocked",false);
    }

    private void allowLocalList(String session,boolean allowed){
        synchronized(Hub.class){
            if(session.equals(generation())&&canReadLocalList()!=allowed)
                prefs.edit().putBoolean("localListBlocked",!allowed).apply();
        }
    }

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
        JSONObject result=LocalCache.visiblePage(path,request(server(),prefs.getString("certificate",""),path,method,data,session));
        // 网络写入成功即更新桌面，即使用户已离开编辑页、回调被丢弃。
        if("unread".equals(path)&&data!=null&&data.has("action")){
            // 即使用户在网络响应前离开整理页，也要使设备快照与服务器一致。
            JSONObject marks=new JSONObject();
            JSONArray ids=result.getJSONArray("ids");
            boolean read="mark".equals(data.getString("action"));
            for(int i=0;i<ids.length();i++)marks.put(ids.getString(i),new JSONObject().put("read",read));
            LocalCache.apply(this,session,marks);
            synchronized(Hub.class){
                if(session.equals(generation()))prefs.edit().remove("items?filter=unread")
                        .remove("items?filter=unread.at").remove("columnSpot.unread").apply();
            }
        }
        if(path.equals("discover")&&"POST".equals(method)&&data!=null&&"subscribe".equals(data.optString("action")))
            Shelf.changed(this,session,"sources",data);
        if(!path.equals("sources/resolve")&&(path.equals("sources")||path.startsWith("sources/")||path.startsWith("source-groups/"))){
            // 远程目录仅在内存中使用。修改后仍要清除本机旧快照。
            if(method.equals("GET")){
                if(!remoteResult(result))Shelf.sources(this,session,result);
                if("sources".equals(path))ReadingSections.confirm(this,session,result);
            }
            else Shelf.changed(this,session,path,data);
        }
        return result;
    }
    // 批量导入沿用单源接口，整批结束后统一通知桌面。
    void importRss(String generation,JSONObject body) throws Exception {
        if(generation.isEmpty()||!generation.equals(generation()))throw new IOException();
        request(server(),prefs.getString("certificate",""),"sources","POST",body,generation);
    }
    private JSONObject request(String target,String imported,String path,String method,JSONObject data,String session) throws Exception {
        Reply reply=receive(target,imported,path,method,data,session);
        String text=new String(reply.bytes,StandardCharsets.UTF_8);
        if("session".equals(path)&&"DELETE".equals(method)&&!Boolean.TRUE.equals(new JSONObject(text).opt("ok")))
            throw new Problem(0,"服务器未确认退出");
        JSONObject result=reply.remote?new RemoteResult(text,reply.personal&&RoutePolicy.accountRoute(path,method)):new JSONObject(text);
        if(path.equals("sources")&&method.equals("GET")&&completeRead(result)){
            synchronized(Hub.class){
                if(session.equals(generation()))prefs.edit().putBoolean("accountCatalog",
                        !result.optString("account_group_version").isEmpty()).apply();
            }
        }
        if(!reply.remote)return result;
        // 普通远程阅读响应不能授予编辑权限。
        if(!reply.personal&&path.equals("sources"))result.remove("manage");
        return result;
    }
    void exportData(String session,String password,OutputStream output) throws Exception {
        final String path="self/profile/export";
        JSONObject body=new JSONObject().put("password",password);
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        String expected=null;
        int size=0,written=0;
        for(int part=0;part<64;part++){
            if(!session.equals(generation()))throw new IOException();
            JSONObject data=call(path,"POST",body,session);
            int total=data.getInt("size");
            if(part==0){expected=data.getString("sha256");size=total;}
            if(total!=size||size<1||size>48*1024*1024||!expected.equals(data.getString("sha256")))
                throw new IOException();
            byte[] bytes=Base64.decode(data.getString("chunk"),Base64.NO_WRAP);
            if(bytes.length==0||written+bytes.length>size||!session.equals(generation()))throw new IOException();
            output.write(bytes);hash.update(bytes);written+=bytes.length;
            String cursor=data.getString("cursor");
            if(cursor.isEmpty()){
                StringBuilder actual=new StringBuilder();
                for(byte value:hash.digest())actual.append(String.format(java.util.Locale.ROOT,"%02x",value&255));
                if(written!=size||!expected.contentEquals(actual)||!session.equals(generation()))throw new IOException();
                output.flush();return;
            }
            body=new JSONObject().put("cursor",cursor);
        }
        throw new IOException();
    }

    byte[] picture(String path,String session) throws Exception {
        if(!path.matches("items/[0-9a-f]{32}/images/[0-9]+/[0-9]+")||session.isEmpty())throw new IOException();
        return receive(server(),prefs.getString("certificate",""),path,"GET",null,session).bytes;
    }

    private static final class Reply {
        final byte[] bytes;
        final boolean remote,personal;
        final int route;
        Reply(byte[] bytes,int route,boolean personal){
            this.bytes=bytes;this.route=route;this.remote=route!=RoutePolicy.LAN;this.personal=personal;
        }
    }

    private Reply receive(String target,String imported,String path,String method,JSONObject data,String session) throws Exception {
        return receive(target,imported,path,method,data,session,null);
    }
    private Reply receive(String target,String imported,String path,String method,JSONObject data,String session,Integer probe) throws Exception {
        return receive(target,imported,path,method,data,session,probe,null);
    }
    private Reply receive(String target,String imported,String path,String method,JSONObject data,String session,
                          Integer probe,JSONObject candidate) throws Exception {
        return receive(target,imported,path,method,data,session,probe,candidate,false);
    }
    // 仅供 endSession 消费已验证线路的成功标志，不向新会话返回旧响应或更新其选路。
    private Reply receipt(byte[] bytes,int route) throws Exception {
        if(!Boolean.TRUE.equals(new JSONObject(new String(bytes,StandardCharsets.UTF_8)).opt("ok")))
            throw new Problem(0,"服务器未确认操作，请重新登录后核对");
        return new Reply(new byte[0],route,false);
    }
    private Reply receive(String target,String imported,String path,String method,JSONObject data,String session,
                          Integer probe,JSONObject candidate,boolean ending) throws Exception {
        if(jobSession.get()!=null&&!session.equals(jobSession.get()))throw new IOException();
        if(path.equals("pair")||path.equals("login")||path.equals("register"))throw new IOException();
        boolean checking=candidate!=null;
        boolean logout=path.equals("session")&&method.equals("DELETE");
        if(ending&&!logout&&!(path.equals("self/profile/close")&&method.equals("POST")))throw new IOException();
        if(logout&&data!=null)throw new IOException();
        boolean personal=RoutePolicy.personal(path,method);
        boolean accountRoute=RoutePolicy.accountRoute(path,method);
        if(checking&&(!path.equals("session")||!method.equals("GET")))throw new IOException();
        RoutePolicy savedRoutes=checking&&candidate.has("routes")?routes(candidate.getJSONObject("routes")):null;
        boolean publicSite=checking?savedRoutes!=null&&candidate.getJSONObject("routes").optBoolean("public_only"):publicOnly();
        String iv=checking?candidate.getString("savedId"):binding();
        int last=RoutePolicy.LAN;
        if(checking){
            if(savedRoutes!=null)last=savedRoutes.backup.isEmpty()?RoutePolicy.DIRECT:RoutePolicy.BACKUP;
        }else if(!iv.isEmpty()&&routesEnabled()&&(RoutePolicy.canSwitch(path,method)||personal||accountRoute))
            last=prefs.getBoolean("routeBackup",false)?RoutePolicy.BACKUP:RoutePolicy.DIRECT;
        long handle=last==RoutePolicy.LAN?0:network();
        int first=last==RoutePolicy.LAN?RoutePolicy.LAN:recent.first(iv,handle,android.os.SystemClock.elapsedRealtime());
        boolean switching=last!=RoutePolicy.LAN;
        int mode=checking?candidate.optInt("preferredRoute",AUTO):probe==null?preference():probe;
        int login=checking?candidate.optInt("loginRoute",RoutePolicy.LAN):loginRoute();
        if(switching||probe!=null){
            if(mode<AUTO||mode>last)throw new Problem(0,"该线路未配置，请重新登录或更新连接配置");
            if(mode!=AUTO)first=last=mode;
            else first=RoutePolicy.automatic(login,probe==null?first:RoutePolicy.LAN,last,
                    last!=RoutePolicy.LAN&&login==RoutePolicy.LAN&&publicNetwork(target));
        }else if(!iv.isEmpty()&&login!=RoutePolicy.LAN&&mode!=RoutePolicy.LAN){
            // 仅限内网的接口不得隐式绕回未选中的家庭地址。
            throw new Problem(403,"当前连接不支持此操作，请检查账号授权和站点配置",true);
        }
        if(publicSite){
            if(last<RoutePolicy.DIRECT)throw new Problem(403,"此站点不提供该操作",true);
            first=last=RoutePolicy.DIRECT;
        }
        byte[] payload=data==null?null:data.toString().getBytes(StandardCharsets.UTF_8);
        return RoutePolicy.selected(first,last,mode==AUTO,attempt->{
            boolean remote=attempt.route!=RoutePolicy.LAN;
            HttpURLConnection conn=null;
            try{
                boolean signed=false,manage=false,accountRequest=false;
                String endpoint=target,credential="";
                if(remote){
                    if(path.startsWith("items?")||path.equals("sources")||path.equals("session")&&!checking)allowLocalList(session,false);
                    RoutePolicy policy=checking?savedRoutes:decryptRoutes(target,session,iv);
                    // 注销只撤销当前线路凭据所属设备。旧式 Bearer 线路不发送此类请求。
                    accountRequest=policy.accountRequest(path,method)||
                            (policy.accountRead&&prefs.getBoolean("accountCatalog",false)&&RoutePolicy.catalogWrite(path,method));
                    manage=accountRequest||personal&&(logout?policy.signed:policy.manage);
                    if(!accountRequest&&path.startsWith("items?")&&path.contains("&group="))
                        throw new Problem(403,"请登录阅读账号后阅读此分组",true);
                    if(!accountRequest&&path.startsWith("reports/"))
                        throw new Problem(403,"当前设备没有完整阅读权限，请用阅读账号登录",true);
                    if(!manage&&path.startsWith("self/"))
                        throw new Problem(403,"请使用阅读账号登录并核对设备权限",true);
                    if(!manage&&!RoutePolicy.allowed(path,method))
                        throw new Problem(403,"当前设备只有阅读权限，请使用有管理权限的账号登录");
                    signed=policy.signed;
                    boolean direct=attempt.route==RoutePolicy.DIRECT;
                    endpoint=direct?policy.direct:policy.backup;
                    credential=direct?policy.directToken:policy.backupToken;
                }else credential=checking?candidate.getString("token"):token();
                if(!checking)checkSession(target,imported,session,remote?iv:null);
                else if(!session.equals(generation())||!saved.current(candidate))throw new IOException();
                URL url=new URL(endpoint+"/api/v1/"+path);
                if(!publicSite&&attempt.route==RoutePolicy.DIRECT){
                    RoutePolicy.requireDirect(InetAddress.getAllByName(url.getHost()));
                    if(!checking)checkSession(target,imported,session,iv);
                }
                if(manage){
                    // 仅在密文里使用 account/ 前缀。拒绝时不重试普通阅读接口。
                    String inner=accountRequest?"account/"+path:path;
                    byte[] bytes=PublicLogin.manage(ctx,endpoint,imported,credential,inner,method,data,attempt,publicSite);
                    if(ending)return receipt(bytes,attempt.route);
                    checkSession(target,imported,session,iv);
                    recent.remember(attempt.route,iv,handle,android.os.SystemClock.elapsedRealtime());
                    return new Reply(bytes,attempt.route,true);
                }
                if(!remote&&privateHttp(target)){
                    if(!imported.isEmpty()||switching)throw new IOException();
                    checkLan(target,checking?candidate.optString("lanSite"):prefs.getString("lanSite",""));
                    if(!checking)checkSession(target,imported,session,null);
                    else if(!session.equals(generation())||!saved.current(candidate))throw new IOException();
                    conn=lanHttp(target,path);
                }else{
                    HttpsURLConnection secure=(HttpsURLConnection)(remote?url.openConnection(Proxy.NO_PROXY):url.openConnection());
                    conn=secure;
                    if(!publicSite&&attempt.route==RoutePolicy.DIRECT)
                        secure.setSSLSocketFactory(new RouteSocketFactory(secure.getSSLSocketFactory()));
                    if(!remote&&(DEFAULT.equals(target)||!imported.isEmpty()))secure.setSSLSocketFactory(factory(imported));
                }
                if(path.equals("mobile-config")){
                    conn.setRequestProperty("X-Shiye-Mobile","1");
                    conn.setRequestProperty("X-Shiye-Roam","1");
                }
                if(signed){
                    String stamp=System.currentTimeMillis()/1000+"."+java.util.UUID.randomUUID().toString().replace("-","");
                    conn.setRequestProperty("Authorization",RoutePolicy.proof(credential,stamp,endpoint,method,path,
                            payload==null?new byte[0]:payload));
                }else if(!credential.isEmpty())conn.setRequestProperty("Authorization","Bearer "+credential);
                byte[] bytes=exchange(conn,path,method,payload,session,attempt,switching,target,imported,iv,checking);
                if(ending)return receipt(bytes,attempt.route);
                if(!checking)checkSession(target,imported,session,remote?iv:null);
                if(!checking&&!remote&&path.startsWith("items?"))allowLocalList(session,true);
                if(!checking&&switching)recent.remember(attempt.route,iv,handle,android.os.SystemClock.elapsedRealtime());
                return new Reply(bytes,attempt.route,false);
            }catch(Exception failed){
                if(!checking&&failed instanceof Problem p&&p.denied()&&
                        (path.equals("sources")||path.startsWith("items?")))allowLocalList(session,false);
                if(remote){
                    recent.invalidate(iv,handle);
                    if(failed instanceof Problem p&&!p.remote)throw p.asRemote();
                }
                throw failed;
            }finally{if(conn!=null)conn.disconnect();}
        });
    }

    private void checkSession(String target,String imported,String session,String iv) throws IOException {
        if(session.isEmpty()||!session.equals(generation())||!target.equals(server())
                ||!imported.equals(prefs.getString("certificate",""))
                ||iv!=null&&(!iv.equals(binding())||!routesEnabled()))throw new IOException();
    }

    private byte[] exchange(HttpURLConnection conn,String path,String method,byte[] payload,String session,
                            RoutePolicy.Attempt attempt,boolean switching,String target,String imported,String iv,boolean checking) throws Exception {
        boolean config=path.equals("mobile-config"),remote=attempt.route!=RoutePolicy.LAN;
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(config?1200:switching?(remote?3200:1400):4500);
        boolean mutation=payload!=null&&(path.equals("sources")||path.equals("sources/resolve")||path.equals("discover")||path.endsWith("/edit"));
        conn.setReadTimeout(path.equals("self/profile/export")?35000:config?1800:path.contains("/images/")?15000:mutation?30000:6500);
        conn.setRequestMethod(method);
        if(payload!=null){
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type","application/json");
            conn.setFixedLengthStreamingMode(payload.length);
            conn.connect();
            checkSession(target,imported,session,remote?iv:null);
            // 一旦有机会写入正文，就不能在其他入口重放请求。
            attempt.sent=true;
            try(OutputStream out=conn.getOutputStream()){out.write(payload);}
        }
        if("DELETE".equals(method)){
            conn.connect();
            attempt.sent=true;
        }
        int status=conn.getResponseCode();
        if(status<200 || status>=300){
            if(config&&status!=401)throw new Problem(status,"无法获取线路配置，请核对站点设置或重新登录");
            if(remote&&(status==401||status==403||status==404||status==410||status==412))
                throw new Problem(status,switch(status){
                    case 401 -> "当前线路授权无效或已过期，请重新登录或在内网更新配置";
                    case 403 -> "此入口拒绝访问（403），请核对权限或代理配置";
                    case 404,410 -> "当前线路找不到此内容";
                    default -> "内容已变化，请重新读取";
                },true);
            Problem specific=specificProblem(status,conn);
            if(specific!=null)throw specific;
            if(status==401&&!checking){
                synchronized(Hub.class){if(session.equals(generation()))forget();}
            }
            throw new Problem(status, switch(status){
                case 401 -> "设备授权已失效，请重新登录";
                case 404 -> path.startsWith("source")?"找不到此来源或服务器尚未升级":"这篇内容已撤回";
                case 409 -> path.startsWith("source-groups/")?"分组同名或已达到 100 组上限":"订阅重复或已达上限，请检查来源和分组";
                case 412 -> "其他设备已修改，请重新打开订阅源再试";
                case 429 -> path.startsWith("source")?"操作过于频繁或超出配额，请在「连接」查看用量":"请稍后重试，或在「连接」查看配额";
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
        if(e instanceof RoutePolicy.DirectDns)return "直连域名未解析为纯公网 IPv6 地址，请检查当前网络的 DNS 或代理设置。";
        if(e instanceof UnknownHostException)return "无法解析域名，请检查地址和网络";
        if(e instanceof SocketTimeoutException)return "连接超时，请检查服务器地址和网络";
        if(e instanceof ConnectException)return "无法连接服务器，请检查地址、端口和网络";
        return e instanceof Problem ? e.getMessage() : "连接失败，请检查服务器地址和网络";
    }
    JSONObject cached(String k){
        try{return LocalCache.visiblePage(k,new JSONObject(prefs.getString(k,"{}")));}catch(Exception e){return new JSONObject();}
    }
    void save(String k,JSONObject obj){
        if(remoteResult(obj)&&(k.startsWith("items?")||k.equals("sources")))return;
        prefs.edit().putString(k,obj.toString()).putLong(k+".at",System.currentTimeMillis()).apply();
    }
}
