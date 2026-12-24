package cn.shiye.reader;

import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.Consumer;
import org.json.JSONObject;

/** 来源统计由 Hub 按当前账号返回，点击后先进入订阅页核实管理权限与能力。 */
enum FirstSubscription {
    DISCOVER, ADD, SHARE, SOURCES;

    static LinearLayout card(Main m,JSONObject state,Consumer<FirstSubscription> open){
        int pending=state.optInt("pending"),failed=state.optInt("failed");
        boolean added=state.optInt("sources")>0;
        String title=!added?"还没有添加订阅":pending>0?"订阅待验证":failed>0?"订阅更新失败":
                state.optInt("enabled")==0?"订阅已暂停":"订阅暂时没有内容";
        String hint=!added?"选一个感兴趣的来源，新文章会出现在这里。":
                pending+failed>0?(pending>0?pending+" 个来源待验证":"")+
                        (pending>0&&failed>0?" · ":"")+(failed>0?failed+" 个更新失败":""):
                state.optInt("enabled")==0?"启用来源后，新文章会出现在这里。":"来源发布新文章后会显示在这里。";
        LinearLayout outer=m.box(false);m.pad(outer,16,20);
        LinearLayout panel=m.box(false);panel.setBackground(m.round(0xffffffff,20));
        m.pad(panel,18,18);outer.addView(panel);
        TextView heading=m.text(title,20,Main.INK,true);
        heading.setTag("onboardingTitle");panel.addView(heading);m.gap(panel,8);
        panel.addView(m.text(hint,15,Main.MUTED,false));m.gap(panel,12);
        boolean discover=state.optBoolean("discovery");
        FirstSubscription primary=added?SOURCES:discover?DISCOVER:ADD;
        if(added)SOURCES.button(m,panel,"查看订阅源","onboardingSources",primary,open);
        if(discover)DISCOVER.button(m,panel,"发现订阅源","onboardingDiscover",primary,open);
        ADD.button(m,panel,"添加订阅链接","onboardingAdd",primary,open);
        SHARE.button(m,panel,"用分享码导入","onboardingShare",primary,open);
        return outer;
    }

    private void button(Main m,LinearLayout panel,String title,String tag,FirstSubscription main,
                        Consumer<FirstSubscription> open){
        boolean primary=this==main;
        Runnable click=()->open.accept(this);
        TextView button=primary?m.primary(title,click):m.action(title,click);
        if(!primary&&this!=SHARE)button.setBackground(m.round(Main.MINT,14));
        button.setTag(tag);button.setMinimumHeight(m.dp(48));
        m.gap(panel,8);panel.addView(button);
    }
}
