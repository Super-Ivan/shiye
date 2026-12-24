package cn.shiye.reader;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

/** 整理页只持有当前窗口的未读摘要、选择与最近一次撤销凭据。 */
final class UnreadDesk {
    private static final int LIMIT=60;
    private final Main m;
    private final String session,binding;
    private final long network;
    private final int version;
    private final List<JSONObject> rows=new ArrayList<>();
    private final List<Integer> starts=new ArrayList<>();
    private final Set<String> seen=new HashSet<>(),selected=new LinkedHashSet<>();
    private final Articles adapter=new Articles();
    private JSONArray groups=new JSONArray(),sources=new JSONArray();
    private Object filter;
    private String label="",cursor="",undo="";
    private volatile int request;
    private int changed;
    private long deadline;
    private boolean loading,failed,writing;
    private ListView list;
    private LinearLayout actions;
    private TextView group,source,count,all,mark,more,restore;

    /** 仅供从详情返回，不保留旧列表、弹窗或 Activity 引用。 */
    static final class State {
        final String session,binding,label,undo;
        final long network,deadline;
        final Object filter;
        final int changed;
        State(UnreadDesk desk){
            session=desk.session;binding=desk.m.hub.routeBinding();network=desk.m.hub.network();
            filter=desk.filter;label=desk.label;
            undo=desk.undo;deadline=desk.deadline;changed=desk.changed;
        }
    }

    static void show(Main m){
        State state=m.unreadDesk;
        m.unreadDesk=null;
        m.begin("unreadDesk");
        UnreadDesk desk=new UnreadDesk(m);
        if(state!=null&&state.session.equals(desk.session)&&state.binding.equals(m.hub.routeBinding())
                &&state.network==m.hub.network()){
            desk.filter=state.filter;desk.label=state.label;
            desk.undo=state.undo;desk.deadline=state.deadline;desk.changed=state.changed;
        }
        m.deskView=desk;
        desk.build();
    }

    private UnreadDesk(Main m){
        this.m=m;
        session=m.hub.generation();
        binding=m.hub.routeBinding();
        network=m.hub.network();
        version=m.version;
    }

    boolean stillCurrent(){
        return active()&&network==m.hub.network()&&binding.equals(m.hub.routeBinding());
    }

    private boolean active(){
        return version==m.version&&!m.isFinishing()&&!m.isDestroyed()
                &&!session.isEmpty()&&session.equals(m.hub.generation());
    }

