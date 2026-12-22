package cn.shiye.reader;

import android.os.SystemClock;
import org.json.*;

/** 仅在同一个前台 Activity 的阅读和收藏之间使用。独立于持久离线缓存。 */
final class TabPages {
    private static final long TTL=12000;
    private final Entry[] pages=new Entry[2];

    static final class Entry {
        final String session,binding,route;
        final long network,created;
        final int preference;
        final boolean remote;
        final JSONObject data;
        Entry(Hub hub,String route,long network,boolean remote,JSONObject result)throws JSONException{
            session=hub.generation();binding=hub.routeBinding();preference=hub.preference();
            this.route=route;this.network=network;this.remote=remote;
            created=SystemClock.elapsedRealtime();
            // 翻页时 Main 会把整份列表写回 result，这里只保留首次返回的一页。
            data=new JSONObject().put("items",result.getJSONArray("items")).put("next",result.opt("next"));
            if("items?filter=hot".equals(route))data.put("boards",result.optJSONArray("boards"));
        }
        boolean valid(Hub hub,String wanted){
            return route.equals(wanted)&&SystemClock.elapsedRealtime()-created<TTL&&
                    network!=0&&network==hub.network()&&session.equals(hub.generation())&&
                    binding.equals(hub.routeBinding())&&preference==hub.preference()&&
                    remote==hub.remoteActive()&&(remote?hub.routesEnabled():hub.canReadLocalList());
        }
    }

    void save(Hub hub,int tab,String route,long network,boolean remote,JSONObject result)throws JSONException{
        if(tab<0||tab>1||!hub.paired()||hub.generation().isEmpty()||!Hub.completeRead(result)||
                !route.matches("items[?]filter=(following|unread|video|hot|knowledge|all|starred)"))return;
        pages[tab]=new Entry(hub,route,network,remote,result);
    }
    Entry lookup(Hub hub,int tab,String route){
        if(tab<0||tab>1)return null;
        Entry page=pages[tab];
        if(page!=null&&!page.valid(hub,route))drop(tab);
        return pages[tab];
    }
    void drop(int tab){if(tab>=0&&tab<pages.length)pages[tab]=null;}
    void clear(){pages[0]=pages[1]=null;}
    void reconcile(JSONObject states){
        for(Entry page:pages){
            if(page==null)continue;
            JSONArray rows=page.data.optJSONArray("items");
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);
                if(row==null)continue;
                String id=row.optString("id");
                if(!states.has(id))continue;
                JSONObject state=states.optJSONObject(id);
                if(state==null||LocalCache.stale(row,states)||
                        state.optBoolean("read",row.optBoolean("read"))!=row.optBoolean("read")||
                        state.optBoolean("starred",row.optBoolean("starred"))!=row.optBoolean("starred")){
                    clear();return;
                }
            }
        }
    }
}
