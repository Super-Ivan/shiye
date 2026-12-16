package cn.shiye.reader;

import android.app.PendingIntent;
import android.appwidget.*;
import android.content.*;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import org.json.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

public class Shelf extends AppWidgetProvider {
    static final String RELOAD="cn.shiye.reader.RELOAD", CHANGE="cn.shiye.reader.CHANGE";
    static final int LIMIT=30;
    static final ExecutorService work=Executors.newSingleThreadExecutor();
    private static final Set<Integer> switched=ConcurrentHashMap.newKeySet();

    static boolean group(String mode){return mode.startsWith("g-");}
    static String label(String mode,JSONObject data){
        if(!group(mode))return mode.equals("picks")?"精选":"最新";
        String name=data.optString("group_name","我的分组");
        return name.isEmpty()?"重选分组":name;
    }
    static PendingIntent picker(Context c,int id){
        return control(c,ShelfPicker.OPEN,id);
    }

    static PendingIntent control(Context c,String action,int id){
        Intent i=new Intent(c,Shelf.class).setAction(action).putExtra("widget",id);
        return PendingIntent.getBroadcast(c,id,i,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    static PendingIntent open(Context c,String item,int id){
        Intent i=new Intent(c,Main.class).putExtra("item",item)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c,id,i,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static synchronized void draw(Hub h,int id,String mode,boolean failed,boolean pending){
        if(ShelfPicker.showing(h,id))return;
        if(!mode.equals(h.prefs.getString("mode."+id,"picks")))return;
        boolean paired=h.paired();
        JSONObject data=paired?h.cached("shelf."+mode):new JSONObject();
        AppWidgetManager mgr=AppWidgetManager.getInstance(h.ctx);
        RemoteViews view=views(h.ctx,id,mode,paired,data,failed,pending);
        if(switched.contains(id)){
            resetPosition(view,data);
            if(!pending)switched.remove(id);
        }
        mgr.updateAppWidget(id,view);
        if(android.os.Build.VERSION.SDK_INT<31)mgr.notifyAppWidgetViewDataChanged(id,R.id.briefs);
    }
    static void resetPosition(RemoteViews view,JSONObject data){
        JSONArray rows=data.optJSONArray("items");
        if(rows!=null&&rows.length()>0)view.setScrollPosition(R.id.briefs,0);
    }
    static RemoteViews brief(Context c,JSONObject item){
        RemoteViews row=new RemoteViews(c.getPackageName(),R.layout.brief);
        row.setTextViewText(R.id.brief_meta,item.optString("source_name")+"     "+Main.stamp(item.optLong("published")));
        row.setTextViewText(R.id.brief_title,item.optString("title"));
        row.setOnClickFillInIntent(R.id.brief,new Intent().putExtra("item",item.optString("id")));
        return row;
    }
    static RemoteViews views(Context c,int id,String mode,boolean paired,JSONObject data,boolean failed,boolean pending){
        long time=data.optLong("updated")*1000L;
        String stamp=time>0?new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA).format(new Date(time)):"";
        RemoteViews v=new RemoteViews(c.getPackageName(),R.layout.shelf);
        String name=label(mode,data);
        v.setTextViewText(R.id.mode,name+" ▾");
        v.setContentDescription(R.id.mode,"选择组件内容，当前"+name);
        long fetched=data.optLong("fetched");
        String sync=fetched>0?new SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(new Date(fetched)):"";
        String info=!paired?"待配对":pending?"刷新中…":failed?"离线 · "+stamp:
            fetched>0?"同步 "+sync+(stamp.isEmpty()?"":"\n来源 "+stamp):time>0?"更新于 "+stamp:"";
        v.setTextViewText(R.id.stamp,info);
        v.setContentDescription(R.id.stamp,info);
        v.setOnClickPendingIntent(R.id.home,open(c,"",id*10));
        v.setOnClickPendingIntent(R.id.mode,paired?picker(c,id):open(c,"",id*10));
        v.setOnClickPendingIntent(R.id.reload,control(c,RELOAD,id));
        JSONArray list=paired?data.optJSONArray("items"):null;
        ArrayList<RemoteViews> children=new ArrayList<>();
        for(int n=0;list!=null&&n<Math.min(LIMIT,list.length());n++){
            JSONObject item=list.optJSONObject(n);
            if(item==null)continue;
            children.add(brief(c,item));
        }
        boolean empty=children.isEmpty();
        v.setViewVisibility(R.id.briefs,empty?View.GONE:View.VISIBLE);
        v.setViewVisibility(R.id.empty_shelf,empty?View.VISIBLE:View.GONE);
        v.setTextViewText(R.id.empty_shelf,!paired?"打开拾页，连接你的订阅":pending?"正在获取订阅…":
                failed?"无法更新，点击右上角重试":!group(mode)?"暂无内容，前往订阅":
                data.optString("group_name").isEmpty()?"原分组已删除或合并，点此重选":"本组暂无可展示的简讯，点此切换");
        v.setOnClickPendingIntent(R.id.empty_shelf,paired&&group(mode)?picker(c,id):open(c,"",id*10));
        // 集合点击需要填入每一行的 ID。固定目标 Activity 和动作，避免与标题入口共用 Intent。
        Intent target=new Intent(c,Main.class).setAction("cn.shiye.reader.BRIEF")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags=PendingIntent.FLAG_UPDATE_CURRENT;
        if(android.os.Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
        v.setPendingIntentTemplate(R.id.briefs,PendingIntent.getActivity(c,id,target,flags));
        if(android.os.Build.VERSION.SDK_INT>=31){
            RemoteViews.RemoteCollectionItems.Builder builder=new RemoteViews.RemoteCollectionItems.Builder()
                    .setViewTypeCount(1);
            for(int i=0;i<children.size();i++)builder.addItem(i,children.get(i));
            v.setRemoteAdapter(R.id.briefs,builder.build());
        }else v.setRemoteAdapter(R.id.briefs,new Intent(c,BriefService.class)
                .setData(android.net.Uri.parse("shiye://briefs/"+id+"/"+mode)));
        return v;
    }

    // 在途的旧响应不能覆盖核对后已清理的桌面快照。
    private static volatile long epoch;
    static void reconcile(Hub h,String session,JSONObject states){
        prune(h,session,states,0,null,null,false);
    }
    static void changed(Hub h,String session,String path,JSONObject body){
        int id=path.startsWith("sources/")?Integer.parseInt(path.split("/")[1]):0;
        boolean edit=path.endsWith("/edit");
        boolean groups=path.startsWith("source-groups/");
        // 写入后先让旧快照失效。联网补齐失败也不能重新展示已停订的来源。
        synchronized(Hub.class){
            if(session.isEmpty()||!session.equals(h.generation()))return;
            SharedPreferences.Editor editor=h.prefs.edit().remove("sourceIndex");
            if(!groups)for(String key:h.prefs.getAll().keySet()){
                if(key.startsWith("items?filter=all&section=")||key.matches("items\\?filter=(following|all|video|knowledge|hot|unread)(\\.at)?"))editor.remove(key);
            }
            if(groups){
                editor.remove("groupNames");
                for(String key:h.prefs.getAll().keySet())
                    if(key.startsWith("shelf.g-"))editor.remove(key);
            }
            editor.apply();
        }
        prune(h,session,new JSONObject(),id>0&&(edit||!body.optBoolean("enabled"))?id:0,null,null,true);
    }
    static void sources(Hub h,String session,JSONObject result) throws JSONException {
        JSONArray list=result.getJSONArray("sources");
        JSONObject names=new JSONObject(),index=new JSONObject(),members=new JSONObject();
        JSONObject ids=result.optJSONObject("group_ids");
        if(ids!=null)for(Iterator<String> it=ids.keys();it.hasNext();){
            String name=it.next(),gid=ids.getString(name);
            if(gid.matches("[a-f0-9]{32}"))names.put("g-"+gid,name);
        }
        for(int i=0;i<list.length();i++){
            JSONObject row=list.getJSONObject(i);
            if(row.optBoolean("enabled")&&!row.optBoolean("archived")){
                String name=row.optString("label");
                index.put(row.getString("id"),name);
                if(ids!=null&&ids.has(name))members.accumulate("g-"+ids.getString(name),row.getInt("id"));
            }
        }
        boolean refresh;
        synchronized(Hub.class){
            if(session.isEmpty()||!session.equals(h.generation()))return;
            String signature=index.toString()+names.toString();
            if(signature.equals(h.prefs.getString("sourceIndex",""))&&h.prefs.contains("sectionMembers"))return;
            // 本机写入已经发起刷新。首次取得目录只核对缓存，其他设备的改动才额外刷新。
            refresh=h.prefs.contains("sourceIndex");
            SharedPreferences.Editor editor=h.prefs.edit().putString("sourceIndex",signature).putString("groupNames",names.toString());
            // 同一编号单纯改名时，保留翻页数据和锚点。成员变动只使受影响的组失效。
            JSONObject old=h.cached("sectionMembers");
            editor.putString("sectionMembers",members.toString());
            String prefix="items?filter=all&section=";
            for(String key:h.prefs.getAll().keySet())if(key.startsWith(prefix)&&!key.endsWith(".at")){
                String section=key.substring(prefix.length());
                if(!names.has(section)||!old.optString(section).equals(members.optString(section)))
                    editor.remove(key).remove(key+".at");
                if(!names.has(section))editor.remove("columnSpot."+section);
            }
            editor.apply();
        }
        prune(h,session,new JSONObject(),0,index,names,refresh);
    }
    private static void prune(Hub h,String session,JSONObject states,int disabled,
                              JSONObject index,JSONObject names,boolean changed){
        synchronized(Hub.class){
            if(!session.equals(h.generation()))return;
            for(String key:h.prefs.getAll().keySet()){
                if(!key.startsWith("shelf.")||key.endsWith(".at"))continue;
                String mode=key.substring(6);
                JSONObject data=h.cached(key);
                JSONArray list=data.optJSONArray("items");
                if(list==null)continue;
                int before=list.length();
                for(int i=before-1;i>=0;i--){
                    JSONObject row=list.optJSONObject(i);
                    if(row==null)continue;
                    // 旧版快照没有来源编号，停订后需重新取数才能确认展示范围。
                    String sid=row.optString("source");
                    if((disabled>0&&row.optInt("source",disabled)==disabled)||
                        (index!=null&&(!index.has(sid)||group(mode)&&
                            (!names.has(mode)||!names.optString(mode).equals(index.optString(sid)))))){
                        list.remove(i);
                        continue;
                    }
                    String id=row.optString("id");
                    if(!states.has(id))continue;
                    JSONObject state=states.optJSONObject(id);
                    if(state==null||LocalCache.stale(row,states)||!state.optBoolean("widget",true)||
                        (!row.has("revision")&&state.has("revision")))list.remove(i);
                }
                if(before!=list.length()){
                    h.prefs.edit().putString(key,data.toString()).apply();
                    changed=true;
                }
            }
            if(changed)epoch++;
        }
        if(changed){
            int[] ids=AppWidgetManager.getInstance(h.ctx).getAppWidgetIds(new ComponentName(h.ctx,Shelf.class));
            for(int id:ids)draw(h,id,h.prefs.getString("mode."+id,"picks"),false,true);
            refresh(h.ctx);
        }
    }
    // 旧 Hub 只返回五条。仅用公开订阅补齐，排除知识库及手动导入，不缓存正文或网址。
    static void expand(JSONObject result,JSONArray extra) throws JSONException {
        JSONArray list=result.getJSONArray("items");
        Set<String> seen=new HashSet<>();
        for(int i=0;i<list.length();i++)seen.add(list.getJSONObject(i).getString("id"));
        for(int i=0;i<extra.length()&&list.length()<LIMIT;i++){
            JSONObject row=extra.getJSONObject(i);
            if(!"subscription".equals(row.optString("category"))||!seen.add(row.getString("id")))continue;
            list.put(new JSONObject(row,new String[]{"id","source","source_name","revision","published","title"}));
        }
    }
    static boolean load(Context c,int[] ids){
        Hub h=new Hub(c);
        Map<String,Boolean> failed=new HashMap<>();
        for(int id:ids){
            String mode=h.prefs.getString("mode."+id,"picks");
            if(!failed.containsKey(mode)){
                try{
                    String session=h.generation();
                    long started=epoch;
                    boolean saved=false;
                    if(!session.isEmpty()){
                        String query=group(mode)?"group&group_id="+mode.substring(2):mode;
                        JSONObject result=h.get("widget/highlights?mode="+query+"&limit="+LIMIT);
                        if(group(mode)&&(!mode.substring(2).equals(result.optString("group_id"))||
                            !result.has("group_name")||result.optString("group_name").isEmpty()&&
                            result.getJSONArray("items").length()!=0))throw new JSONException("group");
                        if(!group(mode)&&!result.has("limit")&&result.getJSONArray("items").length()==5&&session.equals(h.generation())){
                            try{
                                expand(result,h.call("items?filter=following&limit="+LIMIT,"GET",null).getJSONArray("items"));
                            }catch(Exception unavailable){
                                // 补充列表失败仍保留本轮有效的五条，退出时绝不写回。
                                if(!h.paired()||!session.equals(h.generation()))throw unavailable;
                            }
                        }
                        synchronized(Hub.class){
                            if(started==epoch&&session.equals(h.generation())){
                                result.put("fetched",System.currentTimeMillis());
                                h.save("shelf."+mode,result);
                                saved=true;
                            }
                        }
                    }
                    failed.put(mode,!saved);
                }catch(Exception ex){failed.put(mode,true);}
            }
            draw(h,id,mode,failed.get(mode),false);
        }
        return h.paired()&&!failed.containsValue(true);
    }
    static void refresh(Context c){
        Context app=c.getApplicationContext();
        int[] ids=AppWidgetManager.getInstance(app).getAppWidgetIds(new ComponentName(app,Shelf.class));
        if(ids.length>0)work.execute(()->load(app,ids));
    }
    // 有请求在途时，下一批只保留每个组件一次，执行时读取最新模式。
    static final class Batch {
        private final Set<Integer> pending=new LinkedHashSet<>();
        synchronized boolean offer(int[] ids){
            boolean start=pending.isEmpty();
            for(int id:ids)pending.add(id);
            return start&&!pending.isEmpty();
        }
        synchronized int[] take(){
            int[] ids=new int[pending.size()];
            int index=0;
            for(int id:pending)ids[index++]=id;
            pending.clear();
            return ids;
        }
    }
    private static final Batch broadcasts=new Batch();
    private void async(Context c,int[] ids){
        if(!broadcasts.offer(ids))return;
        PendingResult p=goAsync();
        work.execute(()->{try{load(c,broadcasts.take());}finally{p.finish();}});
    }
    @Override public void onReceive(Context c,Intent intent){
        String a=intent.getAction();
        if(ShelfPicker.OPEN.equals(a)||ShelfPicker.CLOSE.equals(a)||ShelfPicker.CHOOSE.equals(a)){
            int id=intent.getIntExtra("widget",-1);
            Hub h=new Hub(c);
            if(id<=0||!ShelfPicker.bound(h,id))return;
            if(ShelfPicker.OPEN.equals(a)&&h.paired()){
                h.prefs.edit().putLong("picker."+id,System.currentTimeMillis()).apply();
                ShelfPicker.show(h,id);
                PendingResult p=goAsync();
                work.execute(()->{
                    try{
                        String before=h.prefs.getString("groupNames","");
                        h.get("sources");
                        if(!before.equals(h.prefs.getString("groupNames","")))ShelfPicker.show(h,id);
                    }catch(Exception ignored){/* 离线保留上次可用分组。 */}
                    finally{p.finish();}
                });
                return;
            }
            String selected=intent.getStringExtra("key");
            String mode=h.prefs.getString("mode."+id,"picks");
            boolean change=ShelfPicker.CHOOSE.equals(a)&&h.paired()&&selected!=null&&
                ("picks".equals(selected)||"latest".equals(selected)||h.cached("groupNames").has(selected));
            if(change){mode=selected;switched.add(id);}
            h.prefs.edit().remove("picker."+id).putString("mode."+id,mode).apply();
            draw(h,id,mode,false,change);
            if(change)async(c,new int[]{id});
        }else if(Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)){
            async(c,AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c,Shelf.class)));
        }else if(CHANGE.equals(a)||RELOAD.equals(a)){
            int id=intent.getIntExtra("widget",-1);
            if(id<=0)return;
            Hub h=new Hub(c);
            if(CHANGE.equals(a)){
                String key="mode."+id;
                h.prefs.edit().putString(key,h.prefs.getString(key,"picks").equals("picks")?"latest":"picks").apply();
                switched.add(id);
            }
            draw(h,id,h.prefs.getString("mode."+id,"picks"),false,true);
            async(c,new int[]{id});
        }else super.onReceive(c,intent);
    }
    @Override public void onUpdate(Context c,AppWidgetManager m,int[] ids){async(c,ids);}
    @Override public void onAppWidgetOptionsChanged(Context c,AppWidgetManager m,int id,Bundle options){async(c,new int[]{id});}
    @Override public void onDeleted(Context c,int[] ids){
        Hub h=new Hub(c);
        for(int id:ids){switched.remove(id);h.prefs.edit().remove("mode."+id).remove("picker."+id).apply();}
    }
}

