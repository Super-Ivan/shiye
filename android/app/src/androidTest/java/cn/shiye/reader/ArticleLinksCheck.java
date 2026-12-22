package cn.shiye.reader;

/** 可在开发机单独运行，无 Android 或网络依赖。 */
public final class ArticleLinksCheck {
    public static void main(String[] args){
        if(!"www.v2ex.com".equals(ArticleLinks.host("https://www.v2ex.com/t/42#r2")))
            throw new AssertionError("lost thread link");
        for(String invalid:new String[]{"http://example.org/","javascript:bad","intent://example.org/",
                "https://user@example.org","https://127.0.0.1","https://0x7f.1","https://[::1]/",
                "https://router.lan","https://localhost/","https://example.org:8443/",
                "https://example.org\\@host.com/","https://example.org/\nnext"}){
            if(ArticleLinks.host(invalid)!=null)throw new AssertionError(invalid);
        }
        if(!ArticleLinks.placeholder("视频无法显示")||ArticleLinks.placeholder("视频无法显示怎么办？"))
            throw new AssertionError("placeholder");
    }
}
