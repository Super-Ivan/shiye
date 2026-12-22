package cn.shiye.reader;

import android.view.Gravity;
import android.widget.*;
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

    static FrameLayout video(Main reader,JSONObject item,boolean images){
        FrameLayout card=new FrameLayout(reader);
        if(images&&Pictures.has(item)){
            ImageView poster=reader.picture(item,1000);
            poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
            poster.setAdjustViewBounds(true);
            poster.setMaxHeight(reader.dp(336));
            card.addView(poster,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        }
        TextView play=reader.text("▶   在微博观看",16,0xffffffff,true);
        play.setBackground(reader.round(0xe618473d,24));
        reader.pad(play,16,10);
        play.setGravity(Gravity.CENTER);
        play.setMinHeight(reader.dp(48));
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        params.bottomMargin=reader.dp(10);
        card.addView(play,params);
        card.setContentDescription("在微博观看");
        card.setFocusable(true);
        card.setOnClickListener(v->reader.openOriginal(item));
        return card;
    }
}
