package cn.shiye.reader;

import android.animation.*;
import android.graphics.*;
import android.text.TextUtils;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;
import java.util.*;
import org.json.*;

/** 翻页时只移动内容和栏目指示线，保留标题、导航及两页各自的列表。 */
final class ReadingPager {
    private final Main m;
    private final String session;
    final FrameLayout host;
    final HorizontalScrollView strip;
    final LinearLayout tabs;
    final View indicator;
    final ArrayList<TextView> labels=new ArrayList<>();
    Pane current,neighbor;
    private ValueAnimator motion;
    private int from,target=-1;
    private float offset;
    private boolean accepted;
    boolean restoreSpot;
    private final TextView pullHint;

    final class Pane {
        final LinearLayout root=m.box(false);
        final TextView note=m.text("",14,Main.MUTED,false);
        final ListView list=new ReadingList(m,ReadingPager.this);
        final Main.Cards adapter;
        TextView organize;
        final ArrayList<JSONObject> rows;
        final String key;
        String next="";
        boolean cached;
        Pane(int index,ArrayList<JSONObject> data){
            rows=data;
            key=m.sections.visible.get(index);
            root.setBackgroundColor(Main.PAPER);
            m.pad(note,15,10);note.setGravity(Gravity.CENTER);note.setVisibility(View.GONE);root.addView(note);
            list.setDivider(null);list.setVerticalScrollBarEnabled(false);list.setCacheColorHint(Color.TRANSPARENT);
            adapter=m.new Cards(rows,key);
            if(adapter.hot!=null)root.addView(adapter.hot.bar,0);
            if("unread".equals(key)){
                organize=m.action("整理未读  ›",()->{
                    if(m.pager==ReadingPager.this&&current==this&&session.equals(m.hub.generation()))
                        UnreadDesk.show(m);
                });
                organize.setTag("unreadDesk");
                organize.setBackground(m.round(Main.MINT,12));
                organize.setVisibility(View.GONE);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(Main.MATCH,Main.WRAP);
                lp.setMargins(m.dp(16),m.dp(8),m.dp(16),0);
                root.addView(organize,0,lp);
            }
            list.setAdapter(adapter);m.watchBottom(list);
            m.add(root,list,Main.MATCH,0,1);
            host.addView(root,new FrameLayout.LayoutParams(-1,-1));
        }
        void attach(){
            m.list=list;m.note=note;m.cards=adapter;m.items=rows;m.unreadAction=organize;
            m.cacheKey=ReadingSections.route(key);
            if(cached)m.bindLocalSnapshot();
        }
        void restore(){
            // 只有内网单线路可直接显示旧快照。自动选择与远程都先按当前权限查询。
            if(m.hub.routesEnabled()||!m.hub.canReadLocalList())return;
            JSONObject snapshot=m.hub.cached(ReadingSections.route(key));
            if(adapter.hot!=null)snapshot=adapter.hot.prepare(snapshot);
            if(organize!=null&&snapshot.has("unread_total"))organize.setVisibility(View.VISIBLE);
            JSONArray data=snapshot.optJSONArray("items");
            // 空订阅需重新确认管理权限与首次抓取进度。
            if(data==null||data.length()==0&&"following".equals(key))return;
            cached=true;
            for(int i=0;i<data.length();i++)rows.add(data.optJSONObject(i));
            next=snapshot.isNull("next")?"":snapshot.optString("next","");
            adapter.more=!next.isEmpty();
            adapter.notifyDataSetChanged();
            JSONObject spot=m.hub.cached("columnSpot."+key);
            int index=position(rows,spot);
            if(!rows.isEmpty())list.setSelectionFromTop(index,spot.optInt("top"));
        }
    }

