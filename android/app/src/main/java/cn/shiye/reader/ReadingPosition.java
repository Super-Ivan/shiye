package cn.shiye.reader;

import org.json.JSONObject;

/** 与同一版正文一起保存字符锚点，图文还可保存图号和图内相对位置。 */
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
            if(n<=0)hub.prefs.edit().remove(key(id)).apply();
            else hub.prefs.edit().putLong(key(id),((long)revision<<32)|n).apply();
        }
    }
}
