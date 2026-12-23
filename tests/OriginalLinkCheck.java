package cn.shiye.reader;

import java.util.ArrayList;
import java.util.List;

public final class OriginalLinkCheck {
    private static void expect(String raw,String app,String url){
        OriginalLink target=OriginalLink.parse(raw);
        if(target==null||!target.app.equals(app)||!target.url.equals(url))throw new AssertionError(raw);
    }
    private static void checkOrder(String raw,String mid,String https){
        String main="com.sina.weibo ",lite="com.weico.international ";
        List<String> expected=new ArrayList<>();
        if(mid!=null){
            expected.add(main+"sinaweibo://detail?mblogid="+mid);
            expected.add(lite+"sinaweibo://detail?mblogid="+mid);
        }
        expected.add(main+https);
        expected.add(lite+https);
        // 各个包均可能不存在、拒绝协议或仅接受网页，第一个成功后不可再外跳。
        for(int i=1;i<=expected.size()+1;i++){
            final int accept=i;
            List<String> attempts=new ArrayList<>();
            boolean opened=OriginalLink.parse(raw).open((pkg,target)->{
                attempts.add(pkg+" "+target);
                return attempts.size()==accept;
            });
            if(opened!=(i<=expected.size())||!attempts.equals(expected.subList(0,Math.min(i,expected.size()))))
                throw new AssertionError(attempts);
        }
    }
    public static void main(String[] args){
        expect("https://coolapk.com/feed/123456/?from=share#reply","com.coolapk.market","https://www.coolapk.com/feed/123456");
        for(String bad:List.of("https://coolapk.com/feed/0","https://coolapk.com/feed/1%2f2","https://coolapk.com.fake.org/feed/12"))
            if(OriginalLink.parse(bad)!=null)throw new AssertionError(bad);
        checkOrder("https://www.weibo.com/123/Hd1N2qpta/?next=https://example.org#feed","4331051486294436","https://weibo.com/123/Hd1N2qpta");
        checkOrder("https://m.weibo.cn/status/z0JH2lOMb?from=feed","3501756485200075","https://m.weibo.cn/status/z0JH2lOMb");
        checkOrder("https://m.weibo.cn/detail/4331051486294436?from=feed","4331051486294436","https://m.weibo.cn/detail/4331051486294436");
        checkOrder("https://weibo.com/123/A00000001","3600000000000001","https://weibo.com/123/A00000001");
        for(String id:new String[]{"zZZZZZZZZ","Z00000000000","0d1N2qpta","9999999999999999999","x","bad"}){
            String url="https://weibo.com/123/"+id;
            checkOrder(url,null,url);
        }
        String shortId="https://m.weibo.cn/detail/123456789";
        checkOrder(shortId,null,shortId);
        String weibo="com.sina.weibo",x="com.twitter.android",bili="tv.danmaku.bili",yt="com.google.android.youtube";
        expect("https://WWW.WEIBO.COM:443/123/AbCd/?from=feed#share",weibo,"https://weibo.com/123/AbCd");
        expect("https://m.weibo.cn/status/AbCd?from=feed",weibo,"https://m.weibo.cn/status/AbCd");
        expect("https://m.weibo.cn/detail/123",weibo,"https://m.weibo.cn/detail/123");
        String search="https://m.weibo.cn/search?containerid=100103type%3D1%26q%3D";
        checkOrder(search+"%E7%83%AD%E6%90%9C&next=other",null,search+"%E7%83%AD%E6%90%9C");
        expect("https://www.baidu.com/s?wd=hello+world&foo=1","com.baidu.searchbox","https://www.baidu.com/s?wd=hello%20world");
        expect("https://www.zhihu.com/question/123?foo=1","com.zhihu.android","https://www.zhihu.com/question/123");
        expect("https://www.36kr.com/p/123?foo=1","com.android36kr.app","https://www.36kr.com/p/123");
        expect("https://www.ithome.com/1/023/456.htm?foo=1","com.ruanmei.ithome","https://www.ithome.com/1/023/456.htm");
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
                search+"hello%26next%3Dother",search+"",search+"a&containerid=other","https://m.weibo.cn/search?containerid=1",
                "https://www.baidu.com/s?wd=x&wd=y","https://www.baidu.com/s?wd=a%0Ab","https://www.baidu.com/s?wd=%25",
                "https://www.zhihu.com/question/123/answer/1","https://www.ithome.com/1/023/456xhtm","https://www.36kr.com/p/123/login",
                "sinaweibo://detail?mblogid=4331051486294436","https://m.weibo.cn/status/z0JH2lOMb%26flag",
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
