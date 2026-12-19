package cn.shiye.reader;

import org.json.JSONObject;
import android.content.SharedPreferences;
import java.util.*;

/** 锚点只属于当前登录和对应修订。最近位置独立于有限的正文缓存。 */
final class ReadingPosition {
    private final Hub hub;
    private final String id,session;
    private final int revision;
    private final RichArticle article;

    ReadingPosition(Hub hub,JSONObject item,RichArticle article){
        this.hub=hub;this.article=article;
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
    private static final int MAX_MARKS=200;
    static void remember(Hub hub,String id,int revision,int offset){
        SharedPreferences.Editor editor=hub.prefs.edit();
        if(offset<=0){editor.remove(key(id)).apply();return;}
        // 时间队列只保存条目 ID。切号和退出时与个人偏好一起清空。
        LinkedHashSet<String> order=new LinkedHashSet<>();
        for(String old:hub.prefs.getString("markOrder","").split(","))
            if(!old.isEmpty()&&!old.equals(id)&&hub.prefs.contains(key(old)))order.add(old);
        // 兼容首次升级前仍有正文的旧位置。
        if(!hub.prefs.contains("markOrder")){
            for(String k:hub.prefs.getAll().keySet())if(k.matches("position\\.[a-f0-9]{32}")&&!key(id).equals(k))
                order.add(k.substring(9));
        }
        order.add(id);
        Iterator<String> oldest=order.iterator();
        while(order.size()>MAX_MARKS){
            editor.remove(key(oldest.next()));oldest.remove();
        }
        editor.putString("markOrder",String.join(",",order))
              .putLong(key(id),((long)revision<<32)|offset).apply();
    }
    void resume(){
        long mark=hub.prefs.getLong(key(id),0);
        if(mark!=0&&revision>0&&(mark>>>32)==revision)
            article.restore((int)mark,0);
    }
    void save(){
        if(session.isEmpty()||revision<=0||!article.isLaidOut())return;
        int n=article.anchor();
        synchronized(Hub.class){
            if(!session.equals(hub.generation())||hub.cached("article."+id).optInt("revision")!=revision)return;
            remember(hub,id,revision,n);
        }
    }
}
