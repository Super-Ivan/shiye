package cn.shiye.reader;

import android.app.AlertDialog;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import android.text.*;
import org.json.*;
import java.util.*;

/** 来源类型由订阅方式决定。个人分组只改标签，不改变订阅方式。 */
final class SourceGroups {
    final Main m;
    final List<JSONObject> active=new ArrayList<>(),archived=new ArrayList<>();
    final Map<String,List<JSONObject>> types=new TreeMap<>();
    final Set<String> readOnlyGroups=new HashSet<>();
    final String version;
    final int agentOverdue;
    final DiscoverPage discovery;
    final Runnable updateValidation;
    boolean discovering;
    int enabled,failures;
    boolean failedOnly;
    LinearLayout area;

    SourceGroups(Main main,JSONObject response,SourceValidation validation) throws JSONException {
        m=main;this.updateValidation=validation::update;
        // 旧 Hub 的远程版本只覆盖订阅，不能据此提交整个混合组。
        String accountVersion=response.optString("account_group_version");
        boolean fullAccount=response.optBoolean("account_read")&&!accountVersion.isEmpty();
        version=fullAccount?accountVersion:response.optString("group_version");
        agentOverdue=response.optInt("agent_overdue");
        m.sourceLabels.clear();
        JSONArray groups=response.optJSONArray("groups");
        if(groups!=null)for(int i=0;i<groups.length();i++)m.sourceLabels.add(groups.getString(i));
        JSONArray locked=response.optJSONArray("read_only_groups");
        if(!fullAccount&&locked!=null)for(int i=0;i<locked.length();i++)readOnlyGroups.add(locked.getString(i));
        JSONArray rows=response.getJSONArray("sources");
        for(int i=0;i<rows.length();i++){
            JSONObject x=rows.getJSONObject(i);
            if(fullAccount)x.remove("read_only");
            if(!x.optString("label").isEmpty()){
                m.sourceLabels.add(x.optString("label"));
                if(x.optBoolean("read_only"))readOnlyGroups.add(x.optString("label"));
            }
            if(x.optBoolean("archived")){archived.add(x);continue;}
            active.add(x);
            if(x.optBoolean("enabled"))enabled++;
            if(failed(x))failures++;
            types.computeIfAbsent(type(x),k->new ArrayList<>()).add(x);
        }
        if(!types.containsKey(m.sourceFilter))m.sourceFilter="";
        discovery=Boolean.TRUE.equals(response.opt("supports_discovery"))&&
                response.optBoolean("manage",!Hub.remoteResult(response))?new DiscoverPage(m,readOnlyGroups,validation):null;
    }
    static boolean failed(JSONObject x){return SourceStatus.failed(x);}
    static String type(JSONObject x){
        if("agent".equals(x.optString("category")))return "Agent 投递";
        int i=Arrays.asList(SourceEditor.KINDS).indexOf(x.optString("kind"));
        if(i>=0)return SourceEditor.TYPES[i];
        if(x.optBoolean("manual_import"))return "历史笔记";
        if("hot".equals(x.optString("category")))return "平台热榜";
        return "knowledge".equals(x.optString("category"))?"历史笔记":"其他来源";
    }
    TextView option(String label,boolean selected,Runnable click){
        TextView b=m.action(label,click);
        b.setSelected(selected);b.setTextSize(14);m.pad(b,10,6);
        b.setTextColor(selected?Main.GREEN:Main.MUTED);
        b.setBackground(m.round(selected?Color.WHITE:Color.TRANSPARENT,10));
        return b;
    }
    void render(LinearLayout body){
        area=body;area.removeAllViews();
        if(agentOverdue>0){
            TextView alert=m.action(agentOverdue+" 个投递栏目超过提醒时间  ›",()->AgentPage.show(m));
            alert.setTextSize(14);alert.setTextColor(Main.GREEN);
            m.gap(body,8);body.addView(alert);
        }
        LinearLayout tabs=m.box(true);m.pad(tabs,3,3);
        tabs.setBackground(m.round(0xffe7ebe7,12));m.gap(body,14);body.addView(tabs);
        m.fill(tabs,option("按来源",!discovering&&!m.groupView,()->select(false,"")));
        m.fill(tabs,option("我的分组",!discovering&&m.groupView,()->select(true,"")));
        if(discovery!=null){
            TextView tab=option("发现",discovering,()->{
                if(!discovering){discovering=true;updateValidation.run();render(area);}
            });
            tab.setTag("discoverTab");m.fill(tabs,tab);
            if(discovering){discovery.show(body);return;}
        }
        if(!m.groupView){
            m.gap(body,8);
            LinearLayout filters=m.box(true);body.addView(filters);
            chip(filters,"",active.size());
            HorizontalScrollView strip=new HorizontalScrollView(m);
            LinearLayout chips=m.box(true);
            strip.addView(chips);strip.setHorizontalScrollBarEnabled(false);
            for(String name:types.keySet())chip(chips,name,types.get(name).size());
            m.fill(filters,strip);
        }
        LinearLayout summary=m.box(true);body.addView(summary);
        String info=m.groupView?m.sourceLabels.size()+" 个分组":m.sourceFilter.isEmpty()?m.getString(R.string.subscribed,enabled):
            m.sourceFilter+" · "+types.get(m.sourceFilter).size();
        TextView caption=m.text(failedOnly?"更新异常":info,14,Main.MUTED,false);
        m.pad(caption,2,10);m.fill(summary,caption);
        if(m.groupView&&!failedOnly){
            TextView create=m.action("＋ 新建分组",()->edit(""));
            create.setTextSize(14);m.pad(create,6,6);summary.addView(create);
        }
        if(failures>0){
            TextView filter=m.action(failedOnly?"显示全部":m.getString(R.string.some_failed,failures),()->{
                failedOnly=!failedOnly;render(area);
            });
            filter.setTextColor(failedOnly?Main.GREEN:Main.RED);
            filter.setTextSize(14);summary.addView(filter);
        }
        if(failedOnly){
            body.addView(m.text("已收内容会保留。点来源查看缓存，重试时间见各订阅。",14,Main.MUTED,false));
            for(JSONObject x:active)if(failed(x))m.sourceRow(body,x);
        }else if(m.groupView){
            if(m.sourceLabels.isEmpty()){
                LinearLayout prompt=m.box(false);m.pad(prompt,16,16);prompt.setBackground(m.round(Main.MINT,16));
                prompt.addView(m.text("把不同平台放在一起读",17,Main.INK,true));m.gap(prompt,6);
                prompt.addView(m.text("例如建一个「科技」分组，同时收下 RSS、视频和 Agent 简讯。",14,Main.MUTED,false));
                body.addView(prompt);
            }
            for(String label:m.sourceLabels){
                List<JSONObject> rows=new ArrayList<>();
                for(JSONObject x:active)if(label.equals(x.optString("label")))rows.add(x);
                section(label,rows,true);
            }
            List<JSONObject> none=new ArrayList<>();
            for(JSONObject x:active)if(x.optString("label").isEmpty())none.add(x);
            if(!none.isEmpty())section("未分组",none,false);
        }else if(m.sourceFilter.isEmpty()){
            for(Map.Entry<String,List<JSONObject>> e:types.entrySet())section(e.getKey(),e.getValue(),false);
        }else section(m.sourceFilter,types.get(m.sourceFilter),false);
        if(!failedOnly&&!archived.isEmpty()&&(m.groupView||m.sourceFilter.isEmpty()))section("已归档",archived,false);
        m.gap(body,10);m.line(body);
        LinearLayout actions=m.box(true);
        m.fill(actions,m.action("添加桌面组件",m::pin));
        m.fill(actions,m.action("阅读设置",m::settings));
        body.addView(actions);
    }
    void select(boolean personal,String filter){
        m.groupView=personal;m.sourceFilter=filter;failedOnly=false;
        if(discovering){
            discovery.hideKeyboard();
            if(discovery.changed){m.sources();return;}
            discovering=false;updateValidation.run();
        }
        render(area);
    }
    void find(String query){
        String key=query.trim().toLowerCase(Locale.ROOT);
        area.removeAllViews();
        if(key.isEmpty()){
            TextView help=m.text("在所有来源和已归档订阅中查找",14,Main.MUTED,false);
            m.pad(help,6,12);area.addView(help);return;
        }
        List<JSONObject> matches=new ArrayList<>();
        for(List<JSONObject> all:Arrays.asList(active,archived))for(JSONObject row:all){
            String value=row.optString("name")+" "+row.optString("label")+" "+type(row)+" "+
                    row.optString("url").split("\\?",2)[0];
            if(value.toLowerCase(Locale.ROOT).contains(key))matches.add(row);
        }
        if(!matches.isEmpty())section("搜索结果",matches,false);
        else area.addView(m.text("没有找到相关订阅",14,Main.MUTED,false));
    }
    void chip(LinearLayout parent,String label,int count){
        boolean selected=label.equals(m.sourceFilter);
        TextView b=option((label.isEmpty()?"全部":label)+" "+count,selected,()->select(false,label));
        b.setTextSize(13);b.setSingleLine(true);b.setMinHeight(m.dp(40));
        b.setTextColor(selected?Color.WHITE:Main.MUTED);
        b.setBackground(m.round(selected?Main.GREEN:Color.TRANSPARENT,18));
        parent.addView(b);
        if(selected)b.post(()->{if(parent.getParent() instanceof HorizontalScrollView sv)
            sv.scrollTo(Math.max(0,b.getLeft()-m.dp(6)),0);});
    }
    void groupAction(LinearLayout bar,String label,Runnable click){
        TextView button=m.action(label,click);
        button.setTextSize(14);m.pad(button,7,8);button.setMinWidth(m.dp(48));
        bar.addView(button);
    }
    void section(String name,List<JSONObject> rows,boolean personal){
        LinearLayout bar=m.box(true);
        LinearLayout card=m.box(false);m.pad(card,12,0);
        android.graphics.drawable.GradientDrawable border=m.round(Color.WHITE,16);
        border.setStroke(m.dp(1),Main.RULE);card.setBackground(border);
        m.gap(area,9);area.addView(card);
        TextView title=m.text("",15,Main.GREEN,true);title.setMinHeight(m.dp(46));
        title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER_VERTICAL);
        // 窄屏、长组名与大字体下，操作另起一行，避免只剩一两个字的标题。
        boolean separate=personal&&title.getPaint().measureText("▾ "+name+" · "+rows.size())+
                m.dp(60+Math.round(184*m.getResources().getConfiguration().fontScale))>m.getResources().getDisplayMetrics().widthPixels;
        if(separate){
            card.addView(title);
            bar.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        }else m.fill(bar,title);
        if(personal){
            if(rows.stream().anyMatch(r->r.optBoolean("enabled")))
                groupAction(bar,"整组阅读",()->{m.reset();m.source=-1;m.sourceName=name;m.tab=0;m.showFeed(false);});
            if(!readOnlyGroups.contains(name)){
                if(rows.stream().anyMatch(r->r.optBoolean("enabled")&&"subscription".equals(r.optString("category"))))
                    groupAction(bar,"分享",()->SourceShare.group(m,name));
                groupAction(bar,"编辑",()->edit(name));
            }
        }
        card.addView(bar);
        LinearLayout list=m.box(false);card.addView(list);
        m.line(list);
        if(personal&&readOnlyGroups.contains(name))list.addView(m.text("当前授权或 Hub 版本不支持编辑此分组",13,Main.MUTED,false));
        else if(rows.isEmpty())list.addView(m.action("选择订阅源",()->edit(name)));
        for(JSONObject row:rows)m.sourceRow(list,row);
        if(!rows.isEmpty())list.removeViewAt(list.getChildCount()-1);
        m.gap(list,3);
        String heading=name+" · "+rows.size();
        title.setText("▾ "+heading);
        title.setOnClickListener(v->{
            boolean hide=list.getVisibility()==View.VISIBLE;
            list.setVisibility(hide?View.GONE:View.VISIBLE);title.setText((hide?"▸ ":"▾ ")+heading);
        });
    }
    void edit(String old){
        if(version.isEmpty()){
            if(!old.isEmpty())SourceEditor.rename(m,old);
            else m.toast("请先更新 Hub，旧版可从单个订阅源编辑分类");
            return;
        }
        boolean create=old.isEmpty();
        LinearLayout panel=m.box(false);m.pad(panel,20,6);
        EditText label=m.edit("分组名称，例如科技");label.setText(old);
        panel.addView(label);
        TextView help=m.text("可先建空组。每个来源只属于一个分组，移入时会离开原组。",13,Main.MUTED,false);
        panel.addView(help);
        List<JSONObject> choices=new ArrayList<>(active);
        choices.removeIf(row->row.optBoolean("read_only")||readOnlyGroups.contains(row.optString("label")));
        choices.sort(Comparator.comparing(x->!old.equals(x.optString("label"))));
        LinearLayout rows=m.box(false);ScrollView scroll=new ScrollView(m);scroll.addView(panel);
        List<CheckBox> checks=new ArrayList<>();
        TextView count=m.text("",14,Main.GREEN,true);m.pad(count,0,8);
        panel.addView(count);
        Runnable update=()->count.setText("选择订阅源  "+checks.stream().filter(CheckBox::isChecked).count()+" / "+choices.size());
        for(JSONObject x:choices){
            String from=x.optString("label");
            CheckBox box=new CheckBox(m);
            box.setTextColor(Main.INK);box.setTextSize(15);box.setMinHeight(m.dp(50));
            box.setText(x.optString("name")+"\n"+type(x)+(from.isEmpty()?"":" · "+from));
            box.setChecked(!create&&old.equals(from));
            box.setOnCheckedChangeListener((button,selected)->update.run());
            checks.add(box);rows.addView(box);
        }
        update.run();
        panel.addView(rows);
        AlertDialog.Builder builder=new AlertDialog.Builder(m).setTitle(create?"新建分组":"编辑分组")
                .setView(scroll).setPositiveButton("保存",null).setNegativeButton("取消",null);
        if(!create)builder.setNeutralButton("删除分组",null);
        AlertDialog dialog=builder.show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.getWindow().setLayout(Main.MATCH,Main.WRAP);
        if(!create)dialog.getButton(-3).setOnClickListener(v->confirm("删除「"+old+"」？","成员回到未分组，保留订阅、文章和收藏。","删除分组",
                ()->save(dialog,old,"","delete",null,help)));
        dialog.getButton(-1).setOnClickListener(v->{
            String name=label.getText().toString().trim();
            if(name.isEmpty()||name.codePointCount(0,name.length())>30){label.setError("请填写 1～30 字的名称");return;}
            if(readOnlyGroups.contains(name)){label.setError("当前授权或 Hub 版本不支持编辑此分组");return;}
            if(!name.equals(old)&&m.sourceLabels.contains(name)){
                if(create){label.setError("已存在同名分组");return;}
                confirm("合并到「"+name+"」？","原组所有成员都会移入目标组，本次勾选调整不生效。","合并",
                    ()->save(dialog,old,name,"merge",null,help));return;
            }
            JSONArray ids=new JSONArray();int move=0;
            for(int i=0;i<checks.size();i++)if(checks.get(i).isChecked()){
                JSONObject x=choices.get(i);ids.put(x.optInt("id"));
                String from=x.optString("label");if(!from.isEmpty()&&!from.equals(old))move++;
            }
            Runnable commit=()->save(dialog,old,name,create?"create":"save",ids,help);
            if(move==0)commit.run();else confirm("移动 "+move+" 个来源？","这些来源将离开原分组，文章和收藏保留。","移动并保存",commit);
        });
    }
    void confirm(String title,String message,String button,Runnable yes){
        new AlertDialog.Builder(m).setTitle(title).setMessage(message).setNegativeButton("取消",null)
            .setPositiveButton(button,(d,i)->yes.run()).show();
    }
    void save(AlertDialog dialog,String old,String name,String action,JSONArray ids,TextView help){
        dialog.setCancelable(false);
        for(int button:new int[]{-1,-2,-3})dialog.getButton(button).setEnabled(false);
        m.async(()->{
            JSONObject payload=new JSONObject().put("action",action).put("version",version).put("before",old).put("after",name);
            if(ids!=null)payload.put("members",ids);
            return m.hub.call("source-groups/edit","POST",payload);
        },r->{
            dialog.dismiss();m.groupView=true;m.sourceFilter="";m.sources();
            m.toast(action.equals("delete")?"分组已删除，订阅已保留":"分组已保存");
        },ex->{
            dialog.setCancelable(true);
            for(int button:new int[]{-1,-2,-3})dialog.getButton(button).setEnabled(true);
            help.setTextColor(Main.RED);help.setText(Hub.message(ex));
        });
    }
}
