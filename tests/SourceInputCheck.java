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
        profile("酷安分享 https://www.coolapk.com/u/123456/?from=share。","coolapk_user","123456");
        profile("来自酷安 https://coolapk.com/t/Android%20%E7%8E%A9%E6%9C%BA#list","coolapk_topic","Android 玩机");
        profile("https://www.coolapk.com/t/中文C++","coolapk_topic","中文C++");
        profile("https://www.coolapk.com/huati/中文C++/","coolapk_topic","中文C++");
        SourceLink user=SourceInput.manual("coolapk_user","123456","酷安用户");
        check(user.suggestedName().equals("酷安 · 123456")&&user.displayName("酷安 · 示例").equals("酷安 · 示例"));
        SourceLink topic=SourceInput.manual("coolapk_topic","#Android  玩机#","酷安话题");
        check(topic.value.equals("Android 玩机")&&topic.suggestedName().equals("酷安 · Android 玩机"));
        check(SourceInput.manual("coolapk_topic","Cafe\u0301","酷安话题").value.equals("Café"));
        check(SourceInput.manual("coolapk_topic","酷".repeat(60),"酷安话题").suggestedName().length()==60);
        for(String bad:List.of("0","-1","001","1.1","用户"))check(SourceInput.manual("coolapk_user",bad,"酷安用户")==null);
        for(String bad:List.of("..","+++","a/b","Android#","a?b","酷".repeat(61),"a\nb"))
            check(SourceInput.manual("coolapk_topic",bad,"酷安话题")==null);
        for(String bad:List.of("https://www.coolapk.com/t/%2Fbad","https://coolapk.com/t/%252Fbad",
                "https://coolapk.com/t/../a","https://coolapk.com/t/a%0A","https://coolapk.com/u/001","https://coolapk.com/t/a%2f",
                "https://evil.coolapk.com/u/123","https://coolapk.com/feed/123","https://coolapk.com:444/u/123"))
            check(SourceInput.parse(bad)==null);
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
