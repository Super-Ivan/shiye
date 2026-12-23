package cn.shiye.reader;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.io.UnsupportedEncodingException;
import java.util.Locale;

/** 仅在点击原文时使用。按公开内容地址重建外跳目标，不传原始查询、片段或跳转地址。 */
final class OriginalLink {
    private static final String WEIBO="com.sina.weibo",WEIBO_LITE="com.weico.international";
    private static final String BASE62="0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    final String app,url;
    private OriginalLink(String app,String url){this.app=app;this.url=url;}

    interface Launcher {boolean launch(String pkg,String target);}
    boolean open(Launcher launcher){
        if(!app.equals(WEIBO))return launcher.launch(app,url);
        String id=url.substring(url.lastIndexOf('/')+1);
        String mid=weiboMid(id);
        if(mid!=null){
            String detail="sinaweibo://detail?mblogid="+mid;
            if(launcher.launch(WEIBO,detail)||launcher.launch(WEIBO_LITE,detail))return true;
        }
        return launcher.launch(WEIBO,url)||launcher.launch(WEIBO_LITE,url);
    }

    // 微博 BID 从右每四位对应 MID 的七位十进制数，低位分组需补零。
    // 只为明确的编号生成自定义协议。超界或不明形式保留原 HTTPS 路径。
    private String weiboMid(String id){
        if(url.startsWith("https://m.weibo.cn/search?"))return null;
        if(id.matches("[1-9][0-9]{14,18}")){
            try{return Long.toString(Long.parseLong(id));}
            catch(NumberFormatException overflow){return null;}
        }
        if(url.startsWith("https://m.weibo.cn/detail/")||!id.matches("[1-9a-zA-Z][0-9a-zA-Z]{8,11}"))return null;
        long mid=0;
        for(int start=0,end=id.length()-8;end<=id.length();start=end,end+=4){
            int group=0;
            for(int i=start;i<end;i++)group=group*62+BASE62.indexOf(id.charAt(i));
            if(group>=10000000||mid>(Long.MAX_VALUE-group)/10000000)return null;
            mid=mid*10000000+group;
        }
        return Long.toString(mid);
    }

    // 热搜只传搜索词，不转发跟踪、跳转或重复的查询参数。
    private static String keyword(URI uri,String key,String prefix){
        String query=uri.getRawQuery();
        if(query==null)return null;
        String value=null;
        for(String part:query.split("&")){
            if(!part.startsWith(key+"="))continue;
            if(value!=null)return null;
            try{
                String decoded=URLDecoder.decode(part.substring(key.length()+1),"UTF-8");
                if(!decoded.startsWith(prefix))return null;
                String word=decoded.substring(prefix.length()).trim();
                if(word.isEmpty()||word.length()>200||word.matches("(?s).*[\\p{Cntrl}&%#\\uFFFD].*"))return null;
                value=URLEncoder.encode(word,"UTF-8").replace("+","%20");
            }catch(IllegalArgumentException|UnsupportedEncodingException invalid){return null;}
        }
        return value;
    }

    static OriginalLink parse(String raw){
        VideoLink video=VideoLink.parse(raw);
        if(video!=null)return new OriginalLink(video.app,video.url);
        if(raw==null||raw.length()>2048)return null;
        URI uri;
        try{uri=URI.create(raw);}catch(IllegalArgumentException e){return null;}
        if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||
                uri.getRawUserInfo()!=null||(uri.getPort()!=-1&&uri.getPort()!=443))return null;
        String path=uri.getRawPath().replaceFirst("/$","");
        switch(uri.getHost().toLowerCase(Locale.ROOT)){
            case "coolapk.com":case "www.coolapk.com":
                if(path.matches("/feed/[1-9][0-9]{0,19}"))
                    return new OriginalLink("com.coolapk.market","https://www.coolapk.com"+path);
                break;
            case "weibo.com":case "www.weibo.com":
                if(path.matches("/[1-9][0-9]{0,19}/[a-zA-Z0-9]{1,20}"))
                    return new OriginalLink(WEIBO,"https://weibo.com"+path);
                break;
            case "m.weibo.cn":
                if(path.matches("/(detail|status)/[a-zA-Z0-9]{1,20}"))
                    return new OriginalLink(WEIBO,"https://m.weibo.cn"+path);
                if(path.equals("/search")){
                    String word=keyword(uri,"containerid","100103type=1&q=");
                    if(word!=null)return new OriginalLink(WEIBO,"https://m.weibo.cn/search?containerid=100103type%3D1%26q%3D"+word);
                }
                break;
            case "www.baidu.com":
                if(path.equals("/s")){
                    String word=keyword(uri,"wd","");
                    if(word!=null)return new OriginalLink("com.baidu.searchbox","https://www.baidu.com/s?wd="+word);
                }
                break;
            case "www.zhihu.com":
                if(path.matches("/question/[1-9][0-9]{0,19}"))
                    return new OriginalLink("com.zhihu.android","https://www.zhihu.com"+path);
                break;
            case "www.36kr.com":
                if(path.matches("/p/[1-9][0-9]{0,19}"))
                    return new OriginalLink("com.android36kr.app","https://www.36kr.com"+path);
                break;
            case "www.ithome.com":
                if(path.matches("/[0-9]{1,3}/[0-9]{3}/[0-9]{3}\\.htm"))
                    return new OriginalLink("com.ruanmei.ithome","https://www.ithome.com"+path);
                break;
            case "x.com":case "www.x.com":case "mobile.x.com":
            case "twitter.com":case "www.twitter.com":case "mobile.twitter.com":
                if(path.matches("/([a-zA-Z0-9_]{1,15}|i/web)/status/[1-9][0-9]{0,19}(/(photo|video)/[1-4])?"))
                    return new OriginalLink("com.twitter.android","https://x.com"+path);
                break;
            case "t.bilibili.com":
                if(path.matches("/[1-9][0-9]{0,19}"))
                    return new OriginalLink("tv.danmaku.bili","https://t.bilibili.com"+path);
                break;
            case "www.bilibili.com":case "m.bilibili.com":case "bilibili.com":
                if(path.matches("/(opus/|read/cv)[1-9][0-9]{0,19}"))
                    return new OriginalLink("tv.danmaku.bili","https://www.bilibili.com"+path);
                break;
            case "www.youtube.com":case "m.youtube.com":case "youtube.com":
                if(path.matches("/post/[a-zA-Z0-9_-]{10,100}"))
                    return new OriginalLink("com.google.android.youtube","https://www.youtube.com"+path);
                break;
        }
        return null;
    }
}
