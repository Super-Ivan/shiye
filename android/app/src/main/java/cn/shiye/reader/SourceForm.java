package cn.shiye.reader;

import android.app.AlertDialog;
import android.graphics.Color;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

/** 订阅表单生命周期仅限一个弹窗。预览结果不得覆盖已编辑的名称。 */
final class SourceForm {
    final Main m;
    final String session;
    final int version;
    final Spinner platform;
    final EditText url,name;
    final TextView help,savePending;
    final Map<String,String> completed=new HashMap<>();
    final Set<String> eligible=new HashSet<>();
    final AutoCompleteTextView category;
    final RadioGroup scope;
    final LinearLayout choices,linkPanel,agentPanel;
    final TextView linkTab,agentTab;
    AlertDialog dialog;
    SourceLink link;
    int sequence,position=-1;
    boolean agent,edited,autofill,busy,pending,needsLookup;
    String suggestion="";

    SourceForm(Main main){
        m=main;session=m.hub.generation();version=m.version;
        url=m.edit("粘贴主页、RSS 链接或分享文案");
        url.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        url.setTag("sourceAddress");
        name=m.edit("识别后自动填入，可修改");
        name.setTag("sourceName");
        help=m.text("",14,Main.MUTED,false);m.pad(help,8,4);
        savePending=m.action("保存为待验证",()->{
            if(current(sequence)&&!agent)submit(true);
        });
        savePending.setBackground(m.round(Main.MINT,12));savePending.setVisibility(View.GONE);
        category=SourceEditor.categories(m,"");
        scope=new RadioGroup(m);scope.setOrientation(LinearLayout.HORIZONTAL);
        for(String label:new String[]{"视频","动态","全部"}){
            RadioButton item=new RadioButton(m);item.setId(View.generateViewId());item.setText(label);
            scope.addView(item,new RadioGroup.LayoutParams(0,m.dp(48),1));
        }
        choices=m.box(false);
        linkPanel=m.box(false);agentPanel=m.box(false);
        linkTab=m.action("链接订阅",()->select(false));
        agentTab=m.action("Agent 投递",()->select(true));
        platform=new Spinner(m);
        List<String> types=new ArrayList<>(Arrays.asList(SourceEditor.TYPES));
        types.add(0,"自动识别主页链接");
        ArrayAdapter<String> adapter=new ArrayAdapter<>(m,android.R.layout.simple_spinner_item,types);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        platform.setAdapter(adapter);
    }

