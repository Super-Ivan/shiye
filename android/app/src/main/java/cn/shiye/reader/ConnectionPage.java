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
    private TextView status,address,device,mode,description,account,usage,profile;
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
        m.gap(info,5);info.addView(status);m.gap(info,7);info.addView(address);m.gap(info,5);
        account=m.text("",16,Main.INK,true);
        info.addView(account);m.gap(info,5);info.addView(device);m.gap(info,6);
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
        mode=row(routes,"切换线路",this::choose);
        description=m.text("",14,Main.MUTED,false);
        routes.addView(description);m.gap(routes,12);m.line(routes);
        row(routes,"重新检测",()->test(hub.preference(),false));
        LinearLayout access=card(body);
        int count=hub.prefs.getInt("routeCount",-1);
        access.addView(m.text("外出阅读",17,Main.INK,true));m.gap(access,7);
        boolean follow=hub.routesEnabled()&&hub.prefs.getBoolean("followAll",false);
        String text=follow?"与账号订阅保持一致，新增订阅也会同步。":hub.routesEnabled()?
                (count<0?"已开通":"已开通 "+count+" 个订阅")+"，当前使用自定义范围。":
                "请连接内网后同步一次。管理员明确关闭的设备需在内网管理页恢复。";
        access.addView(m.text(text,14,Main.MUTED,false));m.gap(access,10);
        TextView sync=m.action(hub.routesDisabled()?"恢复自动切换":"同步线路",this::sync);
        access.addView(sync);controls.add(sync);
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
        row(manage,"更换服务器或重新配对",()->m.pair(LoginPage.Mode.PAIR));
        m.line(manage);
        row(manage,"连接与桌面检查",m::checks);
        m.line(manage);
        webLink(m,manage);
        row(manage,"退出当前设备",m::logout).setTextColor(Main.RED);
        m.gap(body,22);
        update();
        test(hub.preference(),false);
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
        if(budget.optBoolean("blocked"))text.append("抓取暂停。请等待额度恢复或联系管理员。\n");
        return text.append("可在内网网页导出数据或申请注销。").toString();
    }

    private void update(){
        account.setText("当前账号  "+(hub.account().isEmpty()?"旧配对，待服务器确认":hub.account()));
        int value=hub.preference();
        mode.setText("切换线路   ·   "+(value==Hub.AUTO?"自动选择":LABELS[value]));
        description.setText(value==Hub.AUTO?(hub.routesEnabled()?"内网优先，其次 IPv6，最后使用备用域名。":"当前仅连接内网。"):
                "已固定线路。选择「自动选择」可恢复自动切换。");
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
        },e->m.toast("请在内网重新同步授权"));
    }
    private void busy(boolean value){for(View v:controls)v.setEnabled(!value);}
    private void test(int choice,boolean save){
        if(save)busy(true);
        profile.setVisibility(View.GONE);
        status.setText("正在检查连接…");status.setTextColor(Main.GREEN);
        m.async(()->{
            JSONObject r=hub.inspectRoute(choice,save);
            String[] urls=hub.addresses();
            return r.put("address",urls[r.getInt("line")]);
        },r->{
            busy(false);update();
            int line=r.getInt("line");
            status.setText("已连接 · "+LABELS[line]);status.setTextColor(Main.GREEN);
            address.setText(r.getString("address"));
            device.setText("设备编号  "+r.getString("id"));
            usage.setText(describeQuota(r.optJSONObject("quota")));
            if(line==RoutePolicy.LAN&&localPage(m)!=null)profile.setVisibility(View.VISIBLE);
            else usage.append("\n请连接内网后打开 Hub 网页。");
            if(save) m.toast("已切换，账号与阅读记录保留");
        },e->{
            busy(false);update();status.setTextColor(Main.RED);
            status.setText(save?"未切换，已保留原设置":"连接暂不可用");
            address.setText(Hub.message(e));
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
            m.toast(hub.routesEnabled()?"已同步线路":"远程阅读已关闭，请在内网管理页核对");
            show(m);
        },e->{
            busy(false);m.toast("请在内网下重试");
        });
    }
}
