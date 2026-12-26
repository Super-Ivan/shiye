package cn.shiye.reader;

import org.json.*;
import java.util.*;

/** 栏目布局仅属于当前配对。分组使用 Hub 编号，显示名不是查询条件。 */
final class ReadingSections {
    static final String PREF="readingSections", DRAFT="pendingSections";

    // 切换时只带栏目排列和本机别名。分组名必须由新会话的完整目录提供。
    static JSONObject draft(JSONObject config,boolean cross) throws JSONException {
        JSONArray order=config.optJSONArray("order");
        if(order==null||order.length()==0)return null;
        boolean other=cross||config.optBoolean("cross");
        JSONObject result=new JSONObject().put("order",order).put("cross",other);
        if(!other)result.put("aliases",config.optJSONObject("aliases"));
        return result;
    }
    static JSONObject restored(JSONObject draft,JSONObject ids) throws JSONException {
        Set<String> keys=new LinkedHashSet<>(Arrays.asList(Main.FILTERS));
        Map<String,String> labels=new HashMap<>();
        for(Iterator<String> it=ids.keys();it.hasNext();){
            String label=it.next(),gid=ids.optString(label);
            if(!label.isEmpty()&&gid.matches("[0-9a-f]{32}")){
                keys.add("g-"+gid);labels.put("g-"+gid,label);
            }
        }
        JSONArray requested=draft.optJSONArray("order");
        if(requested==null)return null;
        JSONArray order=new JSONArray();
        JSONObject names=new JSONObject(),aliases=new JSONObject();
        JSONObject previous=draft.optJSONObject("aliases");
        boolean cross=draft.optBoolean("cross");
        for(String key:layout(requested,keys)){
            order.put(key);
            if(group(key))names.put(key,labels.get(key));
            if(!cross&&previous!=null&&!previous.optString(key).isEmpty())
                aliases.put(key,previous.optString(key));
        }
        // 不同地址仅凭同名账号不可复用布局。只认当前会话实际可见的随机分组编号。
        if(cross&&names.length()==0)return null;
        return new JSONObject().put("order",order).put("names",names).put("aliases",aliases);
    }
    static void confirm(Hub hub,String session,JSONObject catalog) throws JSONException {
        JSONObject ids=catalog.optJSONObject("group_ids");
        if(ids==null||!Hub.completeRead(catalog))return;
        synchronized(Hub.class){
            if(session.isEmpty()||!session.equals(hub.generation())||!hub.prefs.contains(DRAFT))return;
            JSONObject layout=restored(hub.cached(DRAFT),ids);
            android.content.SharedPreferences.Editor edit=hub.prefs.edit().remove(DRAFT);
            if(layout!=null&&!hub.prefs.contains(PREF))edit.putString(PREF,layout.toString());
            edit.apply();
        }
    }
    final List<String> visible=new ArrayList<>();
    final Map<String,String> titles=new LinkedHashMap<>(),aliases=new HashMap<>();