    ReadingPager(Main main){
        m=main;session=m.hub.generation();
        host=new FrameLayout(m);
        pullHint=m.text("下拉刷新",14,Main.GREEN,true);pullHint.setGravity(Gravity.CENTER);
        pullHint.setVisibility(View.INVISIBLE);
        host.addView(pullHint,new FrameLayout.LayoutParams(-1,m.dp(54)));
        LinearLayout bar=m.box(true);
        strip=new HorizontalScrollView(m);
        strip.setHorizontalScrollBarEnabled(false);strip.setFillViewport(true);
        FrameLayout track=new FrameLayout(m);
        tabs=m.box(true);
        track.addView(tabs,new FrameLayout.LayoutParams(-1,-1));
        indicator=new View(m);indicator.setBackground(m.round(Main.GREEN,2));
        track.addView(indicator,new FrameLayout.LayoutParams(m.dp(24),m.dp(3),Gravity.BOTTOM));
        strip.addView(track,new FrameLayout.LayoutParams(-2,-1));
        m.add(bar,strip,0,m.dp(46),1);
        ImageView settings=m.icon(R.drawable.ic_sections,"编辑栏目",this::edit);
        m.pad(settings,11,11);m.add(bar,settings,m.dp(44),m.dp(46),0);
        m.screen.addView(bar);m.line(m.screen);
        m.add(m.screen,host,-1,0,1);
        from=m.section;
        for(int i=0;i<m.sections.visible.size();i++){
            final int index=i;
            TextView t=m.text(m.sections.name(i),16,Main.MUTED,true);
            t.setGravity(Gravity.CENTER);t.setSingleLine();t.setMaxWidth(m.dp(155));
            t.setEllipsize(TextUtils.TruncateAt.END);m.pad(t,9,0);
            t.setMinimumWidth(m.dp(48));
            t.setOnClickListener(v->select(index));
            t.setOnLongClickListener(v->{edit();return true;});
            t.setContentDescription(m.sections.name(i));
            labels.add(t);m.add(tabs,t,-2,-1,1);
        }
        tabs.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(motion==null&&neighbor==null)rest();});
        current=new Pane(from,m.items);current.attach();
        tabs.post(this::rest);
        warmAdjacent();
    }
    // 仅空闲时预取尚无快照的相邻内置栏目。禁止用预取重排已读过的页面。
    private void warmAdjacent(){
        int version=m.version;
        if(session.isEmpty()||m.hub.routesEnabled())return;
        host.postDelayed(()->{
            if(m.isDestroyed()||m.pager!=this||m.version!=version||m.loading)return;
            for(int index:new int[]{m.section+1,m.section-1}){
                if(index<0||index>=labels.size())continue;
                String key=m.sections.visible.get(index),route=ReadingSections.route(key);
                if(ReadingSections.group(key)||m.hub.prefs.contains(route))continue;
                m.hub.execute(()->{
                    if(!session.equals(m.hub.generation()))return;
                    try{
                        JSONObject result=m.hub.call(route,"GET",null);
                        m.runOnUiThread(()->{
                            if(!m.isDestroyed()&&m.pager==this&&m.version==version&&session.equals(m.hub.generation())
                                &&!m.hub.prefs.contains(route))m.hub.save(route,result);
                        });
                    }catch(Exception ignored){/* 首次实际打开时正常重试。 */}
                });
            }
        },700);
    }
    private void edit(){
        finish();
        m.startActivityForResult(new android.content.Intent(m,SectionEditor.class),Main.EDIT_SECTIONS);
    }
    void revealNames(boolean yes){
        m.sections.revealNames(yes);
        for(int i=0;i<labels.size();i++){
            String name=m.sections.name(i);
            if(!name.contentEquals(labels.get(i).getText())){
                labels.get(i).setText(name);labels.get(i).setContentDescription(name);
            }
        }
    }
    void rename(int index){
        TextView label=labels.get(index);
        label.setText(m.sections.name(index));label.setContentDescription(m.sections.name(index));
        tabs.post(()->{if(motion==null&&neighbor==null)rest();});
    }
    void select(int next){
        finish();
        if(next==m.section){m.list.smoothScrollToPosition(0);return;}
        prepare(next);move(0);settle(true,0);
    }
    private void prepare(int next){
        if(neighbor!=null&&target==next)return;
        if(neighbor!=null){host.removeView(neighbor.root);rest();}
        from=m.section;target=next;
        String key=m.sections.visible.get(next);
        neighbor=new Pane(next,new ArrayList<>());
        neighbor.restore();
        if(neighbor.rows.isEmpty()){
            neighbor.note.setText(!neighbor.cached?"正在读取…":ReadingSections.emptyHint(key));
            neighbor.note.setVisibility(View.VISIBLE);
        }
    }
    void drag(float dx){
        int next=m.section+(dx<0?1:-1);
        int width=host.getWidth();
        if(next<0||next>=labels.size()){
            if(neighbor!=null){host.removeView(neighbor.root);neighbor=null;target=-1;rest();}
            offset=dx*.12f;current.root.setTranslationX(offset);
            return;
        }
        prepare(next);
        move(Math.max(-width,Math.min(width,dx)));
    }
    private void move(float x){
        offset=x;
        current.root.setTranslationX(x);
        if(neighbor==null)return;
        int w=host.getWidth(),sign=Integer.compare(target,from);
        neighbor.root.setTranslationX(x+sign*w);
        float progress=Math.min(1,Math.abs(x)/Math.max(1,w));
        style(labels.get(from),1-progress);style(labels.get(target),progress);
        locate(center(from)+(center(target)-center(from))*progress);
    }
    private float center(int i){
        TextView v=labels.get(i);return v.getLeft()+v.getWidth()*.5f;
    }
    private void locate(float x){
        indicator.setTranslationX(x-m.dp(12));
        strip.scrollTo(Math.round(x-strip.getWidth()*.5f),0);
    }
    private void style(TextView t,float p){
        float scale=.94f+.09f*p;
        t.setScaleX(scale);t.setScaleY(scale);
        t.setTextColor(Color.rgb(Math.round(87*(1-p)),Math.round(109-5*p),Math.round(112-27*p)));
    }
    private void rest(){
        for(int i=0;i<labels.size();i++){
            labels.get(i).setSelected(i==m.section);
            style(labels.get(i),i==m.section?1:0);
        }
        locate(center(m.section));
    }
    void settle(boolean commit,float velocity){
        remember();
        accepted=commit&&neighbor!=null;
        float end=accepted?host.getWidth()*Integer.compare(from,target):0;
        if(accepted){
            m.section=target;m.version++;m.loading=false;
            m.sourceStatus=null;m.offline=false;m.cursor=neighbor.next;m.savedIndex=m.savedTop=0;
            neighbor.attach();
            restoreSpot=!neighbor.cached;
            if(!neighbor.cached)m.load(false);
            m.list.announceForAccessibility(m.sections.name(target));
        }
        float distance=Math.abs(end-offset);
        float fraction=distance/Math.max(1,host.getWidth());
        int ms=(int)(165+165*fraction);
        if(velocity>0)ms=Math.min(ms,Math.max(140,Math.round(distance*1600/velocity)));
        motion=ValueAnimator.ofFloat(offset,end);
        motion.setDuration(ms);
        motion.setInterpolator(new PathInterpolator(.2f,.72f,.2f,1));
        motion.addUpdateListener(a->move((float)a.getAnimatedValue()));
        motion.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator a){
                if(accepted){host.removeView(current.root);current=neighbor;}
                else if(neighbor!=null)host.removeView(neighbor.root);
                neighbor=null;target=-1;offset=0;accepted=false;motion=null;
                current.root.setTranslationX(0);rest();warmAdjacent();
            }
        });
        motion.start();
    }
    void finish(){if(motion!=null)motion.end();}
    static int position(List<JSONObject> rows,JSONObject spot){
        for(String field:new String[]{"id","next"})if(spot.has(field))
            for(int i=0;i<rows.size();i++)if(spot.optString(field).equals(rows.get(i).optString("id")))return i;
        return Math.max(0,Math.min(rows.size()-1,spot.optInt("index")));
    }
    private Pane activePane(){
        return accepted&&neighbor!=null&&m.list==neighbor.list?neighbor:current;
    }
    JSONObject visibleSpot(){
        Pane page=activePane();
        if(page==null||page.list.getChildCount()==0||page.rows.isEmpty())return null;
        if(page.adapter.hot!=null&&page.adapter.hot.board!=0)return null;
        int i=Math.max(0,Math.min(page.list.getFirstVisiblePosition(),page.rows.size()-1));
        try{
            JSONObject spot=new JSONObject().put("index",i).put("top",page.list.getChildAt(0).getTop())
                .put("id",page.rows.get(i).optString("id"));
            if(i+1<page.rows.size())spot.put("next",page.rows.get(i+1).optString("id"));
            return spot;
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    void remember(){
        if(!m.hub.paired())return;
        JSONObject spot=visibleSpot();
        if(spot==null)return;
        synchronized(Hub.class){
            if(session.equals(m.hub.generation()))
                m.hub.prefs.edit().putString("columnSpot."+activePane().key,spot.toString()).apply();
        }
    }
    boolean resumeColumn(){
        if(!m.hub.prefs.contains("columnSpot."+current.key))return false;
        current.restore();
        if(!current.cached){restoreSpot=true;return false;}
        m.bindLocalSnapshot();
        m.cursor=current.next;m.pageHint();m.checkCache(false);return true;
    }
    void pull(float distance){
        float y=Math.min(m.dp(88),Math.max(0,distance*.55f));
        current.root.animate().cancel();current.root.setTranslationY(y);
        pullHint.setVisibility(View.VISIBLE);
        pullHint.setTranslationY((y-m.dp(54))/2);
        pullHint.setText(y>=m.dp(54)?"松开刷新":"下拉刷新");
    }
    void release(boolean refresh){
        current.root.animate().translationY(0).setDuration(180).withEndAction(()->pullHint.setVisibility(View.INVISIBLE)).start();
        if(refresh)m.refresh();
    }
}
