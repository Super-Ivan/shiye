package cn.shiye.reader;

import android.app.AlertDialog;
import android.graphics.Color;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import org.json.*;

/** 仅在当前订阅页持有目录和账号标记。预览按条目请求，不预取整页。 */
final class DiscoverPage {
    private final Main m;
    private final String session;
    private final Set<String> locked;
    private LinearLayout panel,rows;
    private EditText search;
    private TextView categoryButton,platformButton,count;
    private String category="",platform="";
    private final List<JSONObject> entries=new ArrayList<>();
    boolean changed;

    private final SourceValidation validation;
    private final Map<Integer,JSONObject> followed=new HashMap<>();
    private final Map<Integer,TextView> notices=new HashMap<>();
    private boolean interrupted;

    DiscoverPage(Main m,Set<String> locked,SourceValidation validation){
        this.validation=validation;
        this.m=m;this.locked=locked;session=m.hub.generation();
    }

    void show(LinearLayout body){
        m.gap(body,12);
        if(panel==null){
            panel=m.box(false);
            load();
        }
        body.addView(panel);
        if(rows!=null)validation.restart();
    }

    void hideKeyboard(){
        if(search!=null){m.hideKeys(search);search.clearFocus();}
    }

    private void load(){
        String query=search==null?"":search.getText().toString();
        panel.removeAllViews();
        TextView state=m.text("正在读取公开目录…",15,Main.MUTED,false);
        m.pad(state,4,16);panel.addView(state);
        m.async(true,()->m.hub.call("discover","POST",new JSONObject(),session),result->{
            JSONArray data=result.getJSONArray("entries");
            entries.clear();
            for(int i=0;i<data.length();i++){
                JSONObject entry=data.getJSONObject(i);
                if(!entry.optString("id").isEmpty()&&!entry.optString("name").isEmpty())entries.add(entry);
            }
            if(entries.isEmpty()){
                state.setText("本站还没有发布公开订阅源");
                panel.addView(m.action("重新加载",this::load));return;
            }
            followed.clear();
            Set<Integer> listed=new HashSet<>();
            for(JSONObject entry:entries)if(entry.optBoolean("subscribed"))listed.add(entry.optInt("source_id"));
            for(JSONObject row:validation.groups.active){
                if(listed.contains(row.optInt("id"))&&"subscription".equals(row.optString("category"))&&SourceStatus.waiting(row))
                    followed.put(row.optInt("id"),row);
            }
            panel.removeAllViews();
            controls();search.setText(query);
            validation.restart();
        },error->{
            state.setText(m.getString(R.string.catalog_failure,Hub.message(error)));
            panel.addView(m.action("重新加载",this::load));
        });
    }

