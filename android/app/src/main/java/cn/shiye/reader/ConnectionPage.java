package cn.shiye.reader;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.*;
import java.util.ArrayList;
import org.json.JSONObject;

/** 当前 Hub 的已验证线路与新的配对地址分开管理。 */
final class ConnectionPage {
    private static final String[] LABELS={"内网","IPv6 直连","Cloudflare 备用"};
    private final Main m;
    private final Hub hub;
    private TextView status,address,device,mode,description,account,usage,profile,route,notice,sync,disclosure;
    private LinearLayout details;
    private final ArrayList<View> controls=new ArrayList<>();

    static void show(Main main){new ConnectionPage(main).render();}
    private ConnectionPage(Main main){m=main;hub=main.hub;}

    private static Uri localPage(Main m){
        String target=m.hub.prefs.getString("localWeb","");
        Uri base=Uri.parse(m.hub.server());
        if(target.isEmpty()&&m.hub.server().equals(Hub.DEFAULT)&&base.getPort()==18443&&
                base.getHost()!=null&&base.getHost().matches("(10|192\\.168|172\\.(1[6-9]|2[0-9]|3[01]))\\.[0-9.]+"))
            target="http://"+base.getHost()+":18445";
        if(target.isEmpty())return null;
        Uri url=Uri.parse(target);
        if(!"http".equals(url.getScheme())||url.getHost()==null||!url.getHost().equals(base.getHost())||
                url.getUserInfo()!=null||url.getQuery()!=null||url.getFragment()!=null||
                !"".equals(url.getPath())||url.getPort()<1||url.getPort()>65535)return null;
        return url.buildUpon().path("/").build();
    }
    static void webLink(Main m,LinearLayout parent){
        Uri url=localPage(m);
        if(url==null)return;
        parent.addView(m.action("打开内网管理页",()->{
            try{m.startActivity(new Intent(Intent.ACTION_VIEW,url.buildUpon().path("/").build()).addCategory(Intent.CATEGORY_BROWSABLE));}
            catch(RuntimeException e){m.toast("请用浏览器打开 "+url);}
        }));
    }

    private TextView row(LinearLayout group,String title,Runnable action){
        TextView button=m.action(title,action);
        button.setGravity(android.view.Gravity.START|android.view.Gravity.CENTER_VERTICAL);
        m.pad(button,2,12);group.addView(button);controls.add(button);return button;
    }
    private LinearLayout card(LinearLayout parent){
        LinearLayout box=m.box(false);box.setBackground(m.round(0xffffffff,18));
        m.pad(box,18,12);m.gap(parent,12);parent.addView(box);return box;
    }
    private void render(){
        m.begin("connections");
        m.header("连接与设备",true);
        ScrollView scroll=new ScrollView(m);
        LinearLayout body=m.box(false);m.pad(body,16,8);scroll.addView(body);
        m.add(m.screen,scroll,Main.MATCH,0,1);
        LinearLayout info=card(body);
        info.setBackground(m.round(Main.MINT,18));
        status=m.text("正在检查连接…",19,Main.GREEN,true);
        String id=hub.prefs.getString("deviceId","");
        device=m.text(id.isEmpty()?"已登录":"设备编号  "+id,13,Main.MUTED,false);
        address=m.text(hub.server(),15,Main.INK,false);
        account=m.text("",19,Main.INK,true);
        m.gap(info,5);info.addView(account);m.gap(info,6);
        status.setTextSize(15);info.addView(status);
        route=m.text("",14,Main.MUTED,false);info.addView(route);
        notice=m.text("",14,Main.MUTED,false);notice.setVisibility(View.GONE);info.addView(notice);
        row(info,"切换账号",m::pair);
        CheckBox remember=new CheckBox(m);
        remember.setText("切换时记住本账号，免输密码");remember.setTextColor(Main.INK);
        remember.setChecked(hub.remember());
        String session=hub.generation();
        remember.setOnCheckedChangeListener((button,checked)->{
            synchronized(Hub.class){
                if(session.equals(hub.generation()))hub.prefs.edit().putBoolean("remember",checked).apply();
            }
        });
        info.addView(remember);
        LinearLayout routes=card(body);
        details=m.box(false);
        disclosure=row(routes,"连接详情  ▾",this::toggleDetails);
        routes.addView(details);details.setVisibility(View.GONE);
        details.addView(address);m.gap(details,6);details.addView(device);
        mode=row(details,"切换线路",this::choose);
        description=m.text("",14,Main.MUTED,false);details.addView(description);
        row(details,"重新检测",()->test(hub.preference(),false));
        sync=row(details,"更新连接配置",this::sync);
        m.line(details);row(details,"更换服务器或重新配对",()->m.pair(LoginPage.Mode.PAIR));
        webLink(m,details);
        LinearLayout data=card(body);
        data.addView(m.text("个人数据与配额",17,Main.INK,true));m.gap(data,7);
        usage=m.text("正在读取用量…",14,Main.MUTED,false);
        data.addView(usage);
        profile=row(data,"在内网网页管理个人数据",()->{
            Uri url=localPage(m);
            if(url==null){m.toast("请连接内网后重新检测");return;}
            try{
                m.startActivity(new Intent(Intent.ACTION_VIEW,url.buildUpon().fragment("profile").build())
                        .addCategory(Intent.CATEGORY_BROWSABLE));
            }catch(RuntimeException e){m.toast("请用浏览器打开 "+url);}
        });
        profile.setVisibility(View.GONE);
        LinearLayout manage=card(body);
        row(manage,"桌面组件与离线检查",m::checks);
        m.line(manage);
        row(manage,"退出当前设备",m::logout).setTextColor(Main.RED);
        m.gap(body,22);
        update();
        test(hub.preference(),false);
    }
    private void toggleDetails(){
        boolean open=details.getVisibility()!=View.VISIBLE;
        details.setVisibility(open?View.VISIBLE:View.GONE);
        disclosure.setText(open?"连接详情  ▴":"连接详情  ▾");
    }

