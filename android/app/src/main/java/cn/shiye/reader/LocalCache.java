package cn.shiye.reader;

import android.content.SharedPreferences;
import java.util.*;
import org.json.*;

/** 只用服务器确认过的状态修正本机副本。校验不重置快照下载时间。 */
final class LocalCache {
    private LocalCache(){}

    static JSONObject page(Hub hub,String route) throws JSONException {
        JSONObject snapshot=hub.cached(route);
        if(!route.equals("items?filter=starred"))return snapshot;
        // 更新后的条目可能先出现在其他栏目。离线时按最新修订重建本机可用的收藏。
        Map<String,JSONObject> rows=new LinkedHashMap<>();
        for(String key:hub.prefs.getAll().keySet()){
            if(!content(key)||key.startsWith("shelf."))continue;
            JSONObject cached=hub.cached(key);
            JSONArray list=key.startsWith("article.")?new JSONArray().put(cached):cached.optJSONArray("items");
            if(list==null)continue;
            for(int n=0;n<list.length();n++){
                JSONObject item=list.optJSONObject(n);
                if(item==null||!item.has("id"))continue;
                String id=item.getString("id");
                JSONObject old=rows.get(id);
                if(old==null||old.optInt("revision")<item.optInt("revision"))rows.put(id,item);
            }
        }
        List<JSONObject> available=new ArrayList<>(rows.values());
        available.removeIf(row->!row.optBoolean("starred"));
        available.sort((a,b)->Long.compare(b.optLong("published"),a.optLong("published")));
        return snapshot.put("items",new JSONArray(available)).put("next",JSONObject.NULL);
    }

    static void observe(Hub hub,String session,JSONObject data) throws JSONException {
        JSONArray items=data.has("id")?new JSONArray().put(data):data.optJSONArray("items");
        if(items==null)return;
        JSONObject states=new JSONObject();
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item!=null&&item.has("revision"))states.put(item.getString("id"),item);
        }
        apply(hub,session,states);
    }

    private static boolean content(String key){
        return !key.endsWith(".at") && (key.startsWith("items?")||key.startsWith("article.")||
                key.startsWith("shelf."));
    }

    private static Set<String> ids(Hub hub){
        LinkedHashSet<String> keys=new LinkedHashSet<>();
        for(String key:hub.prefs.getAll().keySet()){
            if(!content(key))continue;
            if(key.startsWith("article."))keys.add(key.substring(8));
            else{
                JSONArray rows=hub.cached(key).optJSONArray("items");
                if(rows!=null)for(int i=0;i<rows.length();i++){
                    JSONObject row=rows.optJSONObject(i);
                    if(row!=null)keys.add(row.optString("id"));
                }
            }
        }
        keys.removeIf(id->!id.matches("[a-f0-9]{32}"));
        return keys;
    }

    static JSONObject verify(Hub hub,String session,Set<String> visible) throws Exception {
        if(hub.remoteActive())return new JSONObject();
        Set<String> all=ids(hub);
        all.addAll(visible);
        List<String> keys=new ArrayList<>(all);
        JSONObject changes=new JSONObject();
        for(int offset=0;offset<keys.size();offset+=200){
            if(session.isEmpty()||!session.equals(hub.generation()))return new JSONObject();
            List<String> chunk=keys.subList(offset,Math.min(offset+200,keys.size()));
            JSONObject states=hub.call("cache/check","POST",new JSONObject().put("ids",new JSONArray(chunk)))
                    .getJSONObject("states");
            for(String id:chunk){
                if(!states.has(id))continue;
                if(states.isNull(id))changes.put(id,JSONObject.NULL);
                else{
                    JSONObject state=states.getJSONObject(id);
                    if(state.optInt("revision")>0 && state.opt("starred") instanceof Boolean &&
                            state.opt("read") instanceof Boolean)changes.put(id,state);
                }
            }
        }
        apply(hub,session,changes);
        return changes;
    }

    static boolean stale(JSONObject row,JSONObject states){
        String id=row.optString("id");
        if(!states.has(id))return false;
        JSONObject state=states.optJSONObject(id);
        return state==null || (state.has("revision") && row.has("revision") &&
                row.optInt("revision")!=state.optInt("revision"));
    }

    // 旧 Hub 和升级前离线快照可能仍有热榜。只处理未读页，保留游标和其他栏目。
    static JSONObject visiblePage(String route,JSONObject page){
        if(route.equals("items?filter=unread")||route.startsWith("items?filter=unread&")){
            JSONArray rows=page.optJSONArray("items");
            if(rows!=null)for(int i=rows.length()-1;i>=0;i--){
                JSONObject item=rows.optJSONObject(i);
                if(item!=null&&"hot".equals(item.optString("category")))rows.remove(i);
            }
        }
        return page;
    }

    static boolean excluded(JSONObject row,String filter){
        return ("starred".equals(filter)&&!row.optBoolean("starred")) ||
                ("unread".equals(filter)&&(row.optBoolean("read")||"hot".equals(row.optString("category"))));
    }

    static boolean update(JSONObject row,JSONObject states) throws JSONException {
        JSONObject values=states.optJSONObject(row.optString("id"));
        if(values==null)return false;
        boolean changed=false;
        for(String field:new String[]{"read","starred"}){
            if(row.has(field)&&values.has(field)&&row.optBoolean(field)!=values.getBoolean(field)){
                row.put(field,values.getBoolean(field));changed=true;
            }
        }
        return changed;
    }

    static void apply(Hub hub,String session,JSONObject states) throws JSONException {
        if(states.length()==0||session.isEmpty())return;
        SharedPreferences.Editor editor=hub.prefs.edit();
        for(Iterator<String> it=states.keys();it.hasNext();){
            String id=it.next(),mark=ReadingPosition.key(id);
            JSONObject row=states.optJSONObject(id);
            if(row==null||row.has("revision")&&hub.prefs.getLong(mark,0)>>>32!=row.optInt("revision"))
                editor.remove(mark);
        }
        for(String key:hub.prefs.getAll().keySet()){
            if(!content(key)||key.startsWith("shelf."))continue;
            JSONObject data=hub.cached(key);
            if(key.startsWith("article.")){
                if(stale(data,states))editor.remove(key).remove(key+".at").remove(ReadingPosition.key(key.substring(8)));
                else if(update(data,states))editor.putString(key,data.toString());
                continue;
            }
            JSONArray rows=data.optJSONArray("items");
            if(rows==null)continue;
            boolean changed=false;
            String filter=key.startsWith("items?filter=unread")?"unread":
                key.startsWith("items?filter=starred")?"starred":"";
            for(int i=rows.length()-1;i>=0;i--){
                JSONObject row=rows.optJSONObject(i);
                if(row==null||!states.has(row.optString("id")))continue;
                changed|=update(row,states);
                if(stale(row,states)||excluded(row,filter)){rows.remove(i);changed=true;}
            }
            if(changed)editor.putString(key,data.toString());
        }
        synchronized(Hub.class){
            if(!session.equals(hub.generation()))return;
            editor.apply();
        }
        Shelf.reconcile(hub,session,states);
    }
}
