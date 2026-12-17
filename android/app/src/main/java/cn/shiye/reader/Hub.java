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
    static final String DEFAULT = BuildConfig.SHIYE_ORIGIN;
    String server(){return prefs.getString("origin",DEFAULT);}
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
    void forget(){
        // 旧版 Android 对 clear() 不发送逐键通知，显式写入退出标志。
        synchronized(Hub.class){prefs.edit().clear().putBoolean("signedOut",true).apply();}
        ArticlePicture.clear(this);
        Shelf.refresh(ctx);
    }

    void pair(String address,String code,String imported) throws Exception {
        String target=origin(address);
        String token=request(target,imported,"pair","POST",new JSONObject().put("code",code)).getString("token");
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key());
        synchronized(Hub.class){
            prefs.edit().clear().putString("origin",target).putString("certificate",imported)
                .putString("iv",Base64.encodeToString(c.getIV(),Base64.NO_WRAP))
                .putString("device",Base64.encodeToString(c.doFinal(token.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP)).apply();
        }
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

    JSONObject get(String path) throws Exception {
        String session=generation();
        JSONObject result=call(path,"GET",null);
        if(path.startsWith("items?")||path.startsWith("items/"))LocalCache.observe(this,session,result);
        return result;
    }

    JSONObject call(String path,String method,JSONObject data) throws Exception {
        String session=generation();
        JSONObject result=request(server(),prefs.getString("certificate",""),path,method,data);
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
    private JSONObject request(String target,String imported,String path,String method,JSONObject data) throws Exception {
        return request(target,imported,path,method,data,generation());
    }
    private JSONObject request(String target,String imported,String path,String method,JSONObject data,String session) throws Exception {
        return new JSONObject(new String(receive(target,imported,path,method,data,session),StandardCharsets.UTF_8));
    }
    byte[] picture(String path,String session) throws Exception {
        if(!path.matches("items/[0-9a-f]{32}/images/[0-9]+/[0-9]+")||session.isEmpty())throw new IOException();
        return receive(server(),prefs.getString("certificate",""),path,"GET",null,session);
    }
    private byte[] receive(String target,String imported,String path,String method,JSONObject data,String session) throws Exception {
        HttpsURLConnection conn=(HttpsURLConnection)new URL(target+"/api/v1/"+path).openConnection();
        try{
            if(DEFAULT.equals(target)||!imported.isEmpty())conn.setSSLSocketFactory(factory(imported));
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(path.contains("/images/")?15000:path.equals("sources")||path.endsWith("/edit")?30000:6500);
            conn.setRequestMethod(method);
            if(!path.equals("pair")){
                String credential=token();
                if(!target.equals(server())||!session.equals(generation())||
                    !imported.equals(prefs.getString("certificate","")))throw new IOException();
                conn.setRequestProperty("Authorization","Bearer "+credential);
            }
            if(data!=null){
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type","application/json");
                try(OutputStream out=conn.getOutputStream()){out.write(data.toString().getBytes(StandardCharsets.UTF_8));}
            }
            int status=conn.getResponseCode();
            if(status<200 || status>=300){
                if(status==401 && !path.equals("pair")){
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
                    if(out.size()+n>4000000)throw new IOException();
                    out.write(buf,0,n);
                }
                return out.toByteArray();
            }
        }finally{conn.disconnect();}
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
        prefs.edit().putString(k,obj.toString()).putLong(k+".at",System.currentTimeMillis()).apply();
    }
}

