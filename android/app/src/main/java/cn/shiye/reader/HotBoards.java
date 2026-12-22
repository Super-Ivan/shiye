package cn.shiye.reader;

import android.app.AlertDialog;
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

    static View row(Main m,JSONObject item){
        LinearLayout row=m.box(true);
        m.pad(row,12,6);
        row.setMinimumHeight(m.dp(48));
        String name=item.optString("source_name");
        TextView source=m.text(name,12,Main.GREEN,true);
        source.setGravity(Gravity.CENTER);
        source.setMaxLines(2);
        source.setEllipsize(TextUtils.TruncateAt.END);
        source.setBackground(m.round(Main.MINT,7));
        m.pad(source,3,4);
        m.add(row,source,m.dp(68),Main.WRAP,0);
        int rank=item.optInt("rank");
        TextView number=m.text(rank>0?String.valueOf(rank):"·",14,rank>0&&rank<=3?Main.RED:Main.MUTED,true);
        number.setGravity(Gravity.CENTER);
        m.add(row,number,m.dp(34),Main.WRAP,0);
        String title=item.optString("title");
        TextView headline=m.text(title,15,item.optBoolean("read")?Main.MUTED:Main.INK,false);
        headline.setMaxLines(2);
        headline.setEllipsize(TextUtils.TruncateAt.END);
        m.fill(row,headline);
        String excerpt=item.optString("excerpt").trim();
        String url=item.optString("url");
        boolean original=url.startsWith("https://")&&!item.optBoolean("has_body",!excerpt.isEmpty()&&!excerpt.equals(title.trim()));
        if(original)row.addView(m.text(" ↗",14,Main.GREEN,false));
        android.widget.ImageView star=new android.widget.ImageView(m);
        m.pad(star,10,10);m.star(star,item);m.add(row,star,m.dp(44),m.dp(44),0);
        row.setContentDescription(name+(rank>0?" 第 "+rank+" 名":"")+"，"+title+(original?"，打开原平台":""));
        row.setOnClickListener(v->{
            // 滑动时相邻栏目也会构造行，只响应当前列表仍持有的条目。
            if(!"feed".equals(m.page)||!"hot".equals(m.filter())||v.getParent()!=m.list||!m.items.contains(item))return;
            if(original){
                OriginalLink target=OriginalLink.parse(url);
                if(target==null||!target.open(m::openApp))Original.open(m,url);
                if(!item.optBoolean("read")&&!m.offline)m.change(item,"read",true);
                return;
            }
            m.savedIndex=m.list.getFirstVisiblePosition();
            m.savedTop=m.list.getChildAt(0)==null?0:m.list.getChildAt(0).getTop();
            m.detail(item.optString("id"));
        });
        return row;
    }
}