    void show(){
        LinearLayout form=m.box(false);m.pad(form,18,10);
        LinearLayout tabs=m.box(true);m.pad(tabs,3,3);tabs.setBackground(m.round(0xffe7ebe7,12));
        form.addView(tabs);m.gap(form,12);
        for(TextView tab:new TextView[]{linkTab,agentTab}){
            m.pad(tab,2,6);tab.setTextSize(14);m.fill(tabs,tab);
        }
        form.addView(linkPanel);form.addView(agentPanel);
        agentPanel.addView(m.text("接入 Agent 投递",17,Main.INK,true));m.gap(agentPanel,8);
        agentPanel.addView(m.text("让你的助手把日报、简讯送进拾页。下一步选择栏目并获取专属投递说明。",15,Main.MUTED,false));
        m.add(linkPanel,platform,Main.MATCH,m.dp(48),0);
        linkPanel.addView(url);linkPanel.addView(help);linkPanel.addView(choices);
        linkPanel.addView(scope);linkPanel.addView(savePending);m.gap(linkPanel,10);
        linkPanel.addView(m.text("订阅名称",14,Main.MUTED,true));
        linkPanel.addView(name);linkPanel.addView(category);
        ScrollView scroll=new ScrollView(m);scroll.addView(form);
        dialog=m.sessionDialog=new AlertDialog.Builder(m).setTitle("添加订阅").setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton("添加",null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            if(!current(sequence))return;
            if(agent){dialog.dismiss();AgentPage.show(m);}
            else submit(false);
        });
        scope.setOnCheckedChangeListener((g,id)->{
            if(!eligible.isEmpty()){
                resetOffer();
                help.setText("已更改关注内容，只会提交未保存的部分。");
            }
        });
        dialog.setOnDismissListener(d->{
            sequence++;
            if(m.sessionDialog==dialog)m.sessionDialog=null;
            if(!completed.isEmpty()&&version==m.version&&!m.isFinishing()&&!m.isDestroyed()&&session.equals(m.hub.generation())){
                m.sourceFilter="";m.sources();
            }
        });
        name.addTextChangedListener(new Change(){
            public void onTextChanged(CharSequence s,int start,int before,int count){
                if(!autofill)edited=true;
            }
        });
        url.addTextChangedListener(new Change(){
            public void onTextChanged(CharSequence s,int start,int before,int count){
                preview(count>1||s.length()==0);
            }
        });
        url.setOnFocusChangeListener((v,focused)->{
            if(!focused&&needsLookup&&!busy&&dialog.isShowing())preview(true);
        });
        platform.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(AdapterView<?> p){}
            public void onItemSelected(AdapterView<?> p,View v,int pos,long id){
                if(position!=pos)preview(true);
            }
        });
        select(false);
    }

    abstract static class Change implements TextWatcher {
        public void beforeTextChanged(CharSequence s,int start,int count,int after){}
        public void afterTextChanged(Editable s){}
    }

    void select(boolean personal){
        agent=personal;
        if(agent)m.hideKeys(url);
        linkPanel.setVisibility(agent?View.GONE:View.VISIBLE);
        agentPanel.setVisibility(agent?View.VISIBLE:View.GONE);
        for(TextView tab:new TextView[]{linkTab,agentTab}){
            boolean active=agent==(tab==agentTab);
            tab.setSelected(active);tab.setTextColor(active?Main.GREEN:Main.MUTED);
            tab.setBackground(m.round(active?Color.WHITE:Color.TRANSPARENT,10));
        }
        dialog.getButton(-1).setText(agent?"下一步":eligible.isEmpty()?"添加":"重试");
        if(position<0)preview(false);
    }

    void suggest(String text){
        suggestion=text;
        if(edited)return;
        autofill=true;
        name.setText(text);name.setSelection(name.length());
        autofill=false;
    }

    void preview(boolean lookup){
        int ticket=++sequence;
        resetOffer();
        SourceLink prior=position==0?link:null;
        position=platform.getSelectedItemPosition();
        if(position<0)return;
        pending=needsLookup=false;help.setOnClickListener(null);
        choices.removeAllViews();scope.setVisibility(View.GONE);link=null;
        String raw=url.getText().toString().trim();
        if(raw.isEmpty())edited=false;
        suggest("");
        if(raw.length()>4096){help.setText("分享内容过长，请只粘贴主页链接");return;}
        url.setHint(position==0?"粘贴主页链接或分享文案":SourceEditor.HINTS[position-1]);
        List<String> urls=SourceInput.links(raw);
        if(urls.size()>1){
            help.setText("发现多个链接，请选择本次要添加的一个");
            for(String address:urls){
                TextView choice=m.action(address.split("[?#]",2)[0],()->{
                    url.setText(address);url.setSelection(url.length());
                });
                choice.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                choices.addView(choice);
            }
            return;
        }
        String address=urls.isEmpty()?raw:urls.get(0);
        String shortUrl=BiliShare.shortUrl(address);
        link=SourceInput.parse(address);
        if(position!=0){
            String kind=SourceEditor.KINDS[position-1];
            if(link!=null&&link.bili()&&kind.startsWith("bili_"))link=new SourceLink(kind,link.value,link.label);
            if(link!=null&&!kind.equals(link.kind))link=null;
            if(link==null&&urls.isEmpty())link=SourceInput.manual(kind,raw,SourceEditor.TYPES[position-1]);
            if(kind.equals("rss")&&address.startsWith("https://")&&link==null)
                link=new SourceLink(kind,address,android.net.Uri.parse(address).getHost());
            if(!kind.startsWith("bili_"))shortUrl=null;
        }
        if(shortUrl!=null){
            String path=shortUrl;
            if(!lookup){
                needsLookup=true;help.setText("点此向 B 站查询短链");
                help.setOnClickListener(v->preview(true));return;
            }
            help.setText("正在向 B 站解析个人空间…");
            url.postDelayed(()->resolveShort(path,ticket),400);
            return;
        }
        if(link==null){
            help.setText(position==1?"请使用公开 HTTPS 订阅地址，勿填入密钥。":position!=0?"请输入公开账号或对应主页链接。":
                raw.isEmpty()?"支持微博、X、B 站、YouTube、Telegram 和 RSS。公开账号将查询显示名。":
                "未识别，请粘贴完整的 HTTPS 主页链接，或在上方选择平台。");
            return;
        }
        if(link.bili()&&position==0){
            scope.setVisibility(View.VISIBLE);
            if(prior==null||!prior.kind.equals(link.kind)||!prior.value.equals(link.value))
                scope.check(scope.getChildAt(link.kind.equals("bili_dynamic")?1:0).getId());
        }
        if(link.label!=null)suggest(link.suggestedName());
        if("rss".equals(link.kind)){
            help.setText("RSS / Atom · 请确认链接不含密钥");return;
        }
        String identity=link.suggestedName();
        if(!lookup){
            needsLookup=true;
            help.setText(identity+" · 点此查询显示名");
            help.setOnClickListener(v->preview(true));return;
        }
        pending=true;
        help.setText(identity+" · 正在查询…");
        url.postDelayed(()->resolve(ticket),350);
    }

    boolean current(int ticket){
        return sequence==ticket&&dialog.isShowing()&&!busy&&version==m.version&&
                !m.isFinishing()&&!m.isDestroyed()&&session.equals(m.hub.generation());
    }
    void resolveShort(String path,int ticket){
        if(!current(ticket))return;
        java.util.concurrent.CompletableFuture.supplyAsync(()->{
            try{return m.resolveShare(path);}
            catch(java.io.IOException|RuntimeException unavailable){return null;}
        }).thenAccept(result->m.runOnUiThread(()->{
            if(!current(ticket))return;
            if(result==null){
                m.async(()->m.hub.call("sources/resolve","POST",new JSONObject()
                    .put("kind","bili_video").put("url",path),session),reply->{
                        if(!current(ticket))return;
                        String id=reply.optString("url");
                        if(!id.matches("[1-9][0-9]{0,19}")){shortError(ticket);return;}
                        url.setText("https://space.bilibili.com/"+id+
                                ("bili_dynamic".equals(reply.optString("kind"))?"/dynamic":""));
                        url.setSelection(url.length());
                        // Hub 已经预览过这个 UID，不重复发起查询。
                        sequence++;pending=false;
                        if(reply.optString("name").isEmpty()){unavailable(sequence);return;}
                        suggest(reply.optString("name"));
                        help.setText("B 站 · "+id+(position==0?" · 请选择关注内容":""));
                    },e->shortError(ticket));
                return;
            }
            url.setText("https://space.bilibili.com/"+result.value+
                ("bili_dynamic".equals(result.kind)?"/dynamic":""));
            url.setSelection(url.length());
        }));
    }

    void shortError(int ticket){
        if(!current(ticket))return;
        help.setText(R.string.space_retry);help.setOnClickListener(v->preview(true));
    }

    void resolve(int ticket){
        if(!current(ticket))return;
        SourceLink target=link;
        m.async(()->m.hub.call("sources/resolve","POST",new JSONObject().put("kind",target.kind)
                .put("url",target.value),session),reply->{
            if(!current(ticket))return;
            pending=false;
            String id=reply.getString("url");
            if(SourceInput.needsId(target)&&id.matches("UC[A-Za-z0-9_-]{22}"))
                link=new SourceLink("youtube",id,target.label);
            String display=reply.optString("name").trim();
            if(display.isEmpty()||SourceInput.needsId(link)){unavailable(ticket);return;}
            suggest(display);
            help.setText(target.suggestedName()+(target.bili()&&position==0?" · 请选择关注内容":""));
        },e->unavailable(ticket));
    }

    void unavailable(int ticket){
        if(!current(ticket))return;
        pending=false;
        help.setText(SourceInput.needsId(link)?"未能将 YouTube 用户名匹配到频道。点此重试，或粘贴 youtube.com/channel/UC… 地址。":
            link.suggestedName()+("x".equals(link.kind)?" · 已识别账号，暂未取得公开昵称。点此重试，添加时会验证帖子。":" · 未取得显示名，可自行修改或点此重试"));
        help.setOnClickListener(v->preview(true));
    }

    void setBusy(boolean active){
        busy=active;
        for(View control:new View[]{dialog.getButton(-1),dialog.getButton(-2),platform,url,name,
                category,linkTab,agentTab,help,savePending,scope.getChildAt(0),scope.getChildAt(1),scope.getChildAt(2)})
            control.setEnabled(!active);
        dialog.setCancelable(!active);
    }
    void resetOffer(){
        eligible.clear();
        savePending.setVisibility(View.GONE);
        if(!agent)dialog.getButton(-1).setText("添加");
    }
    void submit(boolean deferred){
        if(needsLookup){preview(true);return;}
        if(link==null){m.toast(help.getText().toString());return;}
        if(pending){m.toast("请等待账号查询完成");return;}
        if(SourceInput.needsId(link)){preview(true);return;}
        String custom=name.getText().toString().trim();
        String title=custom.isEmpty()?suggestion:custom;
        String value=link.value;
        boolean bili=position==0&&link.bili();
        int choice=scope.indexOfChild(scope.findViewById(scope.getCheckedRadioButtonId()));
        String[] selected=bili?link.kinds(choice):new String[]{link.kind};
        if(title.isEmpty()||value.isEmpty()||(selected[0].equals("rss")&&!value.startsWith("https://"))){
            help.setText("请填写名称和有效的地址或账号");return;
        }
        if(title.codePointCount(0,title.length())>(bili?55:60)){
            help.setText("名称过长，请缩短后重试");return;
        }
        String label=category.getText().toString().trim();
        if(label.codePointCount(0,label.length())>30){help.setText("分类名最多 30 字");return;}
        List<String> todo=new ArrayList<>();
        for(String kind:selected){
            String key=kind+":"+value;
            if(completed.containsKey(key))continue;
            if(deferred&&!eligible.contains(key))return;
            todo.add(kind);
        }
        if(todo.isEmpty()){finish("已保存，无需重复添加");return;}
        resetOffer();help.setOnClickListener(null);
        setBusy(true);help.setText(deferred?"正在保存待验证订阅…":"正在验证订阅…");
        m.hideKeys(url);
        m.async(()->{
            JSONObject result=new JSONObject();
            for(String kind:todo){
                if(!session.equals(m.hub.generation()))throw new java.io.IOException();
                String suffix=bili?(kind.equals("bili_video")?" · 视频":" · 动态"):"";
                try{
                    JSONObject input=new JSONObject().put("kind",kind).put("url",value)
                        .put("name",title+suffix).put("label",label);
                    if(deferred)input.put("pending",true);
                    JSONObject reply=m.hub.call("sources","POST",input,session);
                    result.put(kind,receipt(reply,deferred));
                }catch(Exception e){
                    if(!m.hub.paired())throw e;
                    result.put(kind,new JSONObject().put("error",SourceStatus.failure(kind,e))
                        .put("offer",!deferred&&e instanceof Hub.Problem p&&p.status==422&&p.supportsPending));
                }
            }
            return result;
        },result->report(result,selected,value),e->{setBusy(false);help.setText(Hub.message(e));});
    }
    static JSONObject receipt(JSONObject reply,boolean deferred) throws JSONException {
        Object flag=reply.opt("pending");
        if(reply.optLong("id")<=0||!(deferred?Boolean.TRUE.equals(flag):flag==null||Boolean.FALSE.equals(flag)))
            return new JSONObject().put("error","未确认保存，请先核对订阅列表和 Hub 版本。");
        return new JSONObject().put("saved",deferred?"已保存，待验证":"已添加");
    }
    void report(JSONObject result,String[] selected,String value) throws JSONException {
        setBusy(false);
        if(!current(sequence))return;
        int failures=0;
        StringJoiner report=new StringJoiner("\n");
        for(String kind:selected){
            String key=kind+":"+value;
            JSONObject row=result.optJSONObject(kind);
            if(row!=null&&row.has("saved"))completed.put(key,row.getString("saved"));
            String status=completed.get(key);
            if(status==null){
                failures++;
                status=row.getString("error");
                if(row.optBoolean("offer"))eligible.add(key);
            }
            report.add((selected.length==1?"":kind.equals("bili_video")?"视频 · ":"动态 · ")+status);
        }
        if(failures==0){finish(report.toString());return;}
        if(!completed.isEmpty())dialog.getButton(-2).setText("完成");
        dialog.getButton(-1).setText(failures<selected.length?"重试失败项":"重试");
        if(eligible.size()==failures){
            report.add("也可先保存，等 Hub 下次抓取时验证。");
            savePending.setVisibility(View.VISIBLE);
        }
        help.setText(report.toString());
        help.post(()->help.requestRectangleOnScreen(new android.graphics.Rect(0,0,help.getWidth(),help.getHeight())));
    }
    void finish(String message){
        dialog.dismiss();m.toast(message);
    }
}
