package cn.shiye.reader;

import android.app.AlertDialog;
import android.content.*;
import android.widget.HorizontalScrollView;
import java.util.LinkedHashMap;
import org.json.JSONException;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

final class HotBoards {
    private static String message(Exception error){
        if(error instanceof Hub.Problem p)return switch(p.status){
            case 404 -> "当前 Hub 暂不支持选择热榜";
            case 412 -> "热榜选择已在别处更新，请重新打开后再选择";
            case 409,429 -> "请检查订阅源数量和账号配额，稍后再试";
            default -> Hub.message(error);
        };
        return Hub.message(error);
    }

    static void manage(Main m){
        String session=m.hub.generation();
        m.async(()->m.hub.call("hot-boards","POST",new JSONObject(),session),result->{
            if(m.sessionDialog!=null&&m.sessionDialog.isShowing())return;
            JSONArray boards=result.getJSONArray("boards");
            String version=result.getString("version");
            String[] names=new String[boards.length()];
            boolean[] selected=new boolean[names.length];
            for(int i=0;i<names.length;i++){
                JSONObject board=boards.getJSONObject(i);
                names[i]=board.getString("name");
                selected[i]=board.getBoolean("enabled");
            }
            AlertDialog dialog=new AlertDialog.Builder(m).setTitle("选择平台热榜")
                    .setMultiChoiceItems(names,selected,(d,i,checked)->selected[i]=checked)
                    .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
            dialog.setOnDismissListener(d->{if(m.sessionDialog==dialog)m.sessionDialog=null;});
            m.sessionDialog=dialog;
            dialog.show();
            dialog.getButton(-1).setOnClickListener(v->{
                dialog.dismiss();
                if(!session.equals(m.hub.generation()))return;
                JSONArray keys=new JSONArray();
                for(int i=0;i<selected.length;i++)if(selected[i])keys.put(boards.optJSONObject(i).optString("key"));
                m.async(()->{
                    JSONObject data=new JSONObject().put("version",version).put("keys",keys);
                    JSONObject saved=m.hub.call("hot-boards","POST",data,session);
                    Shelf.changed(m.hub,session,"sources",data);
                    return saved;
                },saved->{
                    m.sourceRemoved();
                    m.toast(saved.getJSONArray("added").length()>0?
                            "已保存，首次更新可能需要几分钟，稍后请下拉刷新":"热榜选择已保存");
                    if("feed".equals(m.page))m.showFeed(false);
                    else{m.sourceFilter="";m.sources();}
                },error->m.toast(message(error)));
            });
        },error->m.toast(message(error)));
    }

    private final Main m;
    final LinearLayout bar,tabs;
    private final HorizontalScrollView strip;
    private final LinkedHashMap<Long,String> names=new LinkedHashMap<>();
    long board;
    private int overviewIndex,overviewTop;

    HotBoards(Main main){
        m=main;
        bar=m.box(true);
        strip=new HorizontalScrollView(m);
        strip.setHorizontalScrollBarEnabled(false);
        tabs=m.box(true);
        m.pad(tabs,10,5);
        strip.addView(tabs);
        m.add(bar,strip,0,Main.WRAP,1);
        m.button(bar,R.drawable.ic_plus,"管理热榜平台",()->{if(active())manage(m);});
        render();
    }

    private boolean active(){
        return "feed".equals(m.page)&&m.cards!=null&&m.cards.hot==this&&!m.isFinishing();
    }

    void restore(HotBoards previous){
        board=previous.board;
        names.putAll(previous.names);
        overviewIndex=previous.overviewIndex;overviewTop=previous.overviewTop;
        render();
    }

    // 切榜只换当前列表，旧请求由 Main.async 的版本和会话检查丢弃。
    void select(long id){
        if(!active())return;
        if(id==board){m.list.smoothScrollToPosition(0);return;}
        m.pager.finish();
        if(board==0){
            overviewIndex=Math.max(0,m.list.getFirstVisiblePosition());
            overviewTop=m.list.getChildCount()==0?0:m.list.getChildAt(0).getTop();
        }
        board=id;
        m.version++;m.loading=false;m.offline=false;m.sourceStatus=null;
        m.pager.restoreSpot=false;
        m.items.clear();m.cursor="";m.cards.more=false;m.cards.notifyDataSetChanged();
        m.hint("",null);
        render();
        m.load(false);
    }

    private void render(){
        tabs.removeAllViews();
        chip(0,"全部");
        names.forEach(this::chip);
    }

    private void chip(long id,String name){
        boolean chosen=id==board;
        TextView t=m.text(name,14,chosen?Main.GREEN:Main.MUTED,chosen);
        t.setSingleLine();t.setGravity(Gravity.CENTER);t.setSelected(chosen);
        m.pad(t,12,8);
        if(chosen)t.setBackground(m.round(Main.MINT,18));
        t.setOnClickListener(v->select(id));
        tabs.addView(t);
        if(chosen)t.post(()->{
            if(t.getParent()==tabs)strip.scrollTo(t.getLeft()-(strip.getWidth()-t.getWidth())/2,0);
        });
    }

