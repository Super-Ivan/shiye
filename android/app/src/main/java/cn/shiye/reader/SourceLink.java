package cn.shiye.reader;

import java.net.URI;
import java.util.Locale;

/** 本地解析公开主页。账号订阅只提交标识符，不转发分享参数。 */
final class SourceLink {
    final String kind, value, label;
    SourceLink(String kind,String value,String label){
        this.kind=kind;this.value=value;this.label=label;
    }
    boolean bili(){return kind.startsWith("bili_");}

    static SourceLink parse(String input){
        String raw=input.trim();
        if(raw.length()>2048)return null;
        URI uri;
        try{uri=URI.create(raw);}catch(IllegalArgumentException e){return null;}
        if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||
                uri.getRawUserInfo()!=null||(uri.getPort()!=-1&&uri.getPort()!=443))return null;
        String host=uri.getHost().toLowerCase(Locale.ROOT);
        String path=uri.getRawPath().replaceFirst("/$","");
        String uid="[1-9][0-9]{0,19}";
        switch(host){
            case "space.bilibili.com":
            case "m.bilibili.com":
                if(host.startsWith("m.")){
                    if(!path.startsWith("/space/"))return null;
                    path=path.substring(6);
                }
                if(path.matches("/"+uid+"(/video|/dynamic)?"))
                    return new SourceLink(path.endsWith("/dynamic")?"bili_dynamic":"bili_video",
                            path.split("/")[1],"B 站");
                break;
            case "weibo.com":case "www.weibo.com":case "m.weibo.cn":
                if(path.matches("/(u/|profile/)?"+uid))
                    return new SourceLink("weibo",path.substring(path.lastIndexOf('/')+1),"微博");
                break;
            case "t.me":case "telegram.me":
                if(path.matches("/(s/)?[A-Za-z][A-Za-z0-9_]{3,31}")){
                    String id=path.substring(path.lastIndexOf('/')+1).toLowerCase(Locale.ROOT);
                    if(!id.matches("joinchat|share|proxy|socks|login|addstickers|addemoji|boost|privatepost"))
                        return new SourceLink("telegram",id,"Telegram");
                }
                break;
            case "x.com":case "www.x.com":case "twitter.com":case "www.twitter.com":
                if(path.matches("/[A-Za-z0-9_]{1,15}")){
                    String id=path.substring(1).toLowerCase(Locale.ROOT);
                    if(!id.matches("i|home|search|explore|settings|messages|notifications|compose|login|signup|intent|share|hashtag"))
                        return new SourceLink("x",id,"X");
                }
                break;
            case "youtube.com":case "www.youtube.com":case "m.youtube.com":
                if(path.matches("/channel/UC[A-Za-z0-9_-]{22}(/videos|/shorts|/streams)?"))
                    return new SourceLink("youtube",path.split("/")[2],"YouTube");
                if("/feeds/videos.xml".equals(path)&&uri.getRawQuery()!=null&&
                        uri.getRawQuery().matches("channel_id=UC[A-Za-z0-9_-]{22}"))
                    return new SourceLink("youtube",uri.getRawQuery().substring(11),"YouTube");
                break;
            default:
                if(uri.getRawQuery()==null&&host.contains(".")&&path.toLowerCase(Locale.ROOT).matches(".*/(feed|rss|atom|[^/]+[.](rss|xml|atom))"))
                    return new SourceLink("rss",raw.split("#",2)[0],host);
        }
        return null;
    }

    String suggestedName(){
        return kind.equals("rss")?label:label+" · "+value;
    }
    String[] kinds(int choice){
        if(!bili())return new String[]{kind};
        if(choice==2)return new String[]{"bili_video","bili_dynamic"};
        return new String[]{choice==1?"bili_dynamic":"bili_video"};
    }
}