    private void controls(){
        LinearLayout field=m.box(true);
        field.setBackground(m.round(0xffeef1ee,14));m.pad(field,10,0);panel.addView(field);
        ImageView icon=new ImageView(m);icon.setImageResource(R.drawable.ic_search);
        icon.setColorFilter(Main.MUTED);m.add(field,icon,m.dp(21),m.dp(21),0);
        search=m.edit("搜索公开订阅源或标签");
        search.setTag("discoverSearch");
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((v,id,event)->{hideKeyboard();return true;});
        search.setTextSize(15);search.setBackground(null);
        m.pad(search,9,10);search.setMinHeight(m.dp(48));m.fill(field,search);
        TextView clear=m.action("×",()->search.setText(""));
        clear.setContentDescription("清空搜索");clear.setTextSize(21);m.pad(clear,4,4);
        m.add(field,clear,m.dp(38),m.dp(46),0);clear.setVisibility(View.GONE);
        LinearLayout options=m.box(true);panel.addView(options);
        categoryButton=picker(options,"discoverCategory",true);
        platformButton=picker(options,"discoverPlatform",false);
        count=m.text("",13,Main.MUTED,false);m.pad(count,6,8);options.addView(count);
        rows=m.box(false);rows.setBackground(m.round(Color.WHITE,16));panel.addView(rows);
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable s){clear.setVisibility(s.length()>0?View.VISIBLE:View.GONE);filter();}
        });
    }

    private TextView picker(LinearLayout options,String tag,boolean byCategory){
        TextView button=m.action("",()->{
            hideKeyboard();
            String key=byCategory?"category":"platform";
            Set<String> values=new LinkedHashSet<>();
            for(JSONObject e:entries)values.add(e.optString(key));
            values.remove("");
            List<String> labels=new ArrayList<>(values);
            labels.add(0,byCategory?"全部分类":"全部平台");
            m.sourceMenu(new AlertDialog.Builder(m).setTitle(byCategory?"选择分类":"选择平台")
                    .setItems(labels.toArray(new String[0]),(dialog,i)->{
                        String value=i==0?"":labels.get(i);
                        if(byCategory)category=value;else platform=value;
                        filter();
                    }));
        });
        button.setTag(tag);button.setSingleLine();button.setEllipsize(TextUtils.TruncateAt.END);
        button.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);button.setTextSize(14);
        m.pad(button,6,8);m.fill(options,button);return button;
    }

    private static String tags(JSONObject row){
        JSONArray data=row.optJSONArray("tags");
        if(data==null)return "";
        List<String> labels=new ArrayList<>();
        for(int i=0;i<data.length();i++)labels.add(data.optString(i));
        return TextUtils.join("  ·  ",labels);
    }

    private void filter(){
        categoryButton.setText(m.getString(R.string.catalog_picker,category.isEmpty()?"全部分类":category));
        platformButton.setText(m.getString(R.string.catalog_picker,platform.isEmpty()?"全部平台":platform));
        String key=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        rows.removeAllViews();notices.clear();
        int matches=0;
        for(JSONObject e:entries){
            if(!category.isEmpty()&&!category.equals(e.optString("category")))continue;
            if(!platform.isEmpty()&&!platform.equals(e.optString("platform")))continue;
            if(!key.isEmpty()){
                String text=e.optString("name")+" "+e.optString("description")+" "+e.optString("category")+" "+e.optString("platform")+" "+tags(e);
                if(!text.toLowerCase(Locale.ROOT).contains(key))continue;
            }
            card(e);matches++;
        }
        boolean filtered=!category.isEmpty()||!platform.isEmpty();
        count.setText(filtered?matches+" 项 · 重置":matches+" 个来源");
        count.setTextColor(filtered?Main.GREEN:Main.MUTED);
        count.setOnClickListener(filtered?v->{category=platform="";search.setText("");hideKeyboard();}:null);
        count.setClickable(filtered);
        if(matches==0){
            TextView hint=m.text("没有符合条件的来源",15,Main.MUTED,false);
            hint.setGravity(Gravity.CENTER);m.pad(hint,8,20);rows.addView(hint);
            rows.addView(m.action("清除筛选",()->{category=platform="";search.setText("");hideKeyboard();}));
        }
    }

    private void mark(TextView marker,JSONObject entry){
        boolean subscribed=entry.optBoolean("subscribed");
        marker.setText(entry.optBoolean("archived")?"已归档":subscribed?"已订阅":"＋ 订阅");
        marker.setBackground(m.round(subscribed?Color.TRANSPARENT:Main.MINT,18));
        marker.setTextColor(subscribed?Main.MUTED:Main.GREEN);m.pad(marker,10,7);
    }
    private void card(JSONObject e){
        if(rows.getChildCount()>0)m.line(rows);
        LinearLayout card=m.box(false);m.pad(card,14,14);
        card.setTag("discoverEntry:"+e.optString("id"));
        String title=e.optString("name"),platform=e.optString("platform");
        if(title.startsWith(platform+" · "))title=title.substring(platform.length()+3);
        String category=e.optString("category");
        int tint=switch(category){
            case "效率" -> 0xff256854;
            case "科技","数码" -> 0xff355e93;
            case "科学","人工智能" -> 0xff6656a0;
            case "开发" -> 0xff196d7b;
            case "生活","人文" -> 0xffa0533a;
            default -> 0xff99662a;
        };
        LinearLayout top=m.box(true);card.addView(top);
        TextView monogram=m.text(title.substring(0,title.offsetByCodePoints(0,1)).toUpperCase(Locale.ROOT),19,tint,true);
        monogram.setBackground(m.round((tint&0xffffff)|0x1a000000,12));monogram.setGravity(Gravity.CENTER);
        monogram.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        m.add(top,monogram,m.dp(42),m.dp(42),0);
        LinearLayout info=m.box(false);m.pad(info,11,0);m.fill(top,info);
        TextView name=m.text(title,17,Main.INK,true);
        name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);info.addView(name);
        m.gap(info,3);
        TextView meta=m.text(platform+"  ·  "+category,13,Main.MUTED,false);
        meta.setMaxLines(2);info.addView(meta);
        TextView status=m.text("",13,Main.GREEN,true);
        mark(status,e);top.addView(status);
        if(!e.optString("description").isEmpty()){
            TextView intro=m.text(e.optString("description"),14,Main.MUTED,false);
            intro.setMaxLines(2);intro.setEllipsize(TextUtils.TruncateAt.END);
            m.gap(card,8);card.addView(intro);
        }
        card.setOnClickListener(v->detail(e,status));rows.addView(card);
        int id=e.optInt("source_id");
        if(followed.containsKey(id))notice(card,e);
    }

    // 所有新订阅共用订阅页的退避计时与同一次 GET，不按卡片发请求。
    boolean pending(){
        if(panel==null||!panel.isAttachedToWindow())return false;
        for(JSONObject row:followed.values()){
            if(row==null||SourceStatus.waiting(row)&&row.optBoolean("automatic",true)&&
                    !row.optBoolean("quota_blocked")&&row.optBoolean("verification_due",true))return true;
        }
        return false;
    }

    void progress(JSONArray sources){
        interrupted=sources==null;
        if(!interrupted)for(int i=0;i<sources.length();i++){
            JSONObject row=sources.optJSONObject(i);
            if(row==null||!"subscription".equals(row.optString("category")))continue;
            int id=row.optInt("id");
            if(followed.containsKey(id)){
                followed.put(id,row);
                if(!SourceStatus.waiting(row))changed=true;
            }
        }
        for(Map.Entry<Integer,TextView> entry:notices.entrySet())render(entry.getKey(),entry.getValue());
    }

    private void notice(LinearLayout card,JSONObject entry){
        int id=entry.optInt("source_id");
        TextView status=m.text("",14,Main.GREEN,true);
        status.setTag("discoverStatus:"+entry.optString("id"));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setGravity(Gravity.CENTER_VERTICAL);status.setMinimumHeight(m.dp(48));m.pad(status,12,10);
        notices.put(id,status);m.gap(card,12);card.addView(status);
        render(id,status);
    }

    private void render(int id,TextView status){
        JSONObject row=followed.get(id);
        boolean waiting=row==null||SourceStatus.waiting(row);
        boolean active=row!=null&&row.optBoolean("enabled")&&!row.optBoolean("archived");
        int count=active?row.optInt("count"):0;
        String text;
        if(count>0)text=m.getString(R.string.discover_read,count);
        else if(interrupted)text="暂时无法查看进度 · 点此重试";
        else if(row==null)text="待验证 · 查看进度";
        else if(!active)text="订阅已变更 · 查看来源";
        else if(waiting)text=row.optBoolean("automatic",true)&&row.optBoolean("verification_due",true)
                &&!row.optBoolean("quota_blocked")?"待验证 · 查看进度":m.validationHint(row);
        else if(SourceStatus.failed(row))text=Main.sourceProblem(row)+" · "+m.retryTime(row);
        else text=row.optLong("next_retry")>0?"暂无内容 · "+m.retryTime(row):"暂无内容 · 查看进度";
        status.setText(text);
        status.setBackground(m.round(count>0?Main.MINT:0xfff2f5f2,12));
        status.setTextColor(count>0?Main.GREEN:Main.MUTED);
        status.setOnClickListener(v->{
            if(!session.equals(m.hub.generation())||!v.isAttachedToWindow())return;
            if(count>0)m.firstArticle(row);
            else if(active||row==null){status.setText("正在查看进度…");validation.retry();}
            else m.sources();
        });
    }

    private volatile AlertDialog previewDialog;

    private void detail(JSONObject entry,TextView marker){
        if(m.sessionDialog!=null&&m.sessionDialog.isShowing()||!session.equals(m.hub.generation()))return;
        hideKeyboard();
        ScrollView scroll=new ScrollView(m);
        LinearLayout body=m.box(false);m.pad(body,22,16);scroll.addView(body);
        body.addView(m.text(entry.optString("platform")+"  ·  "+entry.optString("category"),14,Main.GREEN,true));
        m.gap(body,6);body.addView(m.text(entry.optString("name"),20,Main.INK,true));
        if(!entry.optString("description").isEmpty()){
            m.gap(body,8);body.addView(m.text(entry.optString("description"),15,Main.MUTED,false));
        }
        String tags=tags(entry);
        if(!tags.isEmpty()){m.gap(body,6);body.addView(m.text(tags,13,Main.GREEN,false));}
        String site=entry.optString("site");
        if(!site.isEmpty()){
            TextView link=m.action("打开原站",()->Original.open(m,site));
            link.setTag("discoverSite");link.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);m.pad(link,0,6);
            body.addView(link);
        }
        m.line(body);m.gap(body,12);
        boolean archived=entry.optBoolean("archived"),existing=archived||entry.optBoolean("subscribed");
        AlertDialog.Builder builder=new AlertDialog.Builder(m).setView(scroll).setNegativeButton(existing?"关闭":"取消",null);
        if(existing){
            if(entry.optInt("source_id")<=0)
                body.addView(m.text(archived?"已归档，可在「按来源 → 已归档」恢复":"已订阅，可在「按来源」查看",15,Main.GREEN,true));
        }else builder.setPositiveButton("确认订阅",null);
        AlertDialog dialog=builder.create();
        dialog.setOnDismissListener(d->{
            if(m.sessionDialog==dialog)m.sessionDialog=null;
            if(previewDialog==dialog)previewDialog=null;
        });
        m.sessionDialog=previewDialog=dialog;
        if(!existing)groups(body,dialog,entry,marker);
        else if(entry.optInt("source_id")>0){
            TextView jump=m.action(archived?"恢复订阅":"阅读此来源",()->openSource(dialog,entry));
            jump.setTag("discoverOpen");jump.setBackground(m.round(Main.MINT,12));body.addView(jump);
        }
        m.gap(body,12);m.line(body);m.gap(body,12);
        body.addView(m.text("近期标题",16,Main.INK,true));
        TextView preview=m.text("",14,Main.MUTED,false);
        preview.setTag("discoverPreview");m.pad(preview,0,8);body.addView(preview);
        dialog.show();
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(
                m.round(Color.WHITE,20),m.dp(10),m.dp(12),m.dp(10),m.dp(12)));
        View buttons=(View)dialog.getButton(-2).getParent();
        buttons.setPadding(m.dp(12),m.dp(6),m.dp(16),m.dp(14));
        if(!existing){
            Button confirm=dialog.getButton(-1);
            confirm.setBackground(m.round(Main.GREEN,12));confirm.setTextColor(Color.WHITE);
            m.pad(confirm,18,10);
        }
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        preview(dialog,entry.optString("id"),preview);
    }

    private void openSource(AlertDialog dialog,JSONObject entry){
        int id=entry.optInt("source_id");
        if(id<=0||!session.equals(m.hub.generation()))return;
        View button=dialog.getWindow().getDecorView().findViewWithTag("discoverOpen");
        button.setEnabled(false);
        m.async(true,()->m.hub.call("sources","GET",null,session),result->{
            if(!dialog.isShowing())return;
            JSONArray sources=result.getJSONArray("sources");
            for(int i=0;i<sources.length();i++){
                JSONObject row=sources.getJSONObject(i);
                if(id!=row.optInt("id")||!"subscription".equals(row.optString("category")))continue;
                if(row.optBoolean("archived")!=entry.optBoolean("archived"))break;
                dialog.dismiss();
                if(row.optBoolean("archived"))SourceEditor.archive(m,row,false);
                else if(!row.optBoolean("enabled"))SourceEditor.edit(m,row);
                else{
                    m.reset();m.source=id;m.sourceName=row.optString("name");
                    m.site=PublicArchive.identify(row.optString("value"));m.tab=0;m.showFeed(false);
                }
                return;
            }
            dialog.dismiss();changed=true;load();m.toast("订阅状态已变更，已刷新目录");
        },error->{button.setEnabled(true);if(dialog.isShowing())m.toast(Hub.message(error));});
    }

    private void preview(AlertDialog dialog,String id,TextView view){
        view.setText("正在获取预览…");view.setOnClickListener(null);view.setClickable(false);
        m.dispatch(Hub.PREVIEWS,()->previewDialog==dialog?m.hub.call("discover","POST",new JSONObject().put("id",id),session):null,
                result->{
            if(!dialog.isShowing()||result==null)return;
            if(!id.equals(result.getString("id")))throw new JSONException("id");
            String state=switch(result.optString("status")){
                case "ok" -> "可读取";
                case "stale" -> "暂时无法更新 · 上次预览";
                case "busy" -> "预览繁忙，请稍后再试";
                default -> "暂时无法预览";
            };
            long checked=result.optLong("checked_at");
            StringBuilder text=new StringBuilder(state);
            if(checked>0)text.append("  ·  ").append(Main.stamp(checked));
            JSONArray samples=result.optJSONArray("samples");
            if(samples!=null)for(int i=0;i<Math.min(samples.length(),3);i++)
                text.append("\n\n").append(i+1).append("   ").append(samples.optString(i));
            if("busy".equals(result.optString("status"))){
                text.append(" · 点此重试");
                view.setOnClickListener(v->preview(dialog,id,view));
            }
            view.setText(text);
        },error->{
            if(!dialog.isShowing())return;
            if(error instanceof Hub.Problem p&&p.status==404){
                view.setText("该来源已下架，请重新加载目录。");
                dialog.getButton(-1).setEnabled(false);
                dialog.setOnDismissListener(d->{
                    if(m.sessionDialog==dialog)m.sessionDialog=null;
                    previewDialog=null;
                    if(session.equals(m.hub.generation())&&"sources".equals(m.page)&&panel.isAttachedToWindow())load();
                });
                return;
            }
            view.setText("预览加载失败，点此重试");
            view.setOnClickListener(v->preview(dialog,id,view));
        });
    }

    private void groups(LinearLayout body,AlertDialog dialog,JSONObject entry,TextView marker){
        body.addView(m.text("加入分组",15,Main.INK,true));
        List<String> labels=new ArrayList<>();
        labels.add("未分组");
        for(String label:m.sourceLabels)if(!locked.contains(label))labels.add(label);
        labels.add("新建分组");
        Spinner group=new Spinner(m);group.setTag("discoverGroup");group.setMinimumHeight(m.dp(48));
        ArrayAdapter<String> adapter=new ArrayAdapter<>(m,android.R.layout.simple_spinner_item,labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        group.setAdapter(adapter);body.addView(group);
        EditText input=m.edit("新分组名称");input.setTag("discoverNewGroup");
        input.setVisibility(View.GONE);body.addView(input);
        group.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> parent,View view,int pos,long id){
                input.setVisibility(pos==labels.size()-1?View.VISIBLE:View.GONE);
            }
            public void onNothingSelected(AdapterView<?> parent){}
        });
        TextView hint=m.text("",14,Main.RED,false);hint.setVisibility(View.GONE);body.addView(hint);
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
            int pos=group.getSelectedItemPosition();
            boolean create=pos==labels.size()-1;
            String label=create?input.getText().toString().trim():pos<=0?"":labels.get(pos);
            if(create){
                if(label.isEmpty()||label.codePointCount(0,label.length())>30){input.setError("请填写 1～30 字的名称");return;}
                if(locked.contains(label)){input.setError("此分组不可编辑");return;}
                if(m.sourceLabels.contains(label)){input.setError("已有同名分组，请从上方选择");return;}
            }
            if(!session.equals(m.hub.generation())){dialog.dismiss();return;}
            m.hideKeys(input);
            dialog.setCancelable(false);
            for(View control:new View[]{group,input,v,dialog.getButton(-2)})control.setEnabled(false);
            hint.setVisibility(View.VISIBLE);hint.setTextColor(Main.GREEN);hint.setText("正在提交订阅…");
            String id=entry.optString("id");
            m.async(()->m.hub.call("discover","POST",new JSONObject().put("id",id)
                    .put("label",label).put("action","subscribe"),session),result->{
                if(result.optLong("id")<=0)throw new JSONException("id");
                changed=true;
                if(!label.isEmpty())m.sourceLabels.add(label);
                entry.put("subscribed",true).put("source_id",result.getInt("id"));mark(marker,entry);
                dialog.dismiss();m.sourceRemoved();
                interrupted=false;
                followed.put(result.getInt("id"),null);
                LinearLayout card=rows.findViewWithTag("discoverEntry:"+id);
                if(card!=null)notice(card,entry);
                validation.restart();
                m.toast(result.optBoolean("queued")?"已订阅，正在排队验证":
                        result.optBoolean("automatic")?"已订阅，等待自动验证":"已订阅，可在「按来源」查看验证状态");
            },error->{
                changed=true;
                dialog.setCancelable(true);
                for(View control:new View[]{group,input,v,dialog.getButton(-2)})control.setEnabled(true);
                if(error instanceof Hub.Problem p&&"duplicate".equals(p.reason)){
                    dialog.dismiss();
                    m.toast("已在其他设备订阅，正在核对目录");
                    load();
                    return;
                }
                hint.setTextColor(Main.RED);
                if(error instanceof Hub.Problem p&&p.status>=400&&p.status<500){
                    hint.setText(Hub.message(error));
                    if(p.status==404)v.setEnabled(false);
                }else hint.setText(m.getString(R.string.catalog_unconfirmed,Hub.message(error)));
            });
        }));
    }
}
