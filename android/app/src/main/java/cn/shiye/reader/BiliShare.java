package cn.shiye.reader;

import java.io.IOException;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** 只向公开短链服务请求跳转头，不打开重定向页面。 */
final class BiliShare {
    private static final Pattern SHARE=Pattern.compile(
        "(?:【[^【】\\r\\n]{1,180}】[\\s　]*)?(https://(?:bili2233\\.cn|b23\\.tv)/[A-Za-z0-9_-]{1,80})/?(?:[?#][^\\s]*)?");

    static String shortUrl(String text){
        if(text.length()>2048)return null;
        Matcher m=SHARE.matcher(text.trim().replace("https\\://","https://"));
        return m.matches()?m.group(1):null;
    }

    interface Redirect { String location(String address) throws IOException; }
    static SourceLink resolve(String text,Redirect fetch) throws IOException {
        String address=shortUrl(text);
        for(int n=0;address!=null&&n<3;n++){
            String next=fetch.location(address);
            if(next==null||next.length()>4096)return null;
            if(next.startsWith("//"))next="https:"+next;
            SourceLink profile=SourceLink.parse(next.split("[?#]",2)[0]);
            if(profile!=null&&profile.bili())return profile;
            String hop=shortUrl(next);
            if(address.equals(hop))return null;
            address=hop;
        }
        return null;
    }
    static String redirect(String address) throws IOException {
        HttpsURLConnection c=(HttpsURLConnection)URI.create(address).toURL().openConnection();
        try{
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setUseCaches(false);
            int status=c.getResponseCode();
            return status==301||status==302||status==303||status==307||status==308?
                    c.getHeaderField("Location"):null;
        }finally{c.disconnect();}
    }
}
