package cn.shiye.reader;

import java.net.URI;
import java.util.*;
import java.util.regex.*;

/** 仅处理用户粘贴的文本。重定向和已有订阅地址仍走严格的 SourceLink.parse。 */
final class SourceInput {
    private static final Pattern LINK=Pattern.compile("(?i)https://(?:(?!https?://)[^\\s　<>\"【】（）《》，。！？、；])++");
    static List<String> links(String text){
        if(text.length()>4096)return Collections.emptyList();
        String raw=text.replace("https\\://","https://").replace("\u200b","").replace("\ufeff","");
        Matcher match=LINK.matcher(raw);
        Set<String> urls=new LinkedHashSet<>();
        while(match.find())urls.add(match.group().replaceFirst("[\\\\)\\]。]+$",""));
        return new ArrayList<>(urls);
    }

    static SourceLink parse(String address){
        SourceLink local=SourceLink.parse(address);
        if(local!=null&&"bili_dynamic".equals(local.kind))
            return new SourceLink("bili_video",local.value,local.label);
        if(local!=null||address.length()>2048)return local;
        try{
            URI uri=URI.create(address);
            if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||
                !uri.getHost().toLowerCase(Locale.ROOT).matches("((www|m)\\.)?youtube\\.com")||
                uri.getRawUserInfo()!=null||(uri.getPort()!=-1&&uri.getPort()!=443))return null;
            String path=uri.getPath();
            if(path.matches("/@[\\p{L}\\p{N}_.-]{1,60}(/(videos|shorts|streams))?/?"))
                return new SourceLink("youtube",path.split("/")[1],"YouTube");
        }catch(IllegalArgumentException invalid){return null;}
        return null;
    }

    static boolean needsId(SourceLink link){
        return link!=null&&"youtube".equals(link.kind)&&link.value.startsWith("@");
    }

    static SourceLink manual(String kind,String raw,String label){
        if("coolapk_topic".equals(kind))return SourceLink.coolTopic(raw);
        if("coolapk_user".equals(kind))
            return raw.matches("[1-9][0-9]{0,19}")?new SourceLink(kind,raw,"酷安"):null;
        boolean valid=switch(kind){
            case "x" -> raw.matches("@?[a-zA-Z0-9_]{1,15}");
            case "telegram" -> raw.matches("@?[a-zA-Z][a-zA-Z0-9_]{3,31}");
            case "weibo","bili_video" -> raw.matches("[1-9][0-9]{0,19}");
            case "youtube" -> raw.matches("UC[a-zA-Z0-9_-]{22}|@[\\p{L}\\p{N}_.-]{1,60}");
            default -> false;
        };
        return valid?new SourceLink(kind,raw,label):null;
    }
}
