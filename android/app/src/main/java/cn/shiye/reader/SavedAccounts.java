package cn.shiye.reader;

import android.content.SharedPreferences;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

/** 只保存非当前账号。密文绑定账号和服务器，列表不保留明文凭据。 */
final class SavedAccounts {
    private static final String KEY="savedAccounts";
    private final Hub hub;
    SavedAccounts(Hub hub){this.hub=hub;}

    private String slot(JSONObject profile) throws Exception {
        String server=profile.getString("origin"),user=profile.getString("account");
        String cert=hub.identityCert(server,profile.getString("certificate"));
        String origin=server.toLowerCase(Locale.ROOT).replaceFirst(":443$","");
        byte[] digest=MessageDigest.getInstance("SHA-256").digest((origin+"\n"+cert+"\n"+user).getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(digest,Base64.NO_WRAP);
    }
    private static byte[] context(String id){
        return ("shiye.saved.v1\n"+id).getBytes(StandardCharsets.UTF_8);
    }
    private String encoded(String id,JSONObject profile) throws Exception {
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,hub.key());
        cipher.updateAAD(context(id));
        return Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+"."+
                Base64.encodeToString(cipher.doFinal(profile.toString().getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
    }
    private JSONObject decode(String id,String entry) throws Exception {
        int split=entry.indexOf('.');
        if(split<0)throw new IOException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,hub.key(),new GCMParameterSpec(128,Base64.decode(entry.substring(0,split),0)));
        cipher.updateAAD(context(id));
        byte[] data=cipher.doFinal(Base64.decode(entry.substring(split+1),0));
        return new JSONObject(new String(data,StandardCharsets.UTF_8));
    }
    JSONObject choices() throws JSONException {
        JSONArray rows=new JSONArray();
        JSONObject accounts=hub.cached(KEY);
        for(Iterator<String> it=accounts.keys();it.hasNext();){
            String id=it.next();
            JSONObject row=new JSONObject().put("id",id);
            try{
                JSONObject profile=decode(id,accounts.getString(id));
                String server=profile.getString("origin");
                int route=profile.optInt("loginRoute",RoutePolicy.LAN);
                if(route!=RoutePolicy.LAN&&profile.has("routes")){
                    String remote=profile.getJSONObject("routes").optString(route==RoutePolicy.DIRECT?"direct":"backup","");
                    if(!remote.isEmpty())server=remote;
                }
                row.put("name",profile.getString("account")).put("server",server)
                        .put("last",profile.optLong("last",0));
            }catch(Exception invalid){row.put("invalid",true);}
            rows.put(row);
        }
        return new JSONObject().put("rows",rows);
    }
    boolean any(){return hub.cached(KEY).length()>0;}
    JSONObject open(String id) throws Exception {
        String entry=hub.cached(KEY).getString(id);
        return decode(id,entry).put("savedId",id).put("savedEntry",entry);
    }
    boolean current(JSONObject profile) throws JSONException {
        return profile.getString("savedEntry").equals(hub.cached(KEY).optString(profile.getString("savedId")));
    }
    void removeDevice(String credential){
        JSONObject snapshot=hub.cached(KEY);
        for(Iterator<String> it=snapshot.keys();it.hasNext();){
            String id=it.next(),entry=snapshot.optString(id);
            try{
                if(credential.equals(decode(id,entry).getString("token")))remove(id,entry);
            }catch(Exception invalid){ /* 无法确认归属时保留原记录。 */ }
        }
    }
    void remove(String id,String expected){
        synchronized(Hub.class){
            JSONObject accounts=hub.cached(KEY);
            if(expected!=null&&!expected.equals(accounts.optString(id)))return;
            accounts.remove(id);
            hub.prefs.edit().putString(KEY,accounts.toString()).apply();
        }
    }
    void preserve(SharedPreferences.Editor editor){
        editor.putString(KEY,hub.prefs.getString(KEY,"{}"));
    }
    // 密钥库工作在后台完成。仅在确认切换时合并，避免覆盖另一窗口刚刚忘记的账号。
    void stage(JSONObject pending,JSONObject outgoing) throws Exception {
        String id=slot(pending);
        pending.put("slot",id);
        String old=outgoing==null?"":slot(outgoing);
        JSONObject candidate=null;
        if(id.equals(old))candidate=outgoing;
        else if(hub.cached(KEY).has(id)){
            try{
                candidate=open(id);
                pending.put("layoutEntry",candidate.getString("savedEntry"));
            }catch(Exception invalid){ /* 失效的旧记录不能阻止重新登录。 */ }
        }
        boolean trusted=candidate!=null&&(!Hub.privateHttp(pending.getString("origin"))||
                !pending.optString("lanSite").isEmpty()&&pending.optString("lanSite").equals(candidate.optString("lanSite")));
        JSONObject layout=trusted?candidate.optJSONObject(ReadingSections.DRAFT):null;
        if(layout==null&&outgoing!=null&&pending.getString("account").equals(outgoing.getString("account"))){
            JSONObject active=outgoing.optJSONObject(ReadingSections.DRAFT);
            if(active!=null)layout=ReadingSections.draft(active,true);
        }
        if(layout!=null)pending.put(ReadingSections.DRAFT,layout);
        if(outgoing==null)return;
        outgoing.put("last",System.currentTimeMillis()/1000L);
        if(!old.equals(id))pending.put("oldSlot",old).put("oldEntry",encoded(old,outgoing));
    }
    void apply(SharedPreferences.Editor editor,JSONObject pending) throws Exception {
        JSONObject accounts=hub.cached(KEY);
        if(pending.has("savedId")){
            String id=pending.getString("savedId");
            if(!pending.getString("savedEntry").equals(accounts.optString(id)))throw new IOException();
            accounts.remove(id);
        }
        JSONObject layout=pending.optJSONObject(ReadingSections.DRAFT);
        if(layout!=null&&pending.optBoolean("remember")&&
                (pending.has("savedId")||!pending.has("layoutEntry")||
                 pending.optString("layoutEntry").equals(accounts.optString(pending.getString("slot")))))
            editor.putString(ReadingSections.DRAFT,layout.toString());
        accounts.remove(pending.getString("slot"));
        if(pending.has("oldSlot"))accounts.put(pending.getString("oldSlot"),pending.getString("oldEntry"));
        editor.putString(KEY,accounts.toString());
    }
}