    private void build(){
        LinearLayout header=m.header("未读整理",true);
        TextView refresh=m.action("刷新",this::refresh);
        refresh.setTag("unreadRefresh");header.addView(refresh);
        LinearLayout filters=m.box(true);m.pad(filters,12,0);m.screen.addView(filters);
        group=picker(filters,true);m.add(filters,new Space(m),m.dp(8),1,0);
        source=picker(filters,false);
        LinearLayout summary=m.box(true);m.pad(summary,16,0);m.screen.addView(summary);
        count=m.text("",14,Main.MUTED,false);count.setTag("unreadCount");m.fill(summary,count);
        all=m.action("全选本页",this::selectPage);all.setTag("unreadAll");
        m.pad(all,4,6);summary.addView(all);
        m.line(m.screen);
        list=new ListView(m);list.setTag("unreadList");
        more=m.action("",()->{if(failed||!cursor.isEmpty())load();});
        more.setTag("unreadMore");list.addFooterView(more,null,false);
        list.setAdapter(adapter);
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView v,int state){}
            public void onScroll(AbsListView v,int first,int visible,int total){
                if(visible>0&&first+visible>=total-2&&!failed&&!cursor.isEmpty())load();
            }
        });
        m.add(m.screen,list,Main.MATCH,0,1);
        restore=m.action("",this::undoLast);restore.setTag("unreadUndo");
        restore.setBackground(m.round(Main.MINT,14));restore.setVisibility(View.GONE);
        LinearLayout.LayoutParams banner=new LinearLayout.LayoutParams(Main.MATCH,Main.WRAP);
        banner.setMargins(m.dp(14),m.dp(8),m.dp(14),m.dp(10));m.screen.addView(restore,banner);
        actions=m.box(true);m.pad(actions,12,8);m.screen.addView(actions);
        TextView clear=m.action("清除选择",()->{
            if(active()&&!writing){selected.clear();updateSelection();}
        });
        clear.setTag("unreadClear");actions.addView(clear);
        mark=m.primary("",this::confirm);mark.setTag("unreadMark");m.fill(actions,mark);
        countdown.run();
        reload();
    }

    private TextView picker(LinearLayout parent,boolean byGroup){
        TextView button=m.action("",()->{
            if(!active()||writing)return;
            JSONArray options=byGroup?groups:sources;
            String[] names=new String[options.length()+1];
            names[0]="全部未读";
            for(int i=0;i<options.length();i++){
                JSONObject item=options.optJSONObject(i);
                names[i+1]=item.optString("name")+"  ·  "+item.optInt("count")+" 篇";
            }
            m.sourceMenu(new AlertDialog.Builder(m).setTitle(byGroup?"按分组筛选":"按来源筛选")
                    .setItems(names,(dialog,index)->{
                        if(!active()||writing)return;
                        JSONObject choice=index==0?null:options.optJSONObject(index-1);
                        Object next=choice==null?null:choice.opt("id");
                        if(Objects.equals(next,filter))return;
                        Runnable change=()->{
                            if(!active()||writing)return;
                            filter=next;
                            label=choice==null?"":choice.optString("name");
                            reload();
                        };
                        if(selected.isEmpty()){change.run();return;}
                        m.sourceMenu(new AlertDialog.Builder(m).setTitle("切换未读范围？")
                                .setMessage("将清除已选的 "+selected.size()+" 篇，文章仍保持未读。")
                                .setNegativeButton("取消",null)
                                .setPositiveButton("清除并切换",(d,i)->change.run()));
                    }));
        });
        button.setTag(byGroup?"unreadGroup":"unreadSource");
        button.setSingleLine();button.setEllipsize(TextUtils.TruncateAt.END);
        m.pad(button,8,6);m.fill(parent,button);return button;
    }

    private void reload(){
        if(!active()||writing)return;
        boolean grouped=filter instanceof String,bySource=filter instanceof Number;
        group.setText(m.getString(R.string.catalog_picker,grouped?label:"按分组"));
        source.setText(m.getString(R.string.catalog_picker,bySource?label:"按来源"));
        group.setBackground(m.round(grouped?Main.MINT:0xffeef1ee,12));
        source.setBackground(m.round(bySource?Main.MINT:0xffeef1ee,12));
        request++;loading=false;cursor="";
        rows.clear();starts.clear();selected.clear();seen.clear();
        groups=new JSONArray();sources=new JSONArray();
        count.setText("正在统计未读…");
        updateSelection();list.setSelection(0);
        load();
    }

    private JSONObject page(Object scope,String next)throws Exception{
        JSONObject query=new JSONObject();
        if(scope!=null)query.put(scope instanceof String?"group_id":"source",scope);
        if(!next.isEmpty())query.put("cursor",next);
        return m.hub.call("unread","POST",query,session);
    }

    // 先在后台读回已展开的页。全部成功后一起替换，弱网时仍能操作原列表。
    private void refresh(){
        if(!active()||writing||loading)return;
        if(rows.isEmpty()){reload();return;}
        loading=true;
        int ticket=++request,pages=starts.size();
        Set<String> anchors=new HashSet<>(selected);
        anchors.add(rows.get(Math.max(0,Math.min(rows.size()-1,list.getFirstVisiblePosition()))).optString("id"));
        Object scope=filter;
        long started=SystemClock.elapsedRealtime();
        CharSequence previous=count.getText();
        count.setText("正在刷新未读…");
        List<JSONObject> fresh=new ArrayList<>();
        List<Integer> offsets=new ArrayList<>();
        Set<String> ids=new HashSet<>();
        m.async(true,()->{
            String next="";
            JSONObject first=null;
            // 新文章可能把原锚点向后挤一页，最多补读这一页。
            for(int n=0;n<pages||n==pages&&!ids.containsAll(anchors);n++){
                if(m.version!=version||ticket!=request||!session.equals(m.hub.generation()))return null;
                JSONObject result=page(scope,next);
                if(first==null)first=result;
                append(result.getJSONArray("items"),fresh,offsets,ids);
                String following=result.isNull("next")?"":result.optString("next");
                next=following.equals(next)?"":following;
                if(next.isEmpty())break;
            }
            return first.put("next",next);
        },result->{
            if(ticket!=request||!active()||result==null)return;
            if(!result.optString("next").isEmpty()&&!ids.containsAll(selected)){
                // 已勾选的文章可能被挤到更后面，不静默丢弃，也不允许操作看不见的文章。
                loading=false;count.setText(previous);
                m.toast("未能核对全部勾选，已保留原列表。请先整理已选文章。");
                return;
            }
            int position=Math.max(0,Math.min(rows.size()-1,list.getFirstVisiblePosition()));
            int top=list.getChildAt(0)==null?0:list.getChildAt(0).getTop();
            String anchor=rows.get(position).optString("id");
            for(int i=0;i<fresh.size();i++)if(anchor.equals(fresh.get(i).optString("id"))){position=i;break;}
            groups=result.getJSONArray("groups");sources=result.getJSONArray("sources");
            rows.clear();rows.addAll(fresh);starts.clear();starts.addAll(offsets);
            seen.clear();seen.addAll(ids);
            cursor=result.optString("next");
            if(selected.retainAll(ids))m.toast("已移除未在刷新结果中找到的勾选");
            latest(result,started);
            loaded(scope,result);
            if(!rows.isEmpty())list.setSelectionFromTop(Math.min(position,rows.size()-1),top);
        },error->{
            if(ticket!=request||!active())return;
            if(error instanceof Hub.Problem p&&p.denied()){
                m.invalidateUnread();m.onBackPressed();return;
            }
            loading=false;count.setText(previous);
            m.toast("刷新失败，已保留原列表和勾选");
        });
    }

    private static void append(JSONArray items,List<JSONObject> rows,List<Integer> starts,Set<String> seen){
        int size=rows.size();
        for(int i=0;i<items.length();i++){
            JSONObject row=items.optJSONObject(i);
            if(row!=null&&!row.isNull("id")&&seen.add(row.optString("id")))rows.add(row);
        }
        if(rows.size()>size)starts.add(size);
    }

    private void load(){
        if(!active()||loading||writing)return;
        loading=true;failed=false;more.setText("正在加载…");
        int ticket=++request;
        Object scope=filter;
        String next=cursor;
        long started=SystemClock.elapsedRealtime();
        m.async(true,()->page(scope,next),result->{
            if(ticket!=request||!active())return;
            if(next.isEmpty())latest(result,started);
            groups=result.getJSONArray("groups");sources=result.getJSONArray("sources");
            append(result.getJSONArray("items"),rows,starts,seen);
            String following=result.isNull("next")?"":result.optString("next");
            cursor=following.equals(next)?"":following;
            loaded(scope,result);
        },error->{
            if(ticket!=request||!active())return;
            loading=false;failed=true;
            if(rows.isEmpty())count.setText("未能读取未读列表");
            more.setEnabled(true);more.setTextColor(Main.GREEN);
            more.setText(m.getString(R.string.retry,Hub.message(error)));
        });
    }

    private void latest(JSONObject result,long started){
        if(result.has("latest")){
            JSONObject latest=result.optJSONObject("latest");
            restore.removeCallbacks(countdown);
            undo=latest==null?"":latest.optString("undo");
            if(latest!=null){
                changed=latest.optInt("changed");
                deadline=started+1000L*Math.min(60,latest.optInt("expires_in"));
            }
            countdown.run();
        }
    }

    private void loaded(Object scope,JSONObject result){
        loading=false;failed=false;
        int total=result.optInt("total");
        count.setText(scope==null?m.getString(R.string.unread_all,total):
                m.getString(R.string.unread_scope,result.optInt("count"),total));
        more.setText(!cursor.isEmpty()?"加载更多":rows.isEmpty()?"这里没有未读文章":"已显示全部未读");
        more.setTextColor(cursor.isEmpty()?Main.MUTED:Main.GREEN);
        more.setTextSize(14);
        more.setEnabled(!cursor.isEmpty());
        updateSelection();
    }

    private void updateSelection(){
        all.setEnabled(!writing&&!rows.isEmpty());all.setAlpha(all.isEnabled()?1f:0.4f);
        actions.setVisibility(selected.isEmpty()?View.GONE:View.VISIBLE);
        mark.setText(writing?"正在处理…":m.getString(R.string.unread_mark,selected.size()));
        mark.setEnabled(!writing);
        all.setText(selected.size()>=LIMIT?"已选 60 篇":"全选本页");
        adapter.notifyDataSetChanged();
    }

    private void selectPage(){
        if(!active()||writing||starts.isEmpty())return;
        // 用服务端每次实际返回的分页边界，末页与去重后的页都可能不足 30 篇。
        int first=list.getFirstVisiblePosition(),page=starts.size()-1;
        // 很短的末页无法滚到窗口首行，滚到底时仍能选中这页。
        if(first==0||list.canScrollVertically(1)||!cursor.isEmpty()){
            while(page>0&&starts.get(page)>first)page--;
        }
        int end=page+1<starts.size()?starts.get(page+1):rows.size();
        Set<String> batch=new LinkedHashSet<>(selected);
        for(int i=starts.get(page);i<end;i++)batch.add(rows.get(i).optString("id"));
        if(batch.size()>LIMIT){m.toast("一次最多选择 60 篇，请先整理已选文章");return;}
        selected.addAll(batch);updateSelection();
        mark.announceForAccessibility(mark.getText());
    }

    private void confirm(){
        if(!active()||writing||selected.isEmpty())return;
        String scope=filter==null?"全部未读":(filter instanceof String?"分组":"来源")+"「"+label+"」";
        JSONArray ids=new JSONArray(selected);
        m.sourceMenu(new AlertDialog.Builder(m).setTitle("将选中的 "+ids.length()+" 篇标为已读？")
                .setMessage("当前范围为"+scope+"，只处理已勾选的文章。可在本页 60 秒内撤销最近一次操作。")
                .setNegativeButton("取消",null)
                .setPositiveButton("标为已读",(d,i)->write(ids)));
    }

    private void write(JSONArray ids){
        if(!active()||writing)return;
        boolean marking=ids!=null;
        String token=undo;
        long started=SystemClock.elapsedRealtime();
        undo="";restore.removeCallbacks(countdown);restore.setVisibility(View.GONE);
        writing=true;request++;loading=false;
        updateSelection();restore.setEnabled(false);
        m.async(()->{
            JSONObject body=new JSONObject().put("action",marking?"mark":"undo");
            if(marking)body.put("ids",ids);else body.put("undo",token);
            return m.hub.call("unread","POST",body,session);
        },result->{
            if(!active())return;
            changed=result.getInt("changed");
            undo=marking&&!result.isNull("undo")?result.optString("undo"):"";
            deadline=started+1000L*Math.min(60,result.optInt("expires_in"));
            if(!marking)m.toast(changed==0?"操作已过期或状态已改变":("已恢复 "+changed+" 篇未读"));
            else if(undo.isEmpty())m.toast("已标为已读 "+changed+" 篇");
            finishWrite();
        },error->{
            if(!active())return;
            m.toast("未确认操作结果，请核对刷新后的列表");
            finishWrite();
        });
    }

    private void finishWrite(){
        writing=false;m.invalidateUnread();
        restore.removeCallbacks(countdown);countdown.run();
        reload();
    }

    private void undoLast(){
        if(!active()||writing||undo.isEmpty())return;
        if(SystemClock.elapsedRealtime()>=deadline){m.toast("撤销时间已过");return;}
        write(null);
    }

    private final Runnable countdown=new Runnable(){
        public void run(){
            if(!active())return;
            long time=deadline-SystemClock.elapsedRealtime();
            if(time<=0||undo.isEmpty()){
                undo="";restore.setVisibility(View.GONE);return;
            }
            restore.setVisibility(View.VISIBLE);restore.setEnabled(!writing);
            restore.setText(m.getString(R.string.unread_undo,changed,(time+999)/1000));
            restore.postDelayed(this,Math.min(time,1000));
        }
    };

    private final class Articles extends BaseAdapter {
        public int getCount(){return rows.size();}
        public JSONObject getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View view,ViewGroup parent){
            Cell cell=view==null?new Cell():(Cell)view.getTag();
            cell.bind(getItem(i));return cell.row;
        }
    }

    private final class Cell {
        final LinearLayout row=m.box(true),article=m.box(false);
        final CheckBox check=new CheckBox(m);
        final TextView meta=m.text("",13,Main.GREEN,false),title=m.text("",17,Main.INK,true);
        Cell(){
            row.setTag(this);m.pad(row,6,0);
            check.setButtonTintList(ColorStateList.valueOf(Main.GREEN));
            m.add(row,check,m.dp(48),m.dp(52),0);
            m.pad(article,2,12);m.fill(row,article);
            meta.setMaxLines(1);meta.setEllipsize(TextUtils.TruncateAt.END);
            title.setMaxLines(3);title.setEllipsize(TextUtils.TruncateAt.END);
            article.addView(meta);m.gap(article,4);article.addView(title);
        }
        void bind(JSONObject item){
            String id=item.optString("id"),name=item.optString("title");
            title.setText(name.isEmpty()?"无标题":name);
            meta.setText(m.getString(R.string.unread_source,item.optBoolean("starred")?"★  ":"",
                    item.optString("source_name"),m.when(item.optLong("published"))));
            article.setTag("unreadItem:"+id);check.setTag("unreadCheck:"+id);
            article.setOnClickListener(v->{
                if(!active()||writing)return;
                if(!selected.isEmpty()){check.performClick();return;}
                m.unreadDesk=new State(UnreadDesk.this);
                m.openDeskItem(item);
            });
            check.setContentDescription("选择 "+title.getText());
            check.setChecked(selected.contains(id));check.setEnabled(!writing);
            check.setOnClickListener(v->{
                if(!active()||writing)return;
                if(!check.isChecked())selected.remove(id);
                else if(selected.size()>=LIMIT){check.setChecked(false);m.toast("一次最多选择 60 篇");return;}
                else selected.add(id);
                updateSelection();
            });
            row.setBackgroundColor(selected.contains(id)?Main.MINT:Main.PAPER);
        }
    }
}
