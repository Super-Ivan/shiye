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
    private static volatile boolean visible;
    private static final java.util.concurrent.atomic.AtomicBoolean warming=new java.util.concurrent.atomic.AtomicBoolean();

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
        Intent i=new Intent(c,Shelf.class).setAction(action).putExtra("widget",id)
            .setData(widgetUri(c,"control",Integer.toString(id)));
        return PendingIntent.getBroadcast(c,id,i,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    // 模板与每一行都绑定本次配对，旧桌面进程拿着缓存行或旧模板均不能打开新账号内容。
    static android.net.Uri widgetUri(Context c,String type,String path){
        return android.net.Uri.parse("shiye://"+type+"/"+path).buildUpon()
            .appendQueryParameter("session",new Hub(c).sessionTag()).build();
    }
    static boolean current(Hub h,Intent i){
        android.net.Uri uri=i.getData();
        return uri!=null&&uri.isHierarchical()&&h.sessionTag().equals(uri.getQueryParameter("session"));
    }
    static String clickedItem(Hub h,Intent i){
        return h.paired()&&current(h,i)&&h.sessionTag().equals(i.getStringExtra("rowSession"))?
            i.getStringExtra("item"):null;
    }
    static PendingIntent open(Context c,String item,int id){
        Intent i=new Intent(c,Main.class).putExtra("item",item)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c,id,i,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static synchronized void draw(Hub h,int id,String mode,boolean failed,boolean pending){
        String session=h.sessionTag();
        if(ShelfPicker.showing(h,id))return;
        if(!mode.equals(h.prefs.getString("mode."+id,"picks")))return;
        boolean paired=h.paired();
        JSONObject data=paired?h.cached("shelf."+mode):new JSONObject();
        if(paired&&group(mode)&&!data.has("group_name")){
            try{data.put("group_name",h.cached("groupNames").optString(mode,"我的分组"));}
            catch(JSONException ignored){}
        }
        failed=failed||!h.prefs.getString("failed."+mode,"").isEmpty();
        AppWidgetManager mgr=AppWidgetManager.getInstance(h.ctx);
        RemoteViews view=views(h.ctx,id,mode,paired,data,failed,pending,session);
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
    static RemoteViews brief(Context c,JSONObject item,String session){
        RemoteViews row=new RemoteViews(c.getPackageName(),R.layout.brief);
        String name=item.optString("source_name");
        android.text.SpannableString meta=new android.text.SpannableString(name+"   "+Main.stamp(item.optLong("published")));
        if(!name.isEmpty())meta.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                0,name.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        meta.setSpan(new android.text.style.ForegroundColorSpan(0xff354f53),name.length(),meta.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        row.setTextViewText(R.id.brief_meta,meta);
        row.setTextViewText(R.id.brief_title,item.optString("title"));
        row.setOnClickFillInIntent(R.id.brief,new Intent().putExtra("item",item.optString("id")).putExtra("rowSession",session));
        return row;
    }
    static RemoteViews views(Context c,int id,String mode,boolean paired,JSONObject data,boolean failed,boolean pending){
        return views(c,id,mode,paired,data,failed,pending,new Hub(c).sessionTag());
    }
    private static RemoteViews views(Context c,int id,String mode,boolean paired,JSONObject data,boolean failed,boolean pending,String session){
        long time=data.optLong("updated")*1000L;
        String stamp=time>0?new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA).format(new Date(time)):"";
        RemoteViews v=new RemoteViews(c.getPackageName(),R.layout.shelf);
        String name=label(mode,data);
        v.setTextViewText(R.id.mode,name+" ▾");
        v.setContentDescription(R.id.mode,"选择组件内容，当前"+name);
        long fetched=data.optLong("fetched");
        String sync=fetched>0?new SimpleDateFormat("HH:mm",Locale.CHINA).format(new Date(fetched)):"";
        String problem=failed?new Hub(c).prefs.getString("failed."+mode,"未连上 Hub"):"";
        String info=!paired?"待配对":pending?"刷新中…":failed?
            (fetched>0?"缓存 "+sync:problem)+"\n打开拾页同步":
            fetched>0?"同步 "+sync:time>0?"更新于 "+stamp:"";
        v.setTextViewText(R.id.stamp,info);
        v.setContentDescription(R.id.stamp,info+(paired&&!failed&&!stamp.isEmpty()?"，来源更新 "+stamp:""));
        v.setOnClickPendingIntent(R.id.stamp,paired&&failed&&!pending?open(c,"",id*10):null);
        v.setOnClickPendingIntent(R.id.home,open(c,"",id*10));
        v.setOnClickPendingIntent(R.id.mode,paired?picker(c,id):open(c,"",id*10));
        v.setOnClickPendingIntent(R.id.reload,control(c,RELOAD,id));
        JSONArray list=paired?data.optJSONArray("items"):null;
        ArrayList<RemoteViews> children=new ArrayList<>();
        for(int n=0;list!=null&&n<Math.min(LIMIT,list.length());n++){
            JSONObject item=list.optJSONObject(n);
            if(item==null)continue;
            children.add(brief(c,item,session));
        }
        boolean empty=children.isEmpty();
        v.setViewVisibility(R.id.briefs,empty?View.GONE:View.VISIBLE);
        v.setViewVisibility(R.id.empty_shelf,empty?View.VISIBLE:View.GONE);
        v.setTextViewText(R.id.empty_shelf,!paired?"打开拾页，连接你的订阅":pending?"正在获取订阅…":
                failed?(fetched>0?"上次同步暂无简讯，点此重新同步":"点此打开拾页同步，或点右上角重试"):!group(mode)?"暂无内容，前往订阅":
                data.optString("group_name").isEmpty()?"原分组已删除或合并，点此重选":"本组暂无可展示的简讯，点此切换");
        v.setOnClickPendingIntent(R.id.empty_shelf,paired&&group(mode)&&!failed?picker(c,id):open(c,"",id*10));
        // 集合点击需要填入每一行的 ID。固定目标 Activity 和动作，避免与标题入口共用 Intent。
        Intent target=new Intent(c,Main.class).setAction("cn.shiye.reader.BRIEF")
                .setData(widgetUri(c,"open",Integer.toString(id)))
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
                .setData(widgetUri(c,"briefs",id+"/"+mode)));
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
            h.prefs.edit().putLong("lastGroupCheck",System.currentTimeMillis()).apply();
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
            if(!"subscription".equals(row.optString("category"))||row.optBoolean("private_agent")||
                    row.has("widget")&&!row.optBoolean("widget")||!seen.add(row.getString("id")))continue;
            list.put(new JSONObject(row,new String[]{"id","source","source_name","revision","published","title"}));
        }
    }
    static String reason(Exception e){
        if(e instanceof javax.net.ssl.SSLException||e instanceof java.security.cert.CertificateException)return "证书验证失败";
        if(e instanceof java.net.SocketTimeoutException)return "连接超时";
        if(e instanceof Hub.Problem p)return switch(p.status){
            case 400,404->"请核对 Hub 版本";
            case 401->"请重新登录";
            case 403->"访问受限";
            case 429->"请求过多";
            default->"服务暂不可用";
        };
        if(e instanceof JSONException)return "响应格式异常";
        return "未连上 Hub";
    }
    static boolean meteredRestriction(Context c){
        try{
            android.net.ConnectivityManager network=c.getSystemService(android.net.ConnectivityManager.class);
            return network!=null&&network.isActiveNetworkMetered()&&
                network.getRestrictBackgroundStatus()==android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED;
        }catch(RuntimeException ignored){return false;}
    }
    static void enforcePolicy(JSONArray rows,boolean scoped) throws JSONException {
        for(int i=rows.length()-1;i>=0;i--){
            JSONObject row=rows.getJSONObject(i);
            if((scoped||row.optBoolean("private_agent"))&&!Boolean.TRUE.equals(row.opt("widget")))rows.remove(i);
        }
    }
    private static JSONObject request(Hub h,String mode,String session) throws Exception {
        String query=group(mode)?"group&group_id="+mode.substring(2):mode;
        JSONObject result=h.call("widget/highlights?mode="+query+"&limit="+LIMIT,"GET",null,session);
        JSONArray rows=result.getJSONArray("items");
        boolean scoped=result.optInt("widget_policy")>=2;
        enforcePolicy(rows,scoped);
        if(group(mode)&&(!mode.substring(2).equals(result.optString("group_id"))||
            !result.has("group_name")||result.optString("group_name").isEmpty()&&rows.length()!=0))
            throw new JSONException("group");
        if(!scoped&&!group(mode)&&!result.has("limit")&&rows.length()==5&&session.equals(h.generation())){
            try{
                expand(result,h.call("items?filter=following&limit="+LIMIT,"GET",null,session).getJSONArray("items"));
            }catch(Exception unavailable){
                if(!h.paired()||!session.equals(h.generation())||unavailable instanceof Hub.Problem p&&p.denied())
                    throw unavailable;
            }
        }
        return result;
    }
    static volatile long privacyEpoch;
    // 旧版简讯没有可靠的授权编号。关闭展示后所有模式都要失效，不能只刷新当前绑定的组件。
    static void hidePrivate(Hub h,String session){
        synchronized(Hub.class){
            if(session.isEmpty()||!session.equals(h.generation()))return;
            epoch++;
            SharedPreferences.Editor editor=h.prefs.edit();
            for(String key:h.prefs.getAll().keySet())if(key.startsWith("shelf."))editor.remove(key);
            editor.apply();
            privacyEpoch++;
        }
        int[] ids=AppWidgetManager.getInstance(h.ctx).getAppWidgetIds(new ComponentName(h.ctx,Shelf.class));
        for(int id:ids)draw(h,id,h.prefs.getString("mode."+id,"picks"),false,true);
        refresh(h.ctx);
    }
    // 明确拒绝时删除本模式的快照，断网、超时或旧账号的迟到响应不影响离线内容。
    static void discardIfDenied(Hub h,String mode,String session,Exception failure){
        if(!(failure instanceof Hub.Problem p)||!p.remote||!p.denied())return;
        synchronized(Hub.class){
            if(session.isEmpty()||!session.equals(h.generation()))return;
            epoch++;
            h.prefs.edit().remove("shelf."+mode).remove("shelf."+mode+".at").apply();
        }
    }
    // 网络成功但快照在途中被停订或换组作废时重取一次，绝不把旧内容写回。
    private static boolean fetch(Hub h,String mode,boolean active,String session){
        if(session.isEmpty()||!session.equals(h.generation()))return false;
        for(int attempt=0;attempt<2;attempt++){
            long started=epoch;
            boolean onScreen=visible;
            try{
                JSONObject result=request(h,mode,session);
                synchronized(Hub.class){
                    if(!session.equals(h.generation()))return false;
                    if(started!=epoch)continue;
                    result.put("fetched",System.currentTimeMillis());
                    h.save("shelf."+mode,result);
                    h.prefs.edit().remove("failed."+mode).apply();
                }
                return true;
            }catch(Exception e){
                synchronized(Hub.class){
                    discardIfDenied(h,mode,session,e);
                    if(active&&session.equals(h.generation())){
                        String phase=onScreen?"前台":"后台";
                        String error=reason(e);
                        if(!onScreen&&("未连上 Hub".equals(error)||"连接超时".equals(error))&&meteredRestriction(h.ctx))
                            error="后台流量受限";
                        String stamp=new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA).format(new Date());
                        h.prefs.edit().putString("failed."+mode,error)
                            .putString("lastWidgetFailure","上次组件失败  "+stamp+" · "+phase+" · "+error).apply();
                    }
                }
                return false;
            }
        }
        return false;
    }
    static boolean load(Context c,int[] ids){
        Hub h=new Hub(c);
        String session=h.generation();
        Map<String,Boolean> saved=new HashMap<>();
        for(int id:ids){
            String mode=h.prefs.getString("mode."+id,"picks");
            if(!saved.containsKey(mode))saved.put(mode,fetch(h,mode,true,session));
            if(!session.equals(h.generation()))return false;
            draw(h,id,mode,!saved.get(mode),false);
        }
        return h.paired()&&!saved.containsValue(false);
    }
    static void background(){visible=false;}
    static void foreground(Hub h){visible=true;syncVisible(h,false);}

    // 桌面进程可能没有后台联网权限。优先补齐绑定的组件，再趁前台缓存少量其他可选分组。
    static void syncVisible(Hub h,boolean manual){
        if(!visible)return;
        String session=h.generation();
        if(session.isEmpty())return;
        int[] ids=AppWidgetManager.getInstance(h.ctx).getAppWidgetIds(new ComponentName(h.ctx,Shelf.class));
        if(ids.length==0||!warming.compareAndSet(false,true))return;
        work.execute(()->{
            try{
                if(!visible||!session.equals(h.generation()))return;
                long now=System.currentTimeMillis();
                boolean needed=manual;
                Set<String> bound=new HashSet<>();
                for(int id:ids){
                    String mode=h.prefs.getString("mode."+id,"picks");
                    bound.add(mode);
                    needed|=h.prefs.contains("failed."+mode)||now-h.prefs.getLong("shelf."+mode+".at",0)>120000;
                }
                if(needed&&!load(h.ctx,ids))return;
                if(!visible||!session.equals(h.generation()))return;
                if(!h.prefs.contains("groupNames")||now-h.prefs.getLong("lastGroupCheck",0)>1800000){
                    try{h.call("sources","GET",null,session);}catch(Exception unavailable){return;}
                }
                int budget=8;
                for(String mode:ShelfPicker.keys(h.cached("groupNames"))){
                    if(!visible||!session.equals(h.generation())||budget<=0)break;
                    if(bound.contains(mode)||now-h.prefs.getLong("shelf."+mode+".at",0)<1800000)continue;
                    budget--;
                    if(!fetch(h,mode,false,session))break;
                }
            }finally{warming.set(false);}
        });
    }
    static void redrawAfterPair(Hub h){
        switched.clear();
        int[] ids=AppWidgetManager.getInstance(h.ctx).getAppWidgetIds(new ComponentName(h.ctx,Shelf.class));
        for(int id:ids)draw(h,id,"picks",false,true);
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
        if((ShelfPicker.OPEN.equals(a)||ShelfPicker.CLOSE.equals(a)||ShelfPicker.CHOOSE.equals(a)||
                CHANGE.equals(a)||RELOAD.equals(a))&&!current(new Hub(c),intent))return;
        if(ShelfPicker.OPEN.equals(a)||ShelfPicker.CLOSE.equals(a)||ShelfPicker.CHOOSE.equals(a)){
            int id=intent.getIntExtra("widget",-1);
            Hub h=new Hub(c);
            if(id<=0||!ShelfPicker.bound(h,id))return;
            if(ShelfPicker.OPEN.equals(a)&&h.paired()){
                String session=h.generation();
                h.prefs.edit().putLong("picker."+id,System.currentTimeMillis()).apply();
                ShelfPicker.show(h,id);
                PendingResult p=goAsync();
                work.execute(()->{
                    try{
                        String before=h.prefs.getString("groupNames","");
                        h.call("sources","GET",null,session);
                        if(!before.equals(h.prefs.getString("groupNames","")))ShelfPicker.show(h,id);
                    }catch(Exception ignored){/* 离线保留上次可用分组。 */}
                    finally{p.finish();}
                });
                return;
            }
            String selected=intent.getStringExtra("key");
            String mode=h.prefs.getString("mode."+id,"picks");
            boolean change=ShelfPicker.CHOOSE.equals(a)&&h.paired()&&h.sessionTag().equals(intent.getStringExtra("rowSession"))&&selected!=null&&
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

