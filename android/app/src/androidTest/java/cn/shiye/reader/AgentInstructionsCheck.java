package cn.shiye.reader;

import org.json.JSONException;
import org.json.JSONObject;

/** 只用合成授权，检查复制给助手的站点、配置与工具包说明。 */
final class AgentInstructionsCheck {
    private static final String HASH="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static JSONObject sample(String origin,boolean remote) throws JSONException {
        boolean plain=origin.startsWith("http://");
        JSONObject connection=new JSONObject().put("format","shiye-1").put("origin",origin)
                .put("certificate",plain?"":"QUJD").put("sha256",plain?"":HASH)
                .put("remote_backup","https://ignored.invalid");
        if(remote)connection.put("remote_origin",origin);
        return new JSONObject().put("connection",connection).put("name","ignored-title")
                .put("delivery_mode",remote?"remote":"lan").put("kit_sha256",HASH)
                .put("endpoint",origin+"/inbox/v1/submit").put("id",HASH.substring(0,32))
                .put("agent","robot").put("task","sample").put("key",HASH);
    }
    private static void reject(JSONObject row) throws Exception {
        try{AgentPage.instructions(row);throw new AssertionError("unsafe Agent configuration");}
        catch(JSONException expected){}
    }
    static void verify() throws Exception {
        String cloud="https://hub.example.org",lan="https://192.168.1.2:18443";
        for(String origin:new String[]{cloud,cloud+":1234",lan,"http://10.0.0.2:18443"}){
            boolean remote=origin.startsWith(cloud);
            String text=AgentPage.instructions(sample(origin,remote));
            if(!text.contains(origin+"/api/v1/agent-kit.zip")||!text.contains("SHA-256 为 "+HASH)||
                    !text.contains("README.md")||!text.contains("sample.json")||
                    text.contains("--remote")!=remote||text.contains("ignored")||text.contains("github.com")||
                    text.contains("明文 HTTP")!=origin.startsWith("http://"))throw new AssertionError("wrong delivery kit");
        }
        JSONObject old=sample(lan,false);
        old.remove("delivery_mode");old.remove("kit_sha256");
        old.getJSONObject("connection").remove("remote_backup");
        String text=AgentPage.instructions(old);
        if(text.contains("agent-kit.zip")||text.contains("github.com")||!text.contains("grant.json"))
            throw new AssertionError("legacy kit");
        reject(sample(cloud,true).put("kit_sha256","wrong"));
        reject(sample(cloud,true).put("endpoint",lan+"/inbox/v1/submit"));
        reject(sample(cloud,true).put("agent","a\nunsafe"));
        reject(sample(cloud,true).put("delivery_mode","unavailable"));
        reject(sample("http://hub.example.org",true));
        reject(sample("https://example.org@hub.example.org",true));
        reject(sample("https://hub.example.org/other",true));
        reject(sample("http://203.0.113.3:8080",false));
    }
}
