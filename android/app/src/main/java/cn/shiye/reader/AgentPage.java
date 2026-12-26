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
    private final LinearLayout list,intro;
    private boolean remoteDelivery;
    private TextView create;
    private final TextView route;
    private boolean available=true,management,controls,expanded;
    private static final int[] HOURS={0,24,48,72,168};

    static void show(Main m){new AgentPage(m).load();}
    private AgentPage(Main m){
        super(m,"agent","我的投递");
        intro=card("");
        intro.setBackground(m.round(MINT,16));
        route=m.text("首次收到文章后，栏目会出现在订阅源里。",14,MUTED,false);
        route.setTag("agentRoute");intro.addView(route);
        body.addView(notice);
        list=m.box(false);body.addView(list);
    }
    private void load(){
        busy=true;intro.setVisibility(View.VISIBLE);route.setText("");list.removeAllViews();message("正在读取授权…",false);
        m.async(()->request("grants",null),result->{
            JSONArray rows=result.getJSONArray("grants");
            available=!"unavailable".equals(result.optString("delivery_mode"));
            remoteDelivery=isRemote(result);
            route.setText(available?(remoteDelivery?
                    "可通过公网加密投递。请把授权配置交给可信助手。":
                    "本次生成内网投递地址，请交给能连接该地址的助手。"):
                    "当前线路无法投递，暂不能创建授权或更换密钥。已有授权仍可撤销。");
            management=Boolean.TRUE.equals(result.opt("management"));
            controls=management&&Boolean.TRUE.equals(result.opt("delivery_controls"));
            entries.clear();
            JSONArray sites=result.optJSONArray("site_channels");
            if(management&&sites!=null)for(int i=0;i<sites.length();i++)
                entries.add(siteRow(sites.getJSONObject(i)));
            for(int i=0;i<rows.length();i++)entries.add(publicRow(rows.getJSONObject(i)));
            busy=false;render();message("",false);
        },error->{
            busy=false;
            String reason=error instanceof Hub.Problem p?switch(p.status){
                case 401 -> "登录已失效，请重新登录阅读账号。";
                case 403 -> "当前账号或连接没有管理投递授权的权限。";
                case 404,405,501 -> "本站未提供投递授权接口，请核对 Hub 版本。";
                default -> "服务暂时无法读取授权，请稍后重试。";
            }:error instanceof JSONException?"无法识别投递授权数据，请核对 Hub 版本。":
                    "暂时无法连接 Hub，恢复连接后可重新加载授权。";
            route.setText(reason);
            message(error instanceof Hub.Problem||error instanceof JSONException?"":Hub.message(error),true);
            list.addView(m.action("重新加载",this::load));
        });
    }
    private static final String[] CHANNEL_FIELDS={"agent","task","name","article_count",
            "last_delivery","overdue","remind_hours","source_enabled","source_id"};
    private JSONObject siteRow(JSONObject raw) throws JSONException {
        // 站点行仅保留收件与显示信息，不接受个人授权 id 或授权状态。
        JSONObject row=new JSONObject(raw,CHANNEL_FIELDS);
        if(controls)row.put("widget",raw.getBoolean("widget"));
        return row;
    }
    private String sourceId(JSONObject row){
        long id=controls&&!row.isNull("source_id")?row.optLong("source_id"):0;
        return id>0?Long.toString(id):"";
    }
    private JSONObject publicRow(JSONObject raw) throws JSONException {
        String state=management?raw.getString("state"):raw.getBoolean("active")?"active":"revoked";
        if(!"active".equals(state)&&!"paused".equals(state)&&!"revoked".equals(state))
            throw new JSONException("invalid grant state");
        return new JSONObject(raw,CHANNEL_FIELDS).put("id",raw.getString("id"))
                .put("widget",raw.getBoolean("widget")).put("state",state);
    }
    private void render(){
        list.removeAllViews();
        int total=0,late=0;
        for(JSONObject row:entries)if(!"revoked".equals(row.optString("state"))){
            total++;if(row.optBoolean("overdue"))late++;
        }
        boolean guide=!available||total==0;
        intro.setVisibility(guide?View.VISIBLE:View.GONE);
        if(guide)m.gap(list,12);
        LinearLayout header=m.box(true);list.addView(header);
        LinearLayout summary=m.box(false);
        TextView account=m.text(hub.account(),16,INK,true);
        account.setSingleLine();account.setEllipsize(android.text.TextUtils.TruncateAt.END);
        summary.addView(account);
        summary.addView(m.text(total+" 个栏目"+(late>0?"  ·  "+late+" 个超期":"  ·  按收件时间"),13,late>0?RED:MUTED,false));
        m.fill(header,summary);
        create=m.primary("创建授权",()->edit(null,"create"));header.addView(create);
        create.setEnabled(available);m.gap(list,4);
        entries.sort(Comparator.comparingLong((JSONObject row)->row.optLong("last_delivery")).reversed());
        int revoked=0;
        for(JSONObject row:entries){
            if("revoked".equals(row.optString("state")))revoked++;
            else channel(row);
        }
        if(entries.size()==revoked)details(list,"暂无投递。创建授权后，助手可以向指定栏目发送文章。");
        if(revoked>0){
            if(management){
                list.addView(m.action((expanded?"收起":"展开")+"已撤销（"+revoked+"）",()->{
                    if(!busy){expanded=!expanded;render();}
                }));
                if(expanded)for(JSONObject row:entries)if("revoked".equals(row.optString("state"))){
                    LinearLayout panel=channel(row);
                    TextView renew=m.action("重新授权",()->edit(row,"reauthorize"));
                    renew.setEnabled(available);panel.addView(renew);
                }
            }else details(list,revoked+" 项已撤销，已收文章仍然保留。");
        }
        details(list,"更改密码、停用或注销账号会撤销个人投递授权。");
    }
    private LinearLayout channel(JSONObject row){
        boolean site=!row.has("id"),enabled=row.optBoolean("source_enabled",true);
        String state=row.optString("state"),source=sourceId(row);
        boolean revoked="revoked".equals(state),paused="paused".equals(state);
        m.gap(list,10);
        LinearLayout panel=m.box(false);panel.setBackground(m.round(0xffffffff,16));
        m.pad(panel,16,12);list.addView(panel);
        panel.addView(m.text(row.optString("name"),17,INK,true));
        String status=site?(enabled?"站点  ·  来源已启用":"站点  ·  来源已停用"):
                "个人  ·  "+(revoked?"已撤销":paused?"已暂停":"授权生效中")+(enabled?"":"  ·  来源已停用");
        if(row.has("widget")&&!revoked)status+=row.optBoolean("widget")?"  ·  桌面可见":"  ·  桌面隐藏";
        details(panel,status);
        if(management){
            long last=row.optLong("last_delivery");
            String date=last>0?Main.stamp(last)+" 收件":"尚未收件";
            details(panel,row.optInt("article_count")+" 篇  ·  "+date);
            if(row.optBoolean("overdue"))panel.addView(m.text("已超期  ·  超过 "+row.optInt("remind_hours")+" 小时未收件",14,RED,true));
        }
        if(revoked)details(panel,row.optString("agent")+" / "+row.optString("task"));
        LinearLayout actions=m.box(true);panel.addView(actions);
        if(!source.isEmpty())m.fill(actions,m.action("阅读",()->{if(active()&&!busy)m.readDelivery(source);}));
        if(revoked)return panel;
        LinearLayout more=m.box(false);more.setVisibility(View.GONE);panel.addView(more);
        TextView toggle=m.text("更多",15,GREEN,true);
        toggle.setGravity(Gravity.CENTER);toggle.setMinHeight(m.dp(48));
        toggle.setOnClickListener(v->{
            boolean open=more.getVisibility()!=View.VISIBLE;
            if(open&&more.getChildCount()==0)options(more,row,source);
            more.setVisibility(open?View.VISIBLE:View.GONE);
            toggle.setText(open?"收起":"更多");
        });
        m.fill(actions,toggle);
        return panel;
    }
    private void options(LinearLayout panel,JSONObject row,String source){
        boolean site=!row.has("id"),paused="paused".equals(row.optString("state"));
        m.line(panel);
        details(panel,"助手 "+row.optString("agent")+"  ·  任务 "+row.optString("task"));
        if(site)details(panel,"站点授权由管理员维护，来源开关仅反映本站设置。"+(source.isEmpty()?"当前 Hub 仅支持查看。":""));
        if(management){
            int hours=row.optInt("remind_hours",48);
            details(panel,hours==0?"超期提醒已关闭":"超过 "+hours+" 小时未收件时提示"+(paused||!row.optBoolean("source_enabled",true)?"（暂不提醒）":""));
        }
        if(!source.isEmpty())panel.addView(m.action("编辑来源",()->{if(active()&&!busy)m.editDelivery(source);}));
        if(site&&source.isEmpty())return;
        if(!paused||controls){
            boolean visible=row.optBoolean("widget");
            panel.addView(m.action(visible?"关闭桌面展示":"允许桌面展示",()->edit(row,visible?"widget_off":"widget_on")));
        }
        if(management)panel.addView(m.action("超期提醒",()->edit(row,"reminder")));
        if(site)return;
        m.line(panel);
        if(management)panel.addView(m.action(paused?"恢复":"暂停",()->edit(row,paused?"resume":"pause")));
        if(!paused){
            TextView rotate=m.action("更换密钥",()->edit(row,"rotate"));
            rotate.setEnabled(available);panel.addView(rotate);
        }
        TextView revoke=m.action("撤销授权",()->edit(row,"revoke"));
        revoke.setTextColor(RED);panel.addView(revoke);
    }
    private void edit(JSONObject row,String action){
        if(!active()||busy)return;
        boolean adding=row==null,site=!adding&&!row.has("id");
        if(site&&(sourceId(row).isEmpty()||!Arrays.asList("widget_on","widget_off","reminder").contains(action)))return;
        String title=switch(action){
            case "widget_on" -> "允许桌面展示";
            case "widget_off" -> "关闭桌面展示";
            case "revoke" -> "撤销授权";
            case "rotate" -> "更换密钥";
            case "pause" -> "暂停投递";
            case "resume" -> "恢复投递";
            case "reauthorize" -> "重新授权";
            case "reminder" -> "超期提醒";
            default -> "创建授权";
        };
        LinearLayout form=m.box(false);
        if(adding)details(form,(remoteDelivery?"可通过公网加密投递。":"助手需能访问本次生成的内网地址。")+
                "助手只能向指定栏目投递，不能读取你的订阅和文章。");
        else{
            form.addView(m.text(row.optString("name"),16,INK,true));
            details(form,row.optString("agent")+" / "+row.optString("task"));
            if(management&&"revoke".equals(action))
                details(form,"已收 "+row.optInt("article_count")+" 篇。之后可在已撤销列表中重新授权，续接此栏目。");
        }
        details(form,switch(action){
            case "widget_on" -> "桌面组件可能显示私人标题和简讯，旁人也能看到。";
            case "widget_off" -> "不影响投递。本机会清空组件缓存并重新加载，其他设备需等待同步。";
            case "revoke" -> "撤销后，此栏目的旧密钥永久失效，停止新投递并关闭桌面展示。已收文章保留。"+
                    (management?"若只是暂时停收，建议使用暂停功能。":"");
            case "pause" -> "暂停接收新投递，保留历史文章、桌面设置和原密钥。请同步暂停助手，暂停期间未送达的批次需在发送端复核。";
            case "resume" -> "恢复后助手可用原密钥继续投递。请确认助手也已恢复，暂停期间未送达的批次需在发送端复核。";
            case "reauthorize" -> "签发新密钥，续接原栏目并保留历史文章。"+(controls?"恢复原桌面设置，曾允许展示时历史标题也可能显示。":"")+"旧密钥永久失效。请把新配置交给助手，未送达批次请在发送端复核。";
            case "reminder" -> "超过所选时间未收到投递时，在「我的投递」提示。"+(site?"":"新授权从创建时计时。")+"超期不一定代表任务失败。";
            case "rotate" -> "旧密钥立即失效，需要把新配置重新交给助手。";
            default -> "填写栏目名称即可，助手和任务标识已自动生成。"+
                    (controls?"默认允许桌面组件展示标题和简讯，旁人也可能看到。":"当前 Hub 新建栏目默认不在桌面展示。");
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
        RadioGroup choices=new RadioGroup(m);
        if("reminder".equals(action)){
            for(int hours:HOURS){
                RadioButton choice=new RadioButton(m);choice.setId(View.generateViewId());
                choice.setText(hours==0?"关闭":hours+" 小时");choice.setTag(hours);
                choice.setMinHeight(m.dp(44));choices.addView(choice);
                if(hours==row.optInt("remind_hours",48))choices.check(choice.getId());
            }
            form.addView(choices);
        }
        boolean issuing=adding||"rotate".equals(action)||"reauthorize".equals(action);
        boolean sensitive=issuing||"pause".equals(action)||"resume".equals(action)||(!site&&"reminder".equals(action));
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
            View choice=choices.findViewById(choices.getCheckedRadioButtonId());
            Integer hours=choice==null?null:(Integer)choice.getTag();
            if("reminder".equals(action)&&hours==null){m.toast("请选择提醒间隔");return;}
            String password=sensitive?secret.getText().toString():null;
            if(sensitive)secret.setText("");
            dialog.dismiss();
            busy=true;create.setEnabled(false);message("正在保存…",false);
            String path=adding?"grants":site?"site-channels/"+sourceId(row):"grants/"+row.optString("id");
            m.async(()->{
                JSONObject body=new JSONObject();
                if(sensitive)body.put("password",password);
                if(adding)body.put("name",heading).put("agent",sender).put("task",job);
                else body.put("action",action);
                if(hours!=null)body.put("hours",hours);
                JSONObject reply=request(path,body);
                // 即使已经离开授权页，成功收回的展示权限也要立即在本机生效。
                if("widget_off".equals(action)||"revoke".equals(action))Shelf.hidePrivate(hub,session);
                return reply;
            },result->{
                busy=false;
                JSONObject saved=site?siteRow(result):publicRow(result);
                entries.remove(row);entries.add(0,saved);render();
                message(adding?"已创建授权":title+"成功",false);
                if(issuing)offer(result);
                else if("widget_on".equals(action))Shelf.refresh(m);
            },e->{
                busy=false;create.setEnabled(available);
                String error=Hub.message(e);
                if("reauthorize".equals(action)&&e instanceof Hub.Problem p&&p.status==409)
                    error="无法重新授权，请检查同名栏目、已有任务授权及授权数量上限。";
                message(error,true);m.toast(error);
            });
        });
    }
    private static boolean valid(String id){return id.matches("[a-z][a-z0-9_-]{0,47}");}

    private static String remote(JSONObject row,String field){
        JSONObject connection=row.optJSONObject("connection");
        return row.optString(field,connection==null?"":connection.optString(field));
    }
    private static boolean isRemote(JSONObject row){
        return row.has("delivery_mode")?"remote".equals(row.optString("delivery_mode")):
                !remote(row,"remote_origin").isEmpty();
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
    private static boolean privateAddress(String address){
        try{
            java.net.URI u=new java.net.URI(address).parseServerAuthority();
            String host=u.getHost();
            int port=u.getPort();
            if(host==null||port==0||port>65535||!("https".equals(u.getScheme())||
                    ("http".equals(u.getScheme())&&port>0)))return false;
            String[] parts=host.split("\\.");
            if(parts.length!=4||!address.equals(u.getScheme()+"://"+host+(port<0?"":":"+port)))return false;
            for(String part:parts)if(!part.matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(part)>255)return false;
            return host.startsWith("10.")||host.startsWith("192.168.")||host.equals("127.0.0.1")||
                    parts[0].equals("172")&&Integer.parseInt(parts[1])>=16&&Integer.parseInt(parts[1])<=31;
        }catch(java.net.URISyntaxException e){return false;}
    }

    // 只允许协议规定的字段进入 Agent 指令。栏目名和正文均不参与指令拼接。
    static String instructions(JSONObject row) throws JSONException {
        JSONObject input=row.getJSONObject("connection");
        String id=row.getString("id"),agent=row.getString("agent"),task=row.getString("task");
        String origin=input.getString("origin"),endpoint=row.getString("endpoint");
        boolean legacy=!row.has("delivery_mode");
        String mode=row.optString("delivery_mode"),digest=row.optString("kit_sha256");
        String direct=legacy?remote(row,"remote_origin"):input.optString("remote_origin");
        String backup=legacy?remote(row,"remote_backup"):"";
        boolean external=!direct.isEmpty(),plain=origin.startsWith("http://");
        String key=row.getString("key"),cert=input.optString("certificate"),hash=input.optString("sha256");
        if(!legacy&&(!digest.matches("[a-f0-9]{64}")||
                !(external?"remote".equals(mode)&&origin.equals(direct):"lan".equals(mode))))
            throw new JSONException("invalid delivery route");
        boolean trusted=plain?!external&&!legacy&&cert.isEmpty()&&hash.isEmpty():
                cert.matches("[A-Za-z0-9+/]+={0,2}")&&hash.matches("[a-f0-9]{64}");
        if(!valid(agent)||!valid(task)||!id.matches("[a-f0-9]{32}")||!key.matches("[a-f0-9]{64}")||
                !"shiye-1".equals(input.getString("format"))||!trusted||
                !privateAddress(origin)&&!(external&&publicAddress(origin))||
                external&&!publicAddress(direct)||!backup.isEmpty()&&(!external||!publicAddress(backup)||backup.equals(direct))||
                !endpoint.equals(origin+"/inbox/v1/submit"))throw new JSONException("invalid grant");
        JSONObject grant=new JSONObject().put("kind","shiye-personal-v1").put("endpoint",endpoint)
                .put("agent",agent).put("task",task).put("grant",id).put("key",key);
        JSONObject config=new JSONObject().put("format","shiye-1").put("origin",origin)
                .put("certificate",cert).put("sha256",hash);
        if(external)config.put("remote_origin",direct);
        if(!backup.isEmpty())config.put("remote_backup",backup);
        String folder="../shiye-private/"+id+"/";
        String kit=legacy?"请向站点管理员索取匹配的投递工具和示例，按随包说明操作。":
                "下载本站工具包 "+origin+"/api/v1/agent-kit.zip ，不携带密钥或登录信息，不跟随重定向。"+
                (plain?"仅在可信内网使用明文 HTTP。":external?"":"用 hub.json 的 certificate（Base64 DER）核验证书。")+
                "解压前核对 ZIP 的 SHA-256 为 "+digest+"，不符即停止。解压后在工具目录阅读 README.md。";
        return "请接入拾页个人投递，使用 Python 3.11+。"+(external?"使用 --remote 加密投递，实际请求 "+origin+"/api/v1/deliver，勿直接向公网提交明文。":"请使用可访问本站内网的主机。")+
                "只把以下配置保存在 "+folder+"（仅本人可读写，Linux 文件权限 600），不要公开或转发密钥。\n"+
                "grant.json\n"+grant+"\nhub.json\n"+config+"\n"+
                kit+"\n按"+(legacy?"随包示例":" sample.json")+" 在配置目录生成 report.json，agent_id="+agent+"，task_id="+task+
                "。先复核发送端旧队列中未送达的批次，重试不改原批次。每次新试投使用虚构内容、新的 batch_id 和新的条目 id，勿复用示例 sample-001。请反馈回执。\n"+
                "python -B agent_sender.py "+(external?"--remote ":"")+"--personal-profile "+folder+"grant.json --hub-config "+folder+"hub.json "+
                "--queue "+folder+"daily.sqlite --input "+folder+"report.json";
    }
    private void offer(JSONObject result){
        String fallback="已保存授权。如需重新取得配置，请更换密钥。";
        if(!m.hasWindowFocus()){message(fallback,false);return;}
        String[] pending=new String[1];
        try{pending[0]=instructions(result);}
        catch(JSONException invalid){message(fallback,true);return;}
        String site=result.optJSONObject("connection").optString("origin");
        AlertDialog d=new AlertDialog.Builder(m).setTitle("投递配置已生成")
                .setMessage("投递站点："+site+"\n\n"+(isRemote(result)?"已包含公网加密投递说明。":result.optString("endpoint").startsWith("http://")?
                        "本次使用明文 HTTP，仅限可信内网。":"当前需从内网投递。")+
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
