package cn.shiye.reader;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.os.Build;
import android.widget.RemoteViews;
import java.text.Collator;
import java.util.*;
import org.json.JSONObject;

/** 在原桌面组件内部切换列表。整个过程不创建窗口或任务。 */
final class ShelfPicker {
    static final String OPEN="cn.shiye.reader.PICK",CLOSE="cn.shiye.reader.CLOSE",CHOOSE="cn.shiye.reader.CHOOSE";
    static boolean bound(Hub h,int id){
        for(int i:AppWidgetManager.getInstance(h.ctx).getAppWidgetIds(new ComponentName(h.ctx,Shelf.class)))
            if(i==id)return true;
        return false;
    }
    static boolean showing(Hub h,int id){
        long age=System.currentTimeMillis()-h.prefs.getLong("picker."+id,0);
        return h.paired()&&age>=0&&age<300000;
    }
    static List<String> keys(JSONObject names){
        List<String> groups=new ArrayList<>();
        names.keys().forEachRemaining(groups::add);
        Collator order=Collator.getInstance(Locale.CHINA);
        groups.sort((a,b)->order.compare(names.optString(a),names.optString(b)));
        groups.add(0,"latest");groups.add(0,"picks");
        return groups;
    }
    static RemoteViews row(Hub h,int id,String key,JSONObject names,String session){
        RemoteViews item=new RemoteViews(h.ctx.getPackageName(),R.layout.shelf_choice);
        boolean checked=key.equals(h.prefs.getString("mode."+id,"picks"));
        String label=Shelf.group(key)?names.optString(key):Shelf.label(key,new JSONObject());
        item.setTextViewText(R.id.choice_name,label);
        item.setTextViewText(R.id.choice_tag,Shelf.group(key)?"分组":"");
        item.setTextColor(R.id.choice_name,checked?0xff006855:0xff172f3b);
        item.setTextViewText(R.id.choice_state,checked?"✓":"");
        item.setContentDescription(R.id.choice_row,(checked?"当前已选，":"")+label);
        item.setOnClickFillInIntent(R.id.choice_row,new Intent().putExtra("key",key).putExtra("rowSession",session));
        return item;
    }
    static void show(Hub h,int id){
        synchronized(Shelf.class){
            if(!showing(h,id)||!bound(h,id))return;
            Context c=h.ctx;
            RemoteViews panel=new RemoteViews(c.getPackageName(),R.layout.shelf_picker);
            panel.setOnClickPendingIntent(R.id.cancel_choice,Shelf.control(c,CLOSE,id));
            int flags=PendingIntent.FLAG_UPDATE_CURRENT;
            if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
            Intent pick=new Intent(c,Shelf.class).setAction(CHOOSE).putExtra("widget",id)
                .setData(Shelf.widgetUri(c,"pick",Integer.toString(id)));
            panel.setPendingIntentTemplate(R.id.choices,PendingIntent.getBroadcast(c,id,pick,flags));
            if(Build.VERSION.SDK_INT>=31){
                String session=h.sessionTag();
                JSONObject names=h.cached("groupNames");
                RemoteViews.RemoteCollectionItems.Builder items=new RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(1);
                int i=0;
                for(String key:keys(names))items.addItem(i++,row(h,id,key,names,session));
                panel.setRemoteAdapter(R.id.choices,items.build());
            }else panel.setRemoteAdapter(R.id.choices,new Intent(c,BriefService.class)
                .setData(Shelf.widgetUri(c,"picker",Integer.toString(id))));
            AppWidgetManager mgr=AppWidgetManager.getInstance(c);
            mgr.updateAppWidget(id,panel);
            if(Build.VERSION.SDK_INT<31)mgr.notifyAppWidgetViewDataChanged(id,R.id.choices);
        }
    }
}
