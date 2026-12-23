package cn.shiye.reader;

import java.net.URI;
import java.text.Normalizer;
import java.util.Locale;

/** 本地解析公开主页。账号订阅只提交标识符，不转发分享参数。 */
final class SourceLink {
    final String kind, value, label;
    SourceLink(String kind,String value,String label){
        this.kind=kind;this.value=value;this.label=label;
    }
    boolean bili(){return kind.startsWith("bili_");}

    static SourceLink coolTopic(String value){
        if(value.length()>=2&&value.startsWith("#")&&value.endsWith("#"))
            value=value.substring(1,value.length()-1);
        String topic=Normalizer.normalize(value,Normalizer.Form.NFC).replaceAll(" +"," ").replaceAll("^ | $","");
        if(topic.codePointCount(0,topic.length())>60||!topic.matches("[\\p{L}\\p{N}_.+ -]+")||
                !topic.matches(".*[\\p{L}\\p{N}].*"))return null;
        return new SourceLink("coolapk_topic",topic,"酷安");
    }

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
            case "coolapk.com":case "www.coolapk.com":
                if(path.matches("/u/"+uid))return new SourceLink("coolapk_user",path.substring(3),"酷安");
                if(path.matches("/(t|huati)/[^/]+")){
                    String decoded=uri.getPath();
                    if(uri.getRawPath().endsWith("/"))decoded=decoded.substring(0,decoded.length()-1);
                    return coolTopic(decoded.substring(path.indexOf('/',1)+1));
                }
                break;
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

    String displayName(String text){
        String clean=text.trim();
        if("rss".equals(kind)||clean.isEmpty())return clean;
        String prefix=switch(kind){
            case "weibo" -> "微博";
            case "bili_video","bili_dynamic" -> "B站";
            case "x" -> "X";
            case "telegram" -> "Telegram";
            case "youtube" -> "YouTube";
            default -> label;
        }+" · ";
        if(bili()&&clean.startsWith("B 站 · "))clean=clean.substring(6);
        String result=clean.startsWith(prefix)?clean:prefix+clean;
        return result.codePointCount(0,result.length())>60?result.substring(0,result.offsetByCodePoints(0,60)):result;
    }
    String suggestedName(){
        if(kind.startsWith("coolapk_"))return displayName(value);
        return kind.equals("rss")?label:label+" · "+value;
    }
    String[] kinds(int choice){
        if(!bili())return new String[]{kind};
        if(choice==2)return new String[]{"bili_video","bili_dynamic"};
        return new String[]{choice==1?"bili_dynamic":"bili_video"};
    }
}
