package cn.shiye.reader;

import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.JSONObject;

/** 只有按下完成后才替换本机的栏目布局。 */
public final class SectionEditor extends ReaderActivity {
    private String session,binding;
    private long network;
    private TextView done;
    private int epoch;
    private ReadingSections model;
    private LinearLayout body,rows;
    private ScrollView scroll;
    private String status="正在核对分组…";

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(!bindSession(state))return;
        session=hub.generation();
        if(session.isEmpty()){finish();return;}
        screen=box(false);screen.setBackgroundColor(PAPER);setContentView(screen);
        LinearLayout header=header("编辑栏目",true);
        done=primary("完成",()->{
            if(!sameScope()){checkGroups();return;}
            if(model!=null&&session.equals(hub.generation())){
                model.save(hub);setResult(RESULT_OK);finish();
            }
        });
        pad(done,17,8);done.setMinHeight(dp(40));header.addView(done);line(screen);
        scroll=new ScrollView(this);body=box(false);pad(body,16,10);scroll.addView(body);add(screen,scroll,MATCH,0,1);
        checkGroups();
    }
    @Override protected void onRestart(){
        super.onRestart();
        checkGroups();
    }
    private boolean sameScope(){
        return session.equals(hub.generation())&&network==hub.network()&&binding.equals(hub.routeBinding());
    }
    private void checkGroups(){
        if(!session.equals(hub.generation())){finish();return;}
        int current=++epoch;
        network=hub.network();binding=hub.routeBinding();
        done.setEnabled(false);model=null;
        body.removeAllViews();
        body.addView(text("正在核对分组…",14,MUTED,false));
        hub.execute(()->{
            JSONObject result=null;
            boolean allowOffline=false;
            try{result=hub.get("sources");}
            catch(Exception e){allowOffline=!(e instanceof Hub.Problem p&&p.denied())&&hub.offlineNames();}
            JSONObject catalog=result;
            boolean offline=allowOffline;
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||current!=epoch)return;
                if(!session.equals(hub.generation())){finish();return;}
                if(!sameScope()){unavailable("连接范围已变化，请重新核对。");return;}
                if(!offline&&(catalog==null||!Hub.completeRead(catalog)||catalog.optJSONObject("group_ids")==null)){
                    unavailable("暂时无法确认完整栏目权限，已保留本机布局。");
                    return;
                }
                model=new ReadingSections(hub);
                if(!offline){
                    model.setGroups(catalog.optJSONObject("group_ids"));
                    model.visible.retainAll(model.titles.keySet());
                    if(model.visible.isEmpty())model.visible.add("following");
                }
                model.revealNames(true);
                done.setEnabled(true);
                status=offline?"未取得最新分组，显示本机记录":"";
                render();
            });
        });
    }
    private void unavailable(String message){
        body.removeAllViews();
        body.addView(text(message,14,MUTED,false));
        body.addView(action("重新核对",this::checkGroups));
    }
    private void render(){
        body.removeAllViews();
        LinearLayout head=box(true);body.addView(head);
        fill(head,text("显示的栏目",17,INK,true));
        head.addView(action("恢复默认",()->{
            model.visible.clear();model.visible.addAll(ReadingSections.layout(null,model.titles.keySet()));
            model.aliases.clear();render();scroll.scrollTo(0,0);
        }));
        body.addView(text("拖动左侧手柄排序，点名称可改名。首项是启动时打开的栏目。",13,MUTED,false));
        gap(body,10);rows=box(false);rows.setBackground(round(Color.WHITE,16));body.addView(rows);
        for(String key:model.visible)addRow(key);
        for(boolean personal:new boolean[]{false,true}){
            List<String> hidden=new ArrayList<>();
            for(String key:model.titles.keySet())if(ReadingSections.group(key)==personal&&!model.visible.contains(key))hidden.add(key);
            if(!personal&&hidden.isEmpty())continue;
            gap(body,20);body.addView(text(personal?"我的分组":"隐藏的栏目",16,INK,true));gap(body,8);
            if(personal&&!status.isEmpty())body.addView(text(status,13,MUTED,false));
            if(personal&&hidden.isEmpty()&&status.isEmpty()){
                body.addView(text(model.titles.size()==Main.FILTERS.length?"可在「订阅源」新建分组，再添加到此处。":"所有分组都已添加",14,MUTED,false));
            }
            for(String key:hidden){
                TextView option=action("＋   "+model.label(key),()->{
                    model.visible.add(key);render();
                    toast("已添加到末尾，点完成保存");
                });
                option.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                option.setBackground(round(MINT,12));body.addView(option);gap(body,6);
            }
        }
        gap(body,12);body.addView(text("「订阅」显示订阅文章和 Agent 投递。「全部」还包括热榜和历史笔记。只修改这台设备的栏目，不影响订阅和分组。",13,MUTED,false));gap(body,18);
    }
    private void rename(String key){
        EditText input=new EditText(this);input.setSingleLine();input.setSelectAllOnFocus(true);
        input.setText(model.label(key));input.setHint(model.titles.get(key));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(30)});
        LinearLayout form=box(false);pad(form,20,6);form.addView(input);
        form.addView(text("仅修改顶部显示名称，留空恢复原名。",13,MUTED,false));
        new AlertDialog.Builder(this).setTitle("栏目名称").setView(form).setNegativeButton("取消",null)
            .setPositiveButton("确定",(d,n)->{
                String name=input.getText().toString().trim();
                if(name.isEmpty()||name.equals(model.titles.get(key)))model.aliases.remove(key);
                else model.aliases.put(key,name);
                render();
            }).show();
    }
    private void addRow(String key){
        LinearLayout row=box(true);rows.addView(row);
        ImageView handle=icon(R.drawable.ic_grip,"调整"+model.label(key)+"的位置",()->{
            int i=model.visible.indexOf(key);
            new AlertDialog.Builder(this).setTitle(model.label(key)).setItems(new String[]{"移到首位","上移","下移","移到末尾"},(d,n)->{
                int last=model.visible.size()-1;
                move(key,switch(n){case 0->0;case 1->Math.max(0,i-1);case 2->Math.min(last,i+1);default->last;});
            }).show();
        });
        add(row,handle,dp(48),dp(52),0);handle.setOnTouchListener(new Drag(key,row));
        TextView name=text(model.label(key),16,INK,true);name.setMinHeight(dp(50));name.setGravity(Gravity.CENTER_VERTICAL);
        name.setOnClickListener(v->rename(key));fill(row,name);
        if(ReadingSections.group(key))row.addView(text("分组",12,GREEN,false));
        TextView hide=action("隐藏",()->{
            if(model.visible.size()==1){toast("至少保留一个栏目");return;}
            model.visible.remove(key);render();
        });
        hide.setContentDescription("隐藏"+model.label(key));hide.setTextColor(MUTED);
        row.addView(hide);
    }
    private void move(String key,int index){
        model.visible.remove(key);model.visible.add(index,key);render();
    }
    private final class Drag implements View.OnTouchListener {
        final String key;
        final View row;
        float y;
        int top,to;
        boolean moving;
        Drag(String key,View row){this.key=key;this.row=row;}
        @Override public boolean onTouch(View v,MotionEvent e){
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN -> {
                    y=e.getRawY();top=scroll.getScrollY();to=model.visible.indexOf(key);
                    v.getParent().requestDisallowInterceptTouchEvent(true);return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    float delta=e.getRawY()-y;
                    if(!moving&&Math.abs(delta)<ViewConfiguration.get(SectionEditor.this).getScaledTouchSlop())return true;
                    moving=true;row.setTranslationZ(dp(4));row.setBackground(round(MINT,12));
                    int[] pos=new int[2];scroll.getLocationOnScreen(pos);
                    float local=e.getRawY()-pos[1];
                    if(local<dp(52))scroll.scrollBy(0,-dp(10));
                    if(local>scroll.getHeight()-dp(52))scroll.scrollBy(0,dp(10));
                    float dy=delta+scroll.getScrollY()-top;
                    row.setTranslationY(dy);
                    float middle=row.getTop()+row.getHeight()/2f+dy;
                    int from=model.visible.indexOf(key);to=0;
                    for(int i=0;i<rows.getChildCount();i++){
                        View other=rows.getChildAt(i);
                        if(other!=row&&middle>other.getTop()+other.getHeight()/2f)to++;
                    }
                    for(int i=0;i<rows.getChildCount();i++)if(i!=from){
                        float shift=i>from&&i<=to?-row.getHeight():i<from&&i>=to?row.getHeight():0;
                        rows.getChildAt(i).setTranslationY(shift);
                    }
                }
                case MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_UP -> {
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                    // 触摸派发尚未结束时移除手柄会重入 CANCEL。等系统释放触摸目标后再更新列表。
                    boolean cancelled=e.getActionMasked()==MotionEvent.ACTION_CANCEL;
                    body.post(()->{
                        if(!row.isAttachedToWindow()||row.getParent()!=rows)return;
                        if(cancelled)render();else if(moving)move(key,to);else v.performClick();
                    });
                }
            }
            return true;
        }
    }
}
