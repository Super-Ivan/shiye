package cn.shiye.reader;

import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;
import org.json.JSONArray;
import org.json.JSONObject;

/** Android 8–11 从同一份本地组件快照加载，不在滚动过程中发请求。 */
public final class BriefService extends RemoteViewsService {
    @Override public RemoteViewsFactory onGetViewFactory(Intent intent){
        String session=intent.getData().getQueryParameter("session");
        if("picker".equals(intent.getData().getHost())){
            int id=Integer.parseInt(intent.getData().getLastPathSegment());
            return new RemoteViewsFactory(){
                final Hub hub=new Hub(BriefService.this);
                final java.util.List<RemoteViews> choices=new java.util.ArrayList<>();
                public void onCreate(){onDataSetChanged();}
                public synchronized void onDataSetChanged(){
                    choices.clear();
                    if(!Shelf.current(hub,intent))return;
                    JSONObject names=hub.cached("groupNames");
                    for(String key:ShelfPicker.keys(names))choices.add(ShelfPicker.row(hub,id,key,names,session));
                }
                public synchronized void onDestroy(){choices.clear();}
                public synchronized int getCount(){return hub.paired()&&Shelf.current(hub,intent)?choices.size():0;}
                public synchronized RemoteViews getViewAt(int i){
                    return i>=0&&i<getCount()?choices.get(i):null;
                }
                public RemoteViews getLoadingView(){return null;}
                public int getViewTypeCount(){return 1;}
                public long getItemId(int i){return i;}
                public boolean hasStableIds(){return false;}
            };
        }
        String mode=intent.getData().getLastPathSegment();
        return new RemoteViewsFactory(){
            final Hub hub=new Hub(BriefService.this);
            volatile JSONArray data;
            volatile long epoch;
            public void onCreate(){onDataSetChanged();}
            public void onDataSetChanged(){
                long before=Shelf.privacyEpoch;
                data=hub.paired()&&Shelf.current(hub,intent)?hub.cached("shelf."+mode).optJSONArray("items"):null;
                epoch=before;
            }
            public void onDestroy(){data=null;}
            public int getCount(){
                JSONArray rows=epoch==Shelf.privacyEpoch?data:null;
                return rows==null||!hub.paired()||!Shelf.current(hub,intent)?0:Math.min(rows.length(),Shelf.LIMIT);
            }
            public RemoteViews getViewAt(int i){
                JSONArray rows=epoch==Shelf.privacyEpoch?data:null;
                JSONObject row=rows==null?null:rows.optJSONObject(i);
                return row==null||!hub.paired()||!Shelf.current(hub,intent)?null:Shelf.brief(BriefService.this,row,session);
            }
            public RemoteViews getLoadingView(){return null;}
            public int getViewTypeCount(){return 1;}
            public long getItemId(int i){return i;}
            public boolean hasStableIds(){return false;}
        };
    }
}
