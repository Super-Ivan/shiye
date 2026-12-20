package cn.shiye.reader;

import java.net.URI;
import java.util.Locale;

/** 仅在点击原文时使用。按公开内容地址重建外跳目标，不传原始查询、片段或跳转地址。 */
final class OriginalLink {
    final String app,url;
    private OriginalLink(String app,String url){this.app=app;this.url=url;}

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
            case "weibo.com":case "www.weibo.com":
                if(path.matches("/[1-9][0-9]{0,19}/[a-zA-Z0-9]{1,20}"))
                    return new OriginalLink("com.sina.weibo","https://weibo.com"+path);
                break;
            case "m.weibo.cn":
                if(path.matches("/(detail|status)/[a-zA-Z0-9]{1,20}"))
                    return new OriginalLink("com.sina.weibo","https://m.weibo.cn"+path);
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
