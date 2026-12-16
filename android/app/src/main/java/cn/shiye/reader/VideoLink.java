package cn.shiye.reader;

import java.net.URI;
import java.util.Locale;

/** 从公开播放地址重建目标，只传视频标识和选集，不转发登录或追踪参数。 */
final class VideoLink {
    final String app,url;
    private VideoLink(String app,String url){this.app=app;this.url=url;}

    private static String param(URI uri,String name){
        String query=uri.getRawQuery();
        if(query==null)return "";
        String found=null;
        for(String part:query.split("&")){
            if(!part.startsWith(name+"="))continue;
            if(found!=null)return "";
            found=part.substring(name.length()+1);
        }
        return found==null?"":found;
    }

    static VideoLink parse(String raw){
        if(raw==null||raw.length()>2048)return null;
        URI uri;
        try{uri=URI.create(raw);}catch(IllegalArgumentException e){return null;}
        if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||
                uri.getRawUserInfo()!=null||(uri.getPort()!=-1&&uri.getPort()!=443))return null;
        String path=uri.getRawPath().replaceFirst("/$","");
        String id;
        switch(uri.getHost().toLowerCase(Locale.ROOT)){
            case "www.bilibili.com":case "m.bilibili.com":case "bilibili.com":
                if(!path.matches("/video/(BV[A-Za-z0-9]{10}|av[1-9][0-9]{0,19})"))return null;
                String p=param(uri,"p");
                return new VideoLink("tv.danmaku.bili","https://www.bilibili.com"+path+
                        (p.matches("[1-9][0-9]{0,4}")?"?p="+p:""));
            case "www.youtube.com":case "m.youtube.com":case "youtube.com":
                if(path.equals("/watch"))id=param(uri,"v");
                else if(path.matches("/(shorts|live|embed)/[A-Za-z0-9_-]{11}"))id=path.split("/")[2];
                else return null;
                break;
            case "youtu.be":
                if(path.isEmpty())return null;
                id=path.substring(1);
                break;
            default:return null;
        }
        return id.matches("[A-Za-z0-9_-]{11}")?
                new VideoLink("com.google.android.youtube","https://www.youtube.com/watch?v="+id):null;
    }
}
