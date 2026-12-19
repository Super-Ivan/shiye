package cn.shiye.reader;

public final class TelegramLinkCheck {
    public static void main(String[] args){
        for(String url:new String[]{"https://t.me/news_1/42","https://T.ME:443/s/news_1/42/?embed=1#post",
                "https://telegram.me/news_1/42?single","https://www.t.me/news_1/42?start=bad"}){
            if(!"tg://resolve?domain=news_1&post=42".equals(TelegramLink.parse(url)))throw new AssertionError(url);
        }
        if(!"tg://resolve?domain=news_1".equals(TelegramLink.parse("https://t.me/news_1")))throw new AssertionError();
        for(String url:new String[]{null,"http://t.me/news_1/42","tg://resolve?domain=news_1","https://t.me.evil.example/news_1/42",
                "https://evil.example@t.me/news_1/42","https://t.me:8443/news_1/42","https://t.me/c/1234/42",
                "https://t.me/+abcde","https://t.me/joinchat/token","https://t.me/share/url?url=value",
                "https://t.me/login/123456","https://t.me/proxy?server=example.org","https://t.me/news_1?start=example",
                "https://t.me/news_1/%34","https://t.me/news_1/0","https://t.me/news_1/9999999999","https://t.me/news_1/42/13"}){
            if(TelegramLink.parse(url)!=null)throw new AssertionError("unexpected Telegram target");
        }
        System.out.println("TelegramLink OK");
    }
}
