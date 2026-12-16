package cn.shiye.reader;

import android.text.Layout;
import android.view.ViewTreeObserver;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;

/** 与同一版离线正文一起保留位置，只存字符计数和修订号。 */
final class ReadingPosition {
    private final Hub hub;
    private final String id,session;
    private final int revision;
    private final ScrollView scroll;
    private final TextView article;

    ReadingPosition(Hub hub,JSONObject item,ScrollView scroll,TextView article){
        this.hub=hub;this.scroll=scroll;this.article=article;
        id=item.optString("id");revision=item.optInt("revision");session=hub.generation();
    }
    static String key(String id){return "position."+id;}
    // 跳过仅供排版的字符，字号和显示方式改变后按正文而非屏幕像素定位。
    private static boolean content(char c){
        return !Character.isWhitespace(c)&&"#>*•-\u0060".indexOf(c)<0;
    }
    static int count(CharSequence s,int end){
        int n=0;
        for(int i=0;i<Math.min(s.length(),end);i++)if(content(s.charAt(i)))n++;
        return n;
    }
    static int offset(CharSequence s,int n){
        if(n<=0)return 0;
        for(int i=0;i<s.length();i++)if(content(s.charAt(i))&&n--==0)return i;
        return s.length();
    }
    static int anchor(ScrollView scroll,TextView article){
        Layout layout=article.getLayout();
        int y=scroll.getScrollY()-article.getTop()-article.getTotalPaddingTop();
        if(layout==null||y<=0)return 0;
        int line=layout.getLineForVertical(y);
        if(line+1<layout.getLineCount()&&layout.getLineBottom(line)-y<(layout.getLineBottom(line)-layout.getLineTop(line))/2)
            line++;
        return count(article.getText(),layout.getLineStart(line));
    }
    static void restore(ScrollView scroll,TextView article,int anchor,int fallback){
        // 等新字号和行高完成测量后再滚动，避免套用旧 Layout。
        article.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            @Override public boolean onPreDraw(){
                article.getViewTreeObserver().removeOnPreDrawListener(this);
                Layout layout=article.getLayout();
                if(anchor>0&&layout!=null){
                    int pos=offset(article.getText(),anchor);
                    scroll.scrollTo(0,article.getTop()+article.getTotalPaddingTop()+layout.getLineTop(layout.getLineForOffset(pos)));
                }else scroll.scrollTo(0,fallback);
                return true;
            }
        });
    }
    void resume(){
        long mark=hub.prefs.getLong(key(id),0);
        if(mark!=0&&revision>0&&(mark>>>32)==revision)
            restore(scroll,article,(int)mark,0);
    }
    void save(){
        if(session.isEmpty()||revision<=0||!article.isLaidOut()||article.getLayout()==null)return;
        int n=anchor(scroll,article);
        synchronized(Hub.class){
            if(!session.equals(hub.generation())||hub.cached("article."+id).optInt("revision")!=revision)return;
            if(n<=0)hub.prefs.edit().remove(key(id)).apply();
            else hub.prefs.edit().putLong(key(id),((long)revision<<32)|n).apply();
        }
    }
}