    static String describeQuota(JSONObject budget){
        if(budget==null)return "在内网网页用阅读账号登录，可导出自己的订阅和文章。";
        JSONObject used=budget.optJSONObject("used"),limits=budget.optJSONObject("limits");
        if(used==null||limits==null)return "暂时无法读取用量";
        StringBuilder text=new StringBuilder();
        String[] keys={"sources","items","mib","fetches"};
        String[] names={"启用订阅","文章","数据库（MiB）","近一小时抓取"};
        for(int i=0;i<keys.length;i++){
            int n=used.optInt(keys[i],-1),cap=limits.optInt(keys[i],-1);
            if(n<0||cap<1)return "暂时无法读取用量";
            text.append(names[i]).append("  ").append(n).append(" / ").append(cap).append("\n");
        }
        int total=budget.optInt("total_sources",-1),cap=budget.optInt("source_cap",-1);
        if(total>=0&&cap>0){
            text.append("来源总数（含归档）  ").append(total).append(" / ").append(cap).append("\n");
            if(total>=cap)text.append("总名额已满，归档仍占名额。\n");
        }
        if(used.optInt("sources")>=limits.optInt("sources"))text.append("新增前请暂停其他订阅或申请提高配额。\n");
        if(used.optInt("items")>=limits.optInt("items")||used.optInt("mib")>=limits.optInt("mib"))
            text.append("文章或空间已达上限，归档不会清理历史，请联系管理员。\n");
        if(used.optInt("fetches")>=limits.optInt("fetches")){
            long reset=budget.optLong("reset_at");
            text.append("抓取次数已满").append(reset>0?"，下次释放 "+Main.stamp(reset):"，请稍后重试").append("。\n");
        }
        return text.append("可在内网网页导出数据或申请注销。").toString();
    }

    private void update(){
        account.setText(hub.account().isEmpty()?"旧配对，待服务器确认":hub.account());
        int value=hub.preference();
        mode.setText("切换线路   ·   "+(value==Hub.AUTO?"自动选择":LABELS[value]));
        description.setText(value==Hub.AUTO?"按可用配置依次尝试内网、IPv6 和备用线路。":"已固定线路。选择「自动选择」可恢复自动切换。");
        sync.setText(hub.routesDisabled()?"恢复自动切换":"更新连接配置");
    }

