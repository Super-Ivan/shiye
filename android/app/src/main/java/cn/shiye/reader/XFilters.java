package cn.shiye.reader;

import android.widget.*;
import org.json.*;

/** 编辑与新增使用相同的默认值。只向明确支持筛选的 Hub 发送选项。 */
final class XFilters extends LinearLayout {
    final CheckBox replies,reposts;
    final TextView info;
    boolean supported;
    XFilters(Main m,JSONObject row){
        super(m);
        setOrientation(VERTICAL);
        supported=m.supportsXFilters;
        info=m.text("",13,Main.MUTED,false);m.pad(info,8,4);addView(info);
        LinearLayout line=m.box(true);addView(line);
        replies=option(m,line,"包含回复",row!=null&&row.optBoolean("include_replies"));
        reposts=option(m,line,"包含转发",row!=null&&row.optBoolean("include_reposts"));
        showFor("");
    }
    private CheckBox option(Main m,LinearLayout line,String label,boolean value){
        CheckBox check=new CheckBox(m);check.setText(label);check.setTextSize(14);
        check.setTextColor(Main.INK);check.setMinHeight(m.dp(48));check.setChecked(value);
        m.fill(line,check);return check;
    }
    void showFor(String kind){
        setVisibility("x".equals(kind)?VISIBLE:GONE);
        info.setText(supported?"通过 FxEmbed 获取公开帖子，必要时尝试访客通道。默认不含回复和转发。":
                "当前 Hub 尚未确认支持回复和转发筛选，将沿用服务器设置。");
        replies.setVisibility(supported?VISIBLE:GONE);reposts.setVisibility(supported?VISIBLE:GONE);
    }
    Options options(String kind){
        return new Options(supported&&"x".equals(kind),replies.isChecked(),reposts.isChecked());
    }
    static final class Options {
        final boolean send,replies,reposts;
        Options(boolean send,boolean replies,boolean reposts){
            this.send=send;this.replies=replies;this.reposts=reposts;
        }
        void write(JSONObject data) throws JSONException {
            if(send)data.put("include_replies",replies).put("include_reposts",reposts);
        }
    }
}
