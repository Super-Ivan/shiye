package cn.shiye.reader;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** 离线副本和旧服务的正文链接也要在手机端检查。 */
final class ArticleLinks {
    private static final Pattern DOMAIN=Pattern.compile(
            "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]*");
    static String host(String url){
        if(url==null||url.length()>2048||!url.startsWith("https://"))return null;
        try{
            URI uri=URI.create(url);
            if(uri.getHost()==null||uri.getRawUserInfo()!=null||
                    (uri.getPort()!=-1&&uri.getPort()!=443))return null;
            String host=uri.getHost().toLowerCase(Locale.ROOT);
            if(!DOMAIN.matcher(host).matches()||host.matches(".*\\.(local|localhost|internal|lan|home|onion)"))
                return null;
            return host;
        }catch(IllegalArgumentException invalid){return null;}
    }

    static boolean placeholder(String text){
        return text.trim().matches("(\\[视频无法显示\\]|视频无法(显示|播放)|无法(显示|播放)视频|"+
                "(您|你)的浏览器不支持(播放)?视频)[。！!]?");
    }
}
