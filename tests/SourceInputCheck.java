package cn.shiye.reader;

import java.util.List;

/** 无网络，分享参数均为合成内容。 */
public final class SourceInputCheck {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static void profile(String text,String kind,String value){
        List<String> links=SourceInput.links(text);
        check(links.size()==1);
        SourceLink link=SourceInput.parse(links.get(0));
        check(link!=null&&kind.equals(link.kind)&&value.equals(link.value));
    }
    public static void main(String[] args){
        profile("公开频道：https\\://t.me/weekly_sample","telegram","weekly_sample");
        profile("微博主页 https\\://weibo.com/u/1234567890\\","weibo","1234567890");
        profile("来自 X：https\\://x.com/sample_ai?s=sample。","x","sample_ai");
        profile("https://youtube.com/@sample_channel?si=sample","youtube","@sample_channel");
        profile("https://m.youtube.com/@%E6%B5%8B%E8%AF%95/videos","youtube","@测试");
        profile("订阅 https://example.org/feed.xml","rss","https://example.org/feed.xml");
        profile("https://space.bilibili.com/123/dynamic","bili_video","123");
        profile("https://m.bilibili.com/space/456/dynamic?from=share","bili_video","456");
        check(SourceInput.manual("bili_dynamic","123","B 站")==null);
        String shortUrl="https://b23.tv/example";
        String channel="https://youtube.com/@sample_channel?si=example";
        List<String> urls=SourceInput.links("【个人空间】 "+shortUrl+channel);
        check(urls.equals(List.of(shortUrl,channel)));
        check(BiliShare.shortUrl(urls.get(0)).equals(shortUrl));
        check(SourceInput.needsId(SourceInput.parse(urls.get(1))));
        check(SourceInput.links(channel+"\n"+channel).size()==1);
        check(SourceInput.links("https://example.org/"+"x".repeat(4000)).size()==1);
        check(SourceInput.links("x".repeat(4097)).isEmpty());
        check(SourceInput.manual("x","@example","X")!=null);
        check(SourceInput.manual("telegram","@sample","Telegram")!=null);
        check(SourceInput.manual("weibo","1234","微博")!=null);
        check(SourceInput.manual("bili_video","01234","B 站")==null);
        check(SourceInput.manual("x","not an account","X")==null);
        check(SourceInput.needsId(SourceInput.manual("youtube","@example","YouTube")));
        for(String bad:List.of("https://youtube.com.evil.test/@user","https://youtube.com/@a%2fb",
                "https://user@youtube.com/@user","https://youtube.com:444/@user","https://x.com/home",
                "https://t.me/+invite","https://example.org/feed?key=sample","https://x.com/example/status/123"))
            check(SourceInput.parse(bad)==null);
        System.out.println("SourceInput OK");
    }
}
