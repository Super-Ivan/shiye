package cn.shiye.reader;

import android.app.AlertDialog;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

import static cn.shiye.reader.ReaderActivity.*;

/** 收件人管理本账号的写入许可。密钥仅在用户要求时复制，绝不写进布局或偏好。 */
final class AgentPage extends AccountPage {
    private static final int LIFETIME=60000;
    private final List<JSONObject> entries=new ArrayList<>();
    private LinearLayout list;
    private TextView create;
    private final TextView route;

    static void show(Main m){new AgentPage(m).load();}
    private AgentPage(Main m){
        super(m,"agent","Agent 投递");
        LinearLayout intro=card("让助手把日报发到这里");
        intro.setBackground(m.round(MINT,16));
        m.gap(intro,7);
        route=m.text("创建授权，复制给可信的 Agent。首次收到文章后，栏目会出现在订阅源里。",14,MUTED,false);
        intro.addView(route);
        details(intro,"助手只能向指定栏目写入，不能读取你的资料。有公开 RSS 地址时可直接添加订阅。");
        body.addView(notice);
        list=m.box(false);body.addView(list);
    }
    private void load(){
        busy=true;list.removeAllViews();message("正在读取授权…",false);
        m.async(()->request("grants",null),result->{
            JSONArray rows=result.getJSONArray("grants");
            route.setText((publicAddress(result.optString("remote_origin"))
                    ?"支持异地加密投递，助手无需连接内网。":"此站点需要助手能访问 Hub 内网。")+
                    "创建授权并复制给可信的 Agent，收到首篇文章后即可在订阅源中查看。");
            entries.clear();
            for(int i=0;i<rows.length();i++)entries.add(publicRow(rows.getJSONObject(i)));
            busy=false;render();message("",false);
        },error->{
            busy=false;
            message(Hub.message(error),true);
            list.addView(m.action("重新加载",this::load));
        });
    }
    private static JSONObject publicRow(JSONObject raw) throws JSONException {
        return new JSONObject().put("id",raw.getString("id")).put("agent",raw.getString("agent"))
                .put("task",raw.getString("task")).put("name",raw.getString("name"))
                .put("widget",raw.getBoolean("widget")).put("active",raw.getBoolean("active"));
    }
    private void render(){
        list.removeAllViews();
        create=m.primary("创建授权",()->edit(null,"create"));list.addView(create);
        m.gap(list,16);
        list.addView(m.text("我的授权  ·  "+hub.account(),15,MUTED,true));
        int revoked=0;
        for(JSONObject row:entries){
            if(!row.optBoolean("active")){revoked++;continue;}
            m.gap(list,10);
            LinearLayout panel=m.box(false);panel.setBackground(m.round(0xffffffff,16));
            m.pad(panel,16,14);list.addView(panel);
            panel.addView(m.text(row.optString("name"),17,INK,true));
            boolean visible=row.optBoolean("widget");
            details(panel,row.optString("agent")+" / "+row.optString("task")+"  ·  "+
                    (visible?"桌面可见":"桌面隐藏"));
            m.gap(panel,8);
            panel.addView(m.action(visible?"关闭桌面展示":"允许桌面展示",
                    ()->edit(row,visible?"widget_off":"widget_on")));
            m.line(panel);
            LinearLayout controls=m.box(true);panel.addView(controls);
            m.fill(controls,m.action("更换密钥",()->edit(row,"rotate")));
            TextView revoke=m.action("撤销授权",()->edit(row,"revoke"));
            revoke.setTextColor(RED);m.fill(controls,revoke);
        }
        if(entries.size()==revoked)details(list,"暂无生效的授权。");
        if(revoked>0)details(list,revoked+" 项已撤销，已收文章仍然保留。");
        details(list,"更改密码、停用或注销账号会撤销个人投递授权。");
    }
    private void edit(JSONObject row,String action){
        if(!active()||busy)return;
        boolean adding=row==null;
        String title=switch(action){
            case "widget_on" -> "允许桌面展示";
            case "widget_off" -> "关闭桌面展示";
            case "revoke" -> "撤销授权";
            case "rotate" -> "更换密钥";
            default -> "创建授权";
        };
        LinearLayout form=m.box(false);
        if(!adding)form.addView(m.text(row.optString("name"),16,INK,true));
        details(form,switch(action){
            case "widget_on" -> "桌面组件可能显示私人标题和简讯，旁人也能看到。";
            case "widget_off" -> "不影响投递。旧简讯可能保留到设备下次同步。";
            case "revoke" -> "立即停止新投递并关闭桌面展示，已有文章保留。";
            case "rotate" -> "旧密钥立即失效，需要把新配置重新交给助手。";
            default -> "填写栏目名称即可，助手和任务标识已自动生成。新栏目默认不在桌面展示。";
        });
        m.gap(form,10);
        EditText name=adding?input(form,"栏目名称，例如每日科技简报"):null;
        LinearLayout ids=m.box(false);
        EditText agent=input(ids,"助手标识"),task=input(ids,"任务标识");
        if(adding){
            agent.setText("assistant");
            task.setText("daily_"+UUID.randomUUID().toString().substring(0,8));
            TextView expand=m.action("自定义标识",()->ids.setVisibility(ids.isShown()?View.GONE:View.VISIBLE));
            form.addView(expand);form.addView(ids);ids.setVisibility(View.GONE);
            details(ids,"以小写字母开头，限 48 位，可含数字、下划线和连字符。");
        }
        boolean sensitive=adding||"rotate".equals(action);
        EditText secret=sensitive?password(form):null;
        AlertDialog dialog=dialog(title,form,adding?"生成配置":title,"revoke".equals(action),()->{if(secret!=null)secret.setText("");});
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!active()||busy)return;
            String heading=adding?name.getText().toString().trim():"";
            String sender=agent.getText().toString().trim(),job=task.getText().toString().trim();
            if(adding){
                if(heading.isEmpty()||heading.codePointCount(0,heading.length())>60){
                    name.setError("请填写 1–60 字的名称");return;
                }
                if(!valid(sender)||!valid(job)){
                    ids.setVisibility(View.VISIBLE);
                    EditText field=valid(sender)?task:agent;
                    field.requestFocus();field.setError("请核对标识格式");return;
                }
            }
            if(sensitive&&secret.length()==0){secret.setError("请输入当前密码");return;}
            String password=sensitive?secret.getText().toString():null;
            if(sensitive)secret.setText("");
            dialog.dismiss();
            busy=true;create.setEnabled(false);message("正在保存…",false);
            String path=adding?"grants":"grants/"+row.optString("id");
            m.async(()->{
                JSONObject body=new JSONObject().put("password",password);
                if(adding)body.put("name",heading).put("agent",sender).put("task",job);
                else body.put("action",action);
                return request(path,body);
            },result->{
                busy=false;
                JSONObject saved=publicRow(result);
                entries.remove(row);entries.add(0,saved);render();
                message(adding?"已创建授权":title+"成功",false);
                if(adding||"rotate".equals(action))offer(result);
                else Shelf.refresh(m);
            },e->{
                busy=false;create.setEnabled(true);
                message(Hub.message(e),true);m.toast(Hub.message(e));
            });
        });
    }
    private static boolean valid(String id){return id.matches("[a-z][a-z0-9_-]{0,47}");}

    private static String remote(JSONObject row,String field){
        JSONObject connection=row.optJSONObject("connection");
        return row.optString(field,connection==null?"":connection.optString(field));
    }
    private static boolean publicAddress(String address){
        try{
            java.net.URI u=new java.net.URI(address).parseServerAuthority();
            int port=u.getPort();
            String host=u.getHost();
            return host!=null&&host.length()<=253&&host.matches("[a-z0-9.-]+\\.[a-z]{2,63}")&&
                    port!=0&&port!=443&&port<=65535&&address.equals("https://"+host+(port<0?"":":"+port));
        }catch(java.net.URISyntaxException e){return false;}
    }

    // 只允许协议规定的字段进入 Agent 指令。栏目名和正文均不参与指令拼接。
    static String instructions(JSONObject row) throws JSONException {
        JSONObject input=row.getJSONObject("connection");
        String id=row.getString("id"),agent=row.getString("agent"),task=row.getString("task");
        String origin=input.getString("origin"),endpoint=row.getString("endpoint");
        String direct=remote(row,"remote_origin"),backup=remote(row,"remote_backup");
        boolean external=!direct.isEmpty();
        String key=row.getString("key"),cert=input.getString("certificate"),hash=input.getString("sha256");
        if(!valid(agent)||!valid(task)||!id.matches("[a-f0-9]{32}")||!key.matches("[a-f0-9]{64}")||
                !"shiye-1".equals(input.getString("format"))||!cert.matches("[A-Za-z0-9+/]+=*")||
                !hash.matches("[a-f0-9]{64}")||
                !origin.matches("https://[0-9.]+(:[0-9]{1,5})?")&&!(external&&publicAddress(origin))||
                external&&!publicAddress(direct)||!backup.isEmpty()&&(!external||!publicAddress(backup)||backup.equals(direct))||
                !endpoint.equals(origin+"/inbox/v1/submit"))throw new JSONException("invalid grant");
        JSONObject grant=new JSONObject().put("kind","shiye-personal-v1").put("endpoint",endpoint)
                .put("agent",agent).put("task",task).put("grant",id).put("key",key);
        JSONObject config=new JSONObject().put("format","shiye-1").put("origin",origin)
                .put("certificate",cert).put("sha256",hash);
        if(external)config.put("remote_origin",direct);
        if(!backup.isEmpty())config.put("remote_backup",backup);
        String folder="../shiye-private/"+id+"/";
        return "请接入拾页个人投递。"+(external?"优先使用 --remote 加密投递，无需访问内网。":"请使用可访问 Hub 内网的主机。")+
                "先核对站点和证书指纹，用虚构内容试投并反馈回执。不要公开或转发密钥。\n"+
                "使用 Python 3.11+ 和匹配的拾页仓库 https://github.com/Super-Ivan/shiye 。"+
                "从仓库根目录操作，参考 docs/Agent接入指南.md，将以下文件保存在仓库外的 "+folder+
                "（仅本人可读写，Linux 文件权限 600）。\n"+
                "grant.json\n"+grant+"\nhub.json\n"+config+"\n"+
                "按 docs/Agent投递示例.json 在同目录生成 report.json，agent_id="+agent+"，task_id="+task+
                "，每批使用唯一 batch_id，重试不改原批次。\n"+
                "python -B server/agent_sender.py "+(external?"--remote ":"")+"--personal-profile "+folder+"grant.json --hub-config "+folder+"hub.json "+
                "--queue "+folder+"daily.sqlite --input "+folder+"report.json";
    }
    private void offer(JSONObject result){
        String fallback="已保存授权。如需重新取得配置，请更换密钥。";
        if(!m.hasWindowFocus()){message(fallback,false);return;}
        String[] pending=new String[1];
        try{pending[0]=instructions(result);}
        catch(JSONException invalid){message(fallback,true);return;}
        AlertDialog d=new AlertDialog.Builder(m).setTitle("投递配置已生成")
                .setMessage((remote(result,"remote_origin").isEmpty()?"当前需从内网投递。":"已包含异地加密投递说明。")+
                        "配置含专用密钥，60 秒内可复制一次。只交给可信助手，请留意剪贴板同步。")
                .setNegativeButton("关闭",null)
                .setPositiveButton("复制给 Agent",null).create();
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        m.sessionDialog=d;
        Runnable expire=d::dismiss;
        Handler main=new Handler(Looper.getMainLooper());
        d.setOnDismissListener(ignored->{
            pending[0]=null;main.removeCallbacks(expire);
            if(m.sessionDialog==d)m.sessionDialog=null;
        });
        d.show();main.postDelayed(expire,LIFETIME);
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!active()||pending[0]==null)return;
            if(copy(m,pending[0])){
                d.dismiss();message("已复制接入说明与配置，请私下交给可信助手。",false);
            }else m.toast("复制失败，请检查剪贴板权限");
        });
    }

    private static boolean copy(Context context,String value){
        try{
            ClipboardManager clipboard=context.getSystemService(ClipboardManager.class);
            String label="拾页个人投递-"+UUID.randomUUID();
            ClipData clip=ClipData.newPlainText(label,value);
            PersistableBundle extra=new PersistableBundle();
            extra.putBoolean("android.content.extra.IS_SENSITIVE",true);
            clip.getDescription().setExtras(extra);
            clipboard.setPrimaryClip(clip);
            new Handler(Looper.getMainLooper()).postDelayed(()->{
                try{
                    ClipDescription current=clipboard.getPrimaryClipDescription();
                    if(current!=null&&label.contentEquals(current.getLabel())){
                        if(Build.VERSION.SDK_INT>=28)clipboard.clearPrimaryClip();
                        else clipboard.setPrimaryClip(ClipData.newPlainText("",""));
                    }
                }catch(RuntimeException ignored){}
            },LIFETIME);
            return true;
        }catch(RuntimeException denied){return false;}
    }
}
