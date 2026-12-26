package cn.shiye.reader;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import org.json.JSONObject;
import java.util.*;

final class SourceEditor {
    // 已有动态保留编辑入口；其他订阅不提供新建或转入动态选项。
    static final String[] KINDS={"rss","youtube","bili_video","weibo","telegram","x","coolapk_user","coolapk_topic","bili_dynamic"};
    static final String[] TYPES={"RSS / Atom","YouTube 频道","B 站视频","微博博主","Telegram 公开频道","X 公开账号","酷安用户","酷安话题","B 站动态"};
    static final String[] HINTS={"HTTPS 订阅地址","频道 ID（UC 开头）","UP 主 UID","博主 UID","公开频道名","账号名","酷安 UID 或主页链接","话题名或话题链接","UP 主 UID"};
    static void keyboard(EditText field,String kind){
        int input=InputType.TYPE_CLASS_TEXT|("coolapk_topic".equals(kind)?0:InputType.TYPE_TEXT_VARIATION_URI);
        if(field.getInputType()!=input)field.setInputType(input);
    }
    static String[] availableTypes(boolean legacy){
        return legacy?TYPES:Arrays.copyOf(TYPES,TYPES.length-1);
    }
    static String method(JSONObject x){
        if("agent".equals(x.optString("category")))return "任务投递";
        int index=Arrays.asList(KINDS).indexOf(x.optString("kind"));
        if(!x.has("kind"))return "旧版 Hub · 升级后可编辑";
        if(index<0)return x.optBoolean("manual_import")?"历史笔记":x.optString("category").equals("hot")?"平台热榜":"本地来源";
        return TYPES[index]+(index>0&&index!=1?" · "+x.optString("value"):"");
    }
    static AutoCompleteTextView categories(Main m,String initial){
        return categories(m,initial,m.sourceLabels);
    }
    static AutoCompleteTextView categories(ReaderActivity m,String initial,Collection<String> labels){
        AutoCompleteTextView e=new AutoCompleteTextView(m);
        e.setSingleLine();e.setTextSize(16);e.setHint("分组（点选或输入新名称）");
        e.setTextColor(Main.INK);e.setHintTextColor(Main.MUTED);m.pad(e,8,12);
        e.setAdapter(new ArrayAdapter<>(m,android.R.layout.simple_dropdown_item_1line,new ArrayList<>(labels)));
        e.setText(initial,false);
        e.setOnClickListener(v->e.showDropDown());
        return e;
    }
    static void rename(Main m,String name){
        LinearLayout form=m.box(false);m.pad(form,22,10);
        EditText input=m.edit("分类名称");input.setText(name);input.selectAll();form.addView(input);
        form.addView(m.text("同时修改该分类的所有来源。清空名称会移到未分类，不会删除订阅。",14,Main.MUTED,false));
        AlertDialog d=new AlertDialog.Builder(m).setTitle("修改分类名称").setView(form)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).show();
        d.getButton(-1).setOnClickListener(v->{
            String after=input.getText().toString().trim();
            if(after.codePointCount(0,after.length())>30){input.setError("最多 30 字");return;}
            if(after.equals(name)){d.dismiss();return;}
            Runnable submit=()->{
                v.setEnabled(false);
                m.async(()->m.hub.call("source-groups/rename","POST",new JSONObject().put("before",name).put("after",after)),
                    r->{d.dismiss();m.sources();},e->{v.setEnabled(true);input.setError(Hub.message(e));});
            };
            if(m.sourceLabels.contains(after))new AlertDialog.Builder(m).setTitle("合并到「"+after+"」？")
                    .setNegativeButton("取消",null).setPositiveButton("合并",(a,i)->submit.run()).show();
            else submit.run();
        });
    }
    static void archive(Main m,JSONObject x,boolean remove){
        int id=x.optInt("id");
        new AlertDialog.Builder(m).setTitle((remove?"归档":"恢复")+"「"+x.optString("name")+"」？")
                .setMessage(remove?"停止更新，并从正常列表移出。保留历史、收藏和分类，可在底部恢复。":"恢复后将重新启用此来源。")
                .setNegativeButton("取消",null).setPositiveButton(remove?"归档":"恢复",(d,n)->{
                    m.async(()->m.hub.call("sources/"+id,"PATCH",new JSONObject().put("enabled",!remove).put("archived",remove)),
                        r->m.sources(),e->m.toast(Hub.message(e)));
                }).show();
    }
    static boolean canDelete(JSONObject x){
        return x.optBoolean("can_delete")&&x.has("version")&&!x.optBoolean("read_only");
    }
    static TextView deleteButton(Main m,JSONObject x,AlertDialog editor){
        String name=x.optString("name");
        TextView button=m.action(editor==null?"删除":"删除订阅",()->{
            AlertDialog confirm=new AlertDialog.Builder(m).setTitle("删除「"+name+"」？")
                .setMessage("停止更新，从此账号的订阅源和归档列表移除。保留文章和收藏。如需恢复，请重新添加订阅。")
                .setNegativeButton("取消",null).setPositiveButton("删除",null).show();
            Button remove=confirm.getButton(-1);
            remove.setTextColor(Main.RED);
            remove.setOnClickListener(v->{
                remove.setEnabled(false);
                confirm.setCancelable(false);
                confirm.getButton(-2).setEnabled(false);
                m.async(()->m.hub.call("sources/"+x.getInt("id")+"/edit","POST",
                        new JSONObject().put("delete",true).put("version",x.getInt("version"))),
                    r->{
                        confirm.dismiss();
                        if(editor!=null)editor.dismiss();
                        m.sourceRemoved();m.sources();m.toast("已删除订阅");
                    },e->{
                        confirm.dismiss();
                        m.toast(Hub.message(e));
                    });
            });
        });
        button.setTextColor(Main.RED);
        button.setContentDescription("删除订阅 "+name);
        return button;
    }
    static AlertDialog edit(Main m,JSONObject x){
        LinearLayout form=m.box(false);m.pad(form,22,6);
        ScrollView scroll=new ScrollView(m);scroll.addView(form);
        EditText name=m.edit("显示名称");name.setText(x.optString("name"));
        form.addView(m.text("显示名称",13,Main.GREEN,true));form.addView(name);
        AutoCompleteTextView label=categories(m,x.optString("label"));
        form.addView(m.text("我的分组",13,Main.GREEN,true));form.addView(label);
        int original=Arrays.asList(KINDS).indexOf(x.optString("kind"));
        XFilters filters=new XFilters(m,x);
        Spinner type=new Spinner(m);
        EditText address=m.edit("订阅地址或账号");
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(x.optString("value"));
        TextView field=m.text("",13,Main.GREEN,true);
        form.addView(m.text("订阅方式",13,Main.GREEN,true));
        if(original>=0){
            type.setAdapter(new ArrayAdapter<>(m,android.R.layout.simple_spinner_dropdown_item,
                    availableTypes("bili_dynamic".equals(x.optString("kind")))));
            type.setSelection(original);
            m.add(form,type,Main.MATCH,m.dp(46),0);
            form.addView(field);form.addView(address);
            form.addView(filters);
            filters.showFor(KINDS[original]);
            type.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onNothingSelected(AdapterView<?> p){}
                public void onItemSelected(AdapterView<?> p,View v,int i,long id){
                    field.setText(HINTS[i]);address.setHint(HINTS[i]);
                    keyboard(address,KINDS[i]);
                    filters.showFor(KINDS[i]);
                }
            });
        }else{
            form.addView(m.text(method(x)+" · 由系统管理，不能修改地址",14,Main.MUTED,false));
        }
        TextView help=m.text("修改会同步到同一账号的其他设备。",14,Main.MUTED,false);form.addView(help);
        AlertDialog d=new AlertDialog.Builder(m).setTitle("编辑订阅").setView(scroll)
            .setNeutralButton("归档",(a,n)->archive(m,x,true)).setNegativeButton("取消",null).setPositiveButton("保存",null).show();
        if(canDelete(x))form.addView(deleteButton(m,x,d));
        d.getButton(-1).setOnClickListener(save->{
            String title=name.getText().toString().trim(),category=label.getText().toString().trim();
            if(title.isEmpty()||title.codePointCount(0,title.length())>60){name.setError("请输入 1～60 字");return;}
            if(category.codePointCount(0,category.length())>30){label.setError("分类名最多 30 字");return;}
            int pos=type.getSelectedItemPosition();
            String value=address.getText().toString().trim();
            if(original>=0&&value.isEmpty()){address.setError("请输入地址或账号");return;}
            SourceLink link=SourceLink.parse(value);
            if(original>=0&&pos>=0&&KINDS[pos].startsWith("coolapk_")){
                List<String> urls=SourceInput.links(value);
                link=urls.isEmpty()?SourceInput.manual(KINDS[pos],value,TYPES[pos]):
                    urls.size()==1?SourceLink.parse(urls.get(0)):null;
                if(link==null||!KINDS[pos].equals(link.kind)){address.setError("请输入"+HINTS[pos]);return;}
            }
            String endpoint=original>=0&&pos>0&&link!=null&&(link.kind.equals(KINDS[pos])||
                link.bili()&&KINDS[pos].startsWith("bili_"))?link.value:value;
            boolean changed=original>=0&&(pos!=original||!endpoint.equals(x.optString("value")));
            Runnable apply=()->{
                XFilters.Options options=filters.options(original>=0?KINDS[pos]:"");
                View[] controls={save,d.getButton(-2),d.getButton(-3),address,type,label,name,filters.replies,filters.reposts};
                for(View v:controls)v.setEnabled(false);
                d.setCancelable(false);
                help.setText(changed?"正在验证新地址…":"正在保存…");
                m.async(()->{
                    JSONObject payload=new JSONObject().put("name",title).put("label",category).put("version",x.getInt("version"));
                    if(original>=0)payload.put("kind",KINDS[pos]).put("url",endpoint);
                    options.write(payload);
                    return m.hub.call("sources/"+x.getInt("id")+"/edit","POST",payload);
                },r->{d.dismiss();if("agent".equals(m.page))AgentPage.show(m);else m.sources();m.toast("订阅已更新");},e->{
                    d.setCancelable(true);for(View v:controls)v.setEnabled(true);
                    help.setTextColor(Main.RED);help.setText(Hub.message(e));
                });
            };
            if(changed)new AlertDialog.Builder(m).setTitle("更换订阅来源？")
                .setMessage(TYPES[pos]+"\n"+endpoint+"\n\n将试读新地址，成功后停止更新旧地址。原有文章与收藏会保留在此来源下。")
                .setNegativeButton("取消",null).setPositiveButton("验证并保存",(a,n)->apply.run()).show();
            else apply.run();
        });
        return d;
    }
}