    private boolean showNames;
    // 仅保留当前栏目栏已经显示过的名称，不授予任何列表、正文或离线缓存权限。
    static final class NameScope {
        final String session,binding;
        final long network;
        final int preference;
        final boolean remote;
        NameScope(String session,String binding,long network,int preference,boolean remote){
            this.session=session;this.binding=binding;this.network=network;this.preference=preference;this.remote=remote;
        }
        boolean matches(String current,String route,long handle,int mode,boolean external){
            return network!=0&&network==handle&&!session.isEmpty()&&session.equals(current)&&
                binding.equals(route)&&preference==mode&&remote==external;
        }
    }
    private NameScope verified;
    ReadingSections(Hub hub){
        showNames=hub.offlineNames();
        for(int i=0;i<Main.FILTERS.length;i++)titles.put(Main.FILTERS[i],Main.NAMES[i]);
        JSONObject config=hub.cached(PREF);
        JSONObject names=hub.canReadLocalList()&&hub.prefs.contains("groupNames")?
                hub.cached("groupNames"):config.optJSONObject("names");
        if(names!=null){
            List<String> keys=new ArrayList<>();
            names.keys().forEachRemaining(keys::add);
            keys.sort(Comparator.comparing(names::optString));
            for(String key:keys)if(key.matches("g-[0-9a-f]{32}")&&!names.optString(key).isEmpty())
                titles.put(key,names.optString(key));
        }
        JSONArray order=config.optJSONArray("order");
        JSONObject custom=config.optJSONObject("aliases");
        for(String key:titles.keySet())if(custom!=null&&!custom.optString(key).isEmpty())aliases.put(key,custom.optString(key));
        visible.addAll(layout(order,titles.keySet()));
    }
    static List<String> layout(JSONArray order,Set<String> available){
        List<String> result=new ArrayList<>();
        if(order!=null){
            // 保留用户排好的「全部」位置。仅在旧布局没有「全部」时用它承接笔记入口。
            boolean hasAll=false;
            for(int i=0;i<order.length();i++)if("all".equals(order.optString(i)))hasAll=true;
            for(int i=0;i<order.length();i++){
                String key=order.optString(i);
                if("knowledge".equals(key)&&!hasAll)key="all";
                if(available.contains(key)&&!result.contains(key))result.add(key);
            }
        }
        if(result.isEmpty())for(String key:Main.FILTERS)if(!"all".equals(key))result.add(key);
        return result;
    }
    void setGroups(JSONObject ids){
        titles.keySet().removeIf(ReadingSections::group);
        TreeMap<String,String> ordered=new TreeMap<>();
        for(Iterator<String> it=ids.keys();it.hasNext();){
            String label=it.next(),id=ids.optString(label);
            if(!label.isEmpty()&&id.matches("[0-9a-f]{32}"))ordered.put(label,"g-"+id);
        }
        ordered.forEach((label,id)->titles.put(id,label));
    }
    void revealNames(boolean yes){showNames=yes;if(!yes)verified=null;}
    void verifyNames(NameScope scope){verified=scope;revealNames(scope!=null);}
    void forgetScope(){verified=null;}
    boolean keepNames(String session,String binding,long network,int preference,boolean remote){
        return verified!=null&&verified.matches(session,binding,network,preference,remote);
    }
    static String emptyHint(String filter){
        return switch(filter){
            case "hot" -> "暂无可见榜单。热榜显示内置的微博热搜。请用主阅读账号在「订阅源 → 平台热榜」检查开关。";
            default -> "没有匹配的内容";
        };
    }
    String label(String key){
        if(!showNames)return group(key)?"我的分组":titles.get(key);
        return aliases.getOrDefault(key,titles.get(key));
    }
    String name(int index){return label(visible.get(index));}
    void save(Hub h){
        JSONObject names=new JSONObject(),prefs=new JSONObject();
        try{
            for(String key:visible)if(group(key))names.put(key,titles.get(key));
            prefs.put("names",names).put("order",new JSONArray(visible)).put("aliases",new JSONObject(aliases));
        }catch(JSONException e){throw new IllegalStateException(e);}
        h.prefs.edit().remove(DRAFT).putString(PREF,prefs.toString()).apply();
    }
    static boolean group(String key){return key.startsWith("g-");}
    static String route(String key){
        return group(key)?"items?filter=all&section="+key:"items?filter="+key;
    }

    // 旧 Hub 的阅读列表按名称查询。先从当前目录解析编号，再核对所有返回行的来源。
    static JSONObject readGroup(Hub hub,String key,String suffix) throws Exception {
        long network=hub.network();
        JSONObject data=hub.get("sources");
        if(!Hub.completeRead(data)||network!=hub.network())throw new Hub.Problem(403,"请重新核对分组访问权限",true);
        JSONObject ids=data.optJSONObject("group_ids");
        if(ids==null)throw new Hub.Problem(400,"请更新 Hub 后再使用分组栏目");
        String label=null;
        for(Iterator<String> it=ids.keys();it.hasNext();){
            String name=it.next();
            if(key.equals("g-"+ids.optString(name))){label=name;break;}
        }
        if(label==null||label.isEmpty()){
            if(Hub.remoteResult(data))throw new Hub.Problem(403,"此分组未开放远程阅读");
            throw new Hub.Problem(410,"分组已删除或合并");
        }
        Set<Integer> members=new HashSet<>();
        JSONArray sources=data.getJSONArray("sources");
        for(int i=0;i<sources.length();i++){
            JSONObject row=sources.getJSONObject(i);
            if(label.equals(row.optString("label"))&&row.optBoolean("enabled")&&!row.optBoolean("archived"))
                members.add(row.getInt("id"));
        }
        JSONObject result=hub.get("items?filter=all&group="+android.net.Uri.encode(label)+suffix);
        if(!Hub.completeRead(result)||network!=hub.network())throw new Hub.Problem(403,"连接范围已变化，请重试",true);
        JSONArray rows=result.getJSONArray("items");
        for(int i=0;i<rows.length();i++)if(!members.contains(rows.getJSONObject(i).getInt("source")))
            throw new Hub.Problem(412,"分组已变化，请刷新");
        return result.put("sectionName",label);
    }
}
