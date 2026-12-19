package cn.shiye.reader;

import android.app.Activity;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** 全部栏目共用同一套标题、分隔线和导航。 */
abstract class ReaderActivity extends Activity {
    Hub hub;
    LinearLayout screen;
    // 通过桌面组件另开主窗口后，后台的编辑、导入或原文页仍可能留在返回栈中。
    private String boundSession;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener sessionGuard=(prefs,key)->{
        if(("iv".equals(key)||"signedOut".equals(key))&&!boundSession.equals(hub.sessionTag()))finish();
    };
    boolean bindSession(android.os.Bundle state){
        hub=new Hub(this);
        boundSession=hub.sessionTag();
        if(state!=null&&!boundSession.equals(state.getString("boundSession"))){
            finish();return false;
        }
        hub.prefs.registerOnSharedPreferenceChangeListener(sessionGuard);
        return true;
    }
    @Override protected void onSaveInstanceState(android.os.Bundle state){
        super.onSaveInstanceState(state);
        if(boundSession!=null)state.putString("boundSession",boundSession);
    }
    @Override protected void onDestroy(){
        if(boundSession!=null)hub.prefs.unregisterOnSharedPreferenceChangeListener(sessionGuard);
        super.onDestroy();
    }
    static final int PAPER=0xfffafbf8, INK=0xff172f3b, GREEN=0xff006855, MUTED=0xff576d70,
            MINT=0xffdcefe7, RULE=0xffdfe6e2, RED=0xffb73725;
    static final int MATCH=-1, WRAP=-2;
    int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    LinearLayout box(boolean row){
        LinearLayout v=new LinearLayout(this);
        v.setOrientation(row?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        if(row)v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    void add(LinearLayout parent,View v,int w,int h,float weight){
        parent.addView(v,new LinearLayout.LayoutParams(w,h,weight));
    }
    void fill(LinearLayout parent,View v){add(parent,v,0,WRAP,1);}
    TextView text(String s,int size,int color,boolean strong){
        TextView t=new TextView(this);
        t.setText(s);t.setTextColor(color);t.setTextSize(size);
        t.setIncludeFontPadding(false);
        if(strong)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        t.setLineSpacing(dp(3),1);
        return t;
    }
    GradientDrawable round(int color,int radius){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;
    }
    TextView action(String title,Runnable click){
        TextView v=text(title,15,GREEN,true);v.setGravity(Gravity.CENTER);
        pad(v,12,12);v.setMinHeight(dp(46));v.setOnClickListener(b->click.run());
        return v;
    }
    TextView primary(String title,Runnable click){
        TextView v=action(title,click);v.setBackground(round(GREEN,14));v.setTextColor(Color.WHITE);return v;
    }
    ImageView icon(int res,String hint,Runnable click){
        ImageView v=new ImageView(this);v.setImageResource(res);v.setContentDescription(hint);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);pad(v,12,12);
        v.setOnClickListener(b->click.run());v.setBackgroundResource(android.R.drawable.list_selector_background);
        return v;
    }
    void button(LinearLayout row,int res,String hint,Runnable click){add(row,icon(res,hint,click),dp(47),dp(47),0);}
    void line(LinearLayout parent){View d=new View(this);d.setBackgroundColor(RULE);add(parent,d,MATCH,dp(1),0);}
    void gap(LinearLayout parent,int height){add(parent,new Space(this),MATCH,dp(height),0);}
    void toast(String t){Toast.makeText(this,t,Toast.LENGTH_SHORT).show();}
    LinearLayout header(String title,boolean back){
        LinearLayout bar=box(true);pad(bar,8,5);
        if(back)button(bar,R.drawable.ic_back,"返回",this::onBackPressed);
        else{
            ImageView mark=new ImageView(this);mark.setImageResource(R.drawable.mark);pad(mark,7,7);
            add(bar,mark,dp(47),dp(47),0);
        }
        TextView name=text(title,back?19:25,INK,true);
        name.setMaxLines(1);name.setEllipsize(TextUtils.TruncateAt.END);
        fill(bar,name);screen.addView(bar);return bar;
    }
    void navigation(int tab,boolean showX,java.util.function.IntConsumer select){
        line(screen);
        LinearLayout row=box(true);
        String[] tags={"阅读","收藏","订阅源","X 推荐"};
        int[] icons={R.drawable.ic_book,R.drawable.ic_save,R.drawable.ic_rss,R.drawable.ic_explore};
        for(int i=0;i<(showX?4:3);i++){
            final int n=i;
            boolean active=i==tab;
            LinearLayout cell=box(false);cell.setGravity(Gravity.CENTER);
            cell.setMinimumHeight(dp(62));pad(cell,0,6);
            ImageView icon=new ImageView(this);
            icon.setImageResource(icons[i]);icon.setColorFilter(active?GREEN:MUTED);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);pad(icon,0,3);
            if(active)icon.setBackground(round(MINT,15));
            add(cell,icon,dp(52),dp(29),0);
            gap(cell,2);
            TextView title=text(tags[i],12,active?GREEN:MUTED,active);
            title.setSingleLine();title.setGravity(Gravity.CENTER);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            add(cell,title,MATCH,WRAP,0);
            cell.setContentDescription(tags[i]);cell.setSelected(active);
            cell.setOnClickListener(b->select.accept(n));
            add(row,cell,0,WRAP,1);
        }
        screen.addView(row);
    }

}