    // 六个平台按名次交错，首屏 30 条覆盖各榜前五。旧 Hub 从可见条目推断平台。
    JSONObject prepare(JSONObject data){
        JSONArray rows=data.optJSONArray("items");
        if(rows==null){
            names.clear();render();
            return data;
        }
        JSONArray boards=data.optJSONArray("boards");
        if(boards!=null||board==0||Hub.remoteResult(data))names.clear();
        if(boards!=null)for(int i=0;i<boards.length();i++){
            JSONObject b=boards.optJSONObject(i);
            if(b!=null&&b.optLong("id")>0)names.put(b.optLong("id"),b.optString("name"));
        }
        for(int i=0;i<rows.length();i++){
            JSONObject item=rows.optJSONObject(i);
            if(item!=null&&item.optLong("source")>0)names.putIfAbsent(item.optLong("source"),item.optString("source_name"));
        }
        render();
        if(board!=0)return data;
        JSONArray preview=new JSONArray();
        for(long id:names.keySet()){
            int count=0;
            for(int i=0;i<rows.length()&&count<5;i++){
                JSONObject item=rows.optJSONObject(i);
                if(item!=null&&id==item.optLong("source")){preview.put(item);count++;}
            }
        }
        try{return new JSONObject().put("items",preview);}
        catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }

    void restoreOverview(){
        if(board==0&&(overviewIndex>0||overviewTop!=0)){
            m.list.setSelectionFromTop(Math.min(overviewIndex,m.items.size()-1),overviewTop);
            overviewIndex=overviewTop=0;
        }
    }

    private View heading(long id,String name){
        LinearLayout title=m.box(true);
        title.setPadding(m.dp(18),m.dp(2),m.dp(8),0);
        TextView label=m.text(name,16,Main.GREEN,true);
        m.fill(title,label);
        TextView more=m.text("更多  ›",13,Main.MUTED,false);
        m.pad(more,12,12);
        title.addView(more);
        title.setContentDescription("查看更多"+name);
        title.setOnClickListener(v->select(id));
        return title;
    }

    private void actions(JSONObject item,String title,String url){
        if(!active()||!m.items.contains(item)||m.sessionDialog!=null&&m.sessionDialog.isShowing())return;
        boolean saved=item.optBoolean("starred");
        String[] options={saved?"取消收藏":"收藏","复制链接","分享"};
        AlertDialog dialog=new AlertDialog.Builder(m).setTitle(title).setItems(options,(d,i)->{
            if(!active()||!m.items.contains(item))return;
            if(i==0){m.change(item,"starred",!saved);return;}
            if(!url.startsWith("https://")){m.toast("暂无可用链接");return;}
            if(i==1){
                m.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("链接",url));
                if(android.os.Build.VERSION.SDK_INT<33)m.toast("已复制链接");
            }else{
                Intent send=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,title+"\n"+url);
                try{m.startActivity(Intent.createChooser(send,"分享热榜"));}
                catch(ActivityNotFoundException|SecurityException error){m.toast("无法打开分享");}
            }
        }).create();
        dialog.setOnDismissListener(d->{if(m.sessionDialog==dialog)m.sessionDialog=null;});
        m.sessionDialog=dialog;dialog.show();
    }

    View row(JSONObject item,boolean first){
        LinearLayout outer=m.box(false);
        String name=item.optString("source_name");
        if(first&&board==0){
            m.line(outer);
            outer.addView(heading(item.optLong("source"),name));
        }
        LinearLayout row=m.box(true);
        outer.addView(row);
        row.setPadding(m.dp(10),m.dp(7),m.dp(18),m.dp(7));
        row.setMinimumHeight(m.dp(44));
        int rank=item.optInt("rank");
        int color=switch(rank){
            case 1 -> 0xffd33d35;
            case 2 -> 0xffdc681e;
            case 3 -> 0xffb38508;
            default -> 0xff859193;
        };
        boolean read=item.optBoolean("read");
        TextView number=m.text(rank>0?String.valueOf(rank):"·",16,color,true);
        number.setGravity(Gravity.CENTER);
        if(read)number.setAlpha(.68f);
        m.add(row,number,m.dp(36),Main.WRAP,0);
        String title=Main.titleOf(item);
        TextView headline=m.text(title,15,read?0xff788588:Main.INK,false);
        headline.setMaxLines(2);
        headline.setEllipsize(TextUtils.TruncateAt.END);
        m.fill(row,headline);
        String excerpt=item.optString("excerpt").trim();
        String url=item.optString("url");
        // B 站热门视频即使附有简介，也直接观看；只接受校验并重建过的播放地址。
        VideoLink video=VideoLink.parse(url);
        boolean bili=video!=null&&"tv.danmaku.bili".equals(video.app);
        boolean original=bili||(url.startsWith("https://")&&
                !item.optBoolean("has_body",!excerpt.isEmpty()&&!excerpt.equals(item.optString("title").trim())));
        row.setContentDescription(name+(rank>0?" 第 "+rank+" 名":"")+"，"+title+(original?"，打开原平台":"")+(read?"，已读":""));
        row.setOnLongClickListener(v->{actions(item,title,url);return true;});
        row.setOnClickListener(v->{
            if(!active()||outer.getParent()!=m.list||!m.items.contains(item))return;
            if(original){
                String destination=bili?video.url:url;
                OriginalLink target=OriginalLink.parse(destination);
                if(target==null||!target.open(m::openApp))Original.open(m,destination);
                if(!read&&!m.offline)m.change(item,"read",true);
                return;
            }
            m.savedIndex=m.list.getFirstVisiblePosition();
            m.savedTop=m.list.getChildAt(0)==null?0:m.list.getChildAt(0).getTop();
            m.detail(item.optString("id"));
        });
        return outer;
    }
}
