package cn.shiye.reader;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 仅在当前订阅页读取验证进度，不触发重复抓取，不保存分享码。 */
final class SourceValidation {
    private static final int[] DELAYS={1500,3000,6000,10000,15000,25000};
    private final Main m;
    private final int version;
    private final String session;
    private final Set<Integer> ids=new HashSet<>();
    private final ScrollView scroll;
    private final LinearLayout content;
    private final TextView status;
    private final View search;
    private final boolean imported;
    private int step;
    private boolean reading;
    private String snapshot;
    private final Runnable poll=this::check;
    SourceGroups groups;

    SourceValidation(Main m,JSONObject result,JSONArray added,ScrollView scroll,LinearLayout content,
                     TextView status,View search)throws JSONException{
        this.m=m;this.scroll=scroll;this.content=content;this.status=status;this.search=search;
        version=m.version;session=m.hub.generation();
        groups=new SourceGroups(m,result,this);
        snapshot=result.getJSONArray("sources").toString();
        imported=added!=null&&added.length()>0;
        if(imported){
            for(int i=0;i<added.length();i++)if(added.optInt(i)>0)ids.add(added.optInt(i));
        }else{
            for(JSONObject row:groups.active)if(SourceStatus.waiting(row))ids.add(row.optInt("id"));
        }
    }

    void show(){
        groups.render(content);
        status.setTag("validation");
        status.setOnClickListener(v->{step=0;check();});
        status.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewDetachedFromWindow(View v){v.removeCallbacks(poll);}
            public void onViewAttachedToWindow(View v){}
        });
        update();
    }

    void retry(){step=0;check();}

    void restart(){
        step=0;
        update();
    }

    void update(){
        status.removeCallbacks(poll);
        if(groups.discovering){
            status.setVisibility(View.GONE);
            if(!reading&&step<DELAYS.length&&groups.discovery.pending())
                status.postDelayed(poll,DELAYS[step++]);
            return;
        }
        int pending=0,ok=0,failed=0,empty=0;
        boolean automatic=false;
        for(JSONObject row:groups.active){
            if(!ids.contains(row.optInt("id"))||!row.optBoolean("enabled"))continue;
            if(SourceStatus.waiting(row)){
                pending++;
                if(row.optBoolean("automatic",true)&&!row.optBoolean("quota_blocked")&&
                        row.optBoolean("verification_due",true))automatic=true;
            }else if(SourceStatus.awaitingContent(row))empty++;
            else if(SourceStatus.failed(row))failed++;
            else if("ok".equals(row.optString("status")))ok++;
        }
        if(pending==0&&(!imported||ok+failed+empty==0)){
            status.setVisibility(View.GONE);return;
        }
        status.setVisibility(View.VISIBLE);
        status.setTextColor(failed==0?Main.GREEN:Main.MUTED);
        StringBuilder text=new StringBuilder(imported?"本次导入":"验证进度");
        if(ok>0)text.append(" · 已通过 ").append(ok);
        if(pending>0)text.append(" · 待验证 ").append(pending);
        if(empty>0)text.append(" · 暂无内容 ").append(empty);
        if(failed>0)text.append(" · 异常 ").append(failed);
        if(automatic&&step<DELAYS.length){
            status.postDelayed(poll,DELAYS[step++]);
        }else if(pending>0)text.append(" · 点此更新进度");
        status.setText(text);
    }

    private boolean current(){
        return m.version==version&&status.isAttachedToWindow()&&"sources".equals(m.page)&&
                session.equals(m.hub.generation())&&!m.isDestroyed()&&!m.isFinishing();
    }
    private boolean editing(){
        return !m.hasWindowFocus()||search.getVisibility()==View.VISIBLE||
                m.sessionDialog!=null&&m.sessionDialog.isShowing();
    }
    private void check(){
        if(!current()||reading)return;
        status.removeCallbacks(poll);
        if(editing()){update();return;}
        reading=true;
        long network=m.hub.network();
        String binding=m.hub.routeBinding();
        m.async(true,()->m.hub.call("sources","GET",null,session),result->{
            reading=false;
            if(!current())return;
            if(network!=m.hub.network()||!binding.equals(m.hub.routeBinding())||
                    Hub.remoteResult(result)&&!result.optBoolean("manage")){
                m.sources();return;
            }
            if(editing()){update();return;}
            if(groups.discovering){
                groups.discovery.progress(result.getJSONArray("sources"));
                update();return;
            }
            // 没有状态变化时，保留当前列表、折叠状态和滚动位置。
            String rows=result.getJSONArray("sources").toString();
            if(snapshot.equals(rows)){update();return;}
            int top=scroll.getScrollY();
            SourceGroups next=new SourceGroups(m,result,this);
            next.failedOnly=groups.failedOnly&&next.failures>0;
            snapshot=rows;
            groups=next;
            groups.render(content);
            update();
            scroll.post(()->{if(current())scroll.scrollTo(0,top);});
        },error->{
            reading=false;
            if(!current())return;
            if(error instanceof Hub.Problem problem&&problem.denied()){m.sources();return;}
            if(groups.discovering){groups.discovery.progress(null);return;}
            status.setText("暂时无法更新验证进度，点此重试");
        });
    }
}