    static String routeNotice(String state,boolean localOnly,int preference,boolean ready){
        if(localOnly)return "此设备仅用内网。可在连接详情恢复自动切换。";
        if("disabled".equals(state))return "此设备的远程访问已关闭，请在网页核对设备权限。";
        if("unconfigured".equals(state))return "此服务器未配置公网入口。";
        if("changed".equals(state))return "服务器线路已变更，请在内网核对设备权限并更新配置。";
        if("expired".equals(state))return "线路凭据已过期，请重新登录或在内网更新连接配置。";
        if("custom".equals(state))return "远程仅能阅读为此设备选定的订阅。";
        if("pending".equals(state))return "尚未取得远程授权，请核对设备权限或用阅读账号登录。";
        if(preference==RoutePolicy.LAN)return "已固定内网。可在连接详情选择自动切换。";
        if(!ready)return "手机尚无可用的远程配置，详情中可在内网更新。";
        return "";
    }
    private void explain(String message){
        notice.setText(message);notice.setVisibility(message.isEmpty()?View.GONE:View.VISIBLE);
    }

    private void choose(){
        m.async(()->new JSONObject().put("addresses",new org.json.JSONArray(java.util.Arrays.asList(hub.addresses()))),r->{
            org.json.JSONArray urls=r.getJSONArray("addresses");
            String[] labels=new String[urls.length()+1];
            labels[0]="自动选择（推荐）";
            for(int i=0;i<urls.length();i++)labels[i+1]=LABELS[i]+"\n"+urls.getString(i);
            m.sessionDialog=new AlertDialog.Builder(m).setTitle("切换线路")
                    .setSingleChoiceItems(labels,hub.preference()+1,(dialog,which)->{
                        dialog.dismiss();
                        if(which==0&&hub.routesDisabled())sync();
                        else test(which-1,true);
                    }).setNegativeButton("取消",null)
                    .setNeutralButton("其他地址", (d,i)->m.pair()).show();
        },e->m.toast("无法读取已保存的线路，请重新登录或更新配置"));
    }
    private void busy(boolean value){for(View v:controls)v.setEnabled(!value);}
    private void test(int choice,boolean save){
        busy(true);explain("");route.setText("");
        profile.setVisibility(View.GONE);
        status.setText("正在检查连接…");status.setTextColor(Main.GREEN);
        m.async(()->{
            JSONObject r=hub.inspectRoute(choice,save);
            String[] urls=hub.addresses();
            return r.put("address",urls[r.getInt("line")]);
        },r->{
            busy(false);update();
            int line=r.getInt("line");
            status.setText("已连接 · "+(hub.preference()==Hub.AUTO?"自动":"固定"));status.setTextColor(Main.GREEN);
            route.setText(LABELS[line]);
            String state=r.optString("route_state",hub.routesEnabled()&&!hub.prefs.getBoolean("followAll",false)?"custom":"");
            explain(routeNotice(state,hub.routesDisabled(),hub.preference(),hub.routesEnabled()));
            long expiry=r.optLong("route_expires");
            if(expiry>0&&("follow".equals(state)||"custom".equals(state)))description.append("\n线路凭据有效至 "+Main.stamp(expiry));
            sync.setVisibility(!hub.routesDisabled()&&("disabled".equals(state)||"unconfigured".equals(state))?View.GONE:View.VISIBLE);
            address.setText(r.getString("address"));
            device.setText("设备编号  "+r.getString("id"));
            usage.setText(describeQuota(r.optJSONObject("quota")));
            if(line==RoutePolicy.LAN&&localPage(m)!=null)profile.setVisibility(View.VISIBLE);
            else if(line!=RoutePolicy.LAN&&r.has("quota"))usage.append("\n个人数据管理仅限内网网页。");
            if(save) m.toast("已切换，账号与阅读记录保留");
        },e->{
            busy(false);update();status.setTextColor(Main.RED);
            status.setText(save?"未切换，已保留原设置":"连接暂不可用");
            explain(Hub.message(e));
            usage.setText("用量暂不可用，请重新检测。");
        });
    }
    private void sync(){
        busy(true);
        m.async(()->{
            boolean disabled=hub.routesDisabled();
            if(disabled)hub.enableRoutes();
            try{hub.syncRoutes();}
            catch(Exception error){
                if(disabled)hub.disableRoutes();
                throw error;
            }
            return new JSONObject();
        },r->{
            m.toast(hub.routesEnabled()?"已更新连接配置":"尚无可用的远程配置");
            show(m);
        },e->{
            busy(false);m.toast("更新配置需要内网。"+Hub.message(e));
        });
    }
}
