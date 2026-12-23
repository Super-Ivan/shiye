package cn.shiye.reader;

import org.json.JSONObject;

/** 微博标题通常来自正文截取。只在旧 Hub 未标明来源时按详情链接识别。 */
final class WeiboPost {
    static boolean matches(JSONObject item){
        if(item.has("weibo"))return item.optBoolean("weibo");
        if(!"subscription".equals(item.optString("category")))return false;
        OriginalLink target=OriginalLink.parse(item.optString("url"));
        return target!=null&&target.app.equals("com.sina.weibo")&&!target.url.startsWith("https://m.weibo.cn/search?");
    }

    static String body(JSONObject item){
        String value=item.optString("body").trim();
        if(value.isEmpty()||ArticleLinks.placeholder(value))value=Main.titleOf(item).trim();
        return ArticleLinks.placeholder(value)?"":value;
    }

    static boolean independentTitle(JSONObject item){
        String title=Main.titleOf(item).trim();
        if(title.isEmpty()||ArticleLinks.placeholder(title))return false;
        return !repeats(title,body(item));
    }

    static boolean repeats(String title,String text){
        String prefix=title.replaceAll("[\\s　]+","").replaceFirst("(…+|\\.{3,})$","");
        return text.replaceAll("[\\s　]+","").contains(prefix);
    }
}
