package cn.shiye.reader;

public final class OriginalLinkCheck {
    private static void expect(String raw,String app,String url){
        OriginalLink target=OriginalLink.parse(raw);
        if(target==null||!target.app.equals(app)||!target.url.equals(url))throw new AssertionError(raw);
    }
    public static void main(String[] args){
        String weibo="com.sina.weibo",x="com.twitter.android",bili="tv.danmaku.bili",yt="com.google.android.youtube";
        expect("https://WWW.WEIBO.COM:443/123/AbCd/?from=feed#share",weibo,"https://weibo.com/123/AbCd");
        expect("https://m.weibo.cn/status/AbCd?from=feed",weibo,"https://m.weibo.cn/status/AbCd");
        expect("https://m.weibo.cn/detail/123",weibo,"https://m.weibo.cn/detail/123");
        expect("https://mobile.twitter.com/example/status/42?s=1",x,"https://x.com/example/status/42");
        expect("https://x.com/i/web/status/42",x,"https://x.com/i/web/status/42");
        expect("https://x.com/example/status/42/video/1",x,"https://x.com/example/status/42/video/1");
        expect("https://t.bilibili.com/42?from=feed",bili,"https://t.bilibili.com/42");
        expect("https://m.bilibili.com/opus/42",bili,"https://www.bilibili.com/opus/42");
        expect("https://www.bilibili.com/read/cv42",bili,"https://www.bilibili.com/read/cv42");
        expect("https://m.bilibili.com/video/BV1234567890?p=2&from=feed",bili,"https://www.bilibili.com/video/BV1234567890?p=2");
        expect("https://youtu.be/abcdefghi01?si=test",yt,"https://www.youtube.com/watch?v=abcdefghi01");
        expect("https://youtube.com/shorts/abcdefghi01",yt,"https://www.youtube.com/watch?v=abcdefghi01");
        expect("https://youtube.com/post/abc_de-fghij",yt,"https://www.youtube.com/post/abc_de-fghij");
        for(String raw:new String[]{null,"","http://weibo.com/123/AbCd","https://weibo.com.example.org/123/AbCd",
                "https://weibo.com@evil.example/123/AbCd","https://example.org@weibo.com/123/AbCd",
                "https://weibo.com:444/123/AbCd","https://weibo.com/123/a%2Fb","https://weibo.com/123/../login",
                "https://x.com/example/status/0","https://x.com/intent/tweet","https://x.com/example/status/42%0a",
                "intent://x.com/example/status/42","https://t.bilibili.com/42/43","https://b23.tv/unknown",
                "https://youtube.com/watch?v=abcdefghi01&v=abcdefghij2","https://youtube.com/redirect?q=example",
                "https://example.org/news","https://t.me/news_1/42","https://weibo.com/1/X?"+"a".repeat(2048)}){
            if(OriginalLink.parse(raw)!=null)throw new AssertionError(raw);
        }
        System.out.println("OriginalLink OK");
    }
}
