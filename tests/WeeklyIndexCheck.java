package cn.shiye.reader;

import java.util.*;

public final class WeeklyIndexCheck {
    public static void main(String[] args) throws Exception {
        SortedMap<Integer,String> rows=WeeklyIndex.parse(
            "第 2 期：[Second](docs/issue-2.md)\n[First](docs/issue-1.md)\n"+
            "[Duplicate](docs/issue-2.md)\n[Other](https://other.example.org/docs/issue-3.md)\n"+
            "[Path](docs/issue-4.md/../a)\n[Zero](docs/issue-0.md)");
        if(rows.size()!=2||rows.firstKey()!=2||!"Second".equals(rows.get(2)))throw new AssertionError();
        if(!WeeklyIndex.file(2).equals("docs/issue-2.md"))throw new AssertionError();
        if(!"text  link".equals(WeeklyIndex.readable("text ![](image.jpg) [link](https://example.org/)")))
            throw new AssertionError();
        String base=WeeklyIndex.issueUrl(1);
        for(String edge:new String[]{"https://gw.alipayobjects.com/zos/k/cover.jpg","https://cdn.fliggy.com/pic/a.png"}){
            if(!WeeklyIndex.resolve(base,edge,true).equals(edge)||
               !WeeklyIndex.resolve(base,edge+"?track=a",true).isEmpty())throw new AssertionError("cover URL");
        }
        if(!WeeklyIndex.resolve(base,"https://gw.alipayobjects.com/other/a.jpg",true).isEmpty()||
           !WeeklyIndex.resolve(base,"https://cdn.fliggy.com/pic/x.svg",true).isEmpty())throw new AssertionError("cover scope");
        WeeklyIndex.Page page=WeeklyIndex.parseArticle("# Sample\n## Title\n[link](issue-2.md) and **bold**\n"+
                "![photo](../assets/photo.png)\n<img alt='second' src=\"https://cdn.tw93.fun/photo.jpg\">\n"+
                "![hidden](https://localhost/private)\n[bad](javascript:test)\n"+
                "\u0060\u0060\u0060\n![ignore](a.jpg)\n\u0060\u0060\u0060",base,"Fallback");
        if(!"Sample".equals(page.title)||page.images!=2||!page.text.toString().contains("link and bold")
                ||page.parts.stream().noneMatch(p->Boolean.TRUE.equals(p.get("heading")))
                ||page.parts.stream().noneMatch(p->Boolean.TRUE.equals(p.get("b")))
                ||page.parts.stream().noneMatch(p->"https://github.com/ruanyf/weekly/blob/master/docs/issue-2.md".equals(p.get("link")))
                ||page.parts.stream().noneMatch(p->"https://raw.githubusercontent.com/ruanyf/weekly/master/assets/photo.png".equals(p.get("src")))
                ||page.parts.stream().anyMatch(p->"bad".equals(p.get("text"))&&p.containsKey("link")))
            throw new AssertionError("rich article");
        for(String raw:new String[]{"https://cdn.beekka.com.example.org/blogimg/fake.jpg","https://user@cdn.tw93.fun/a",
                "https://cdn.tw93.fun:8443/a","https://raw.githubusercontent.com/other/repo/master/p.png",
                "../../third-party/file","data:image/png,body","javascript:test","file:///private","https://127.0.0.1/"})
            if(!WeeklyIndex.resolve(base,raw,true).isEmpty())throw new AssertionError("not permitted");
        if(!"https://tw93.fun/photo.png".equals(WeeklyIndex.resolve("https://tw93.fun/archives/a.md","../photo.png",true)))
            throw new AssertionError("relative");
        if(!"https://weekly.tw93.fun/img/a.png".equals(WeeklyIndex.resolve("https://weekly.tw93.fun/3","/img/a.png",true)))
            throw new AssertionError("weekly image");
        WeeklyIndex.Page linked=WeeklyIndex.parseArticle("[![](a.png)](https://example.org/)",base,"sample");
        if(linked.images!=1||!"https://example.org/".equals(linked.parts.get(1).get("link")))
            throw new AssertionError("linked picture");
        if(WeeklyIndex.parseArticle("![alt](pic.png)\n".repeat(110),base,"title").images!=100)
            throw new AssertionError("image limit");
        if(!WeeklyIndex.parseArticle("a\n".repeat(4200),base,"title").parts.isEmpty())
            throw new AssertionError("text fallback");
        System.out.println("WeeklyIndex fixtures OK");
        if(args.length==1 && args[0].equals("--public")){
            rows=WeeklyIndex.parse(WeeklyIndex.download(0));
            if(!rows.containsKey(1)||rows.size()<400)throw new AssertionError();
            System.out.println("Public issues="+rows.size());
            for(int id:new int[]{1,422}){
                WeeklyIndex.Page issue=WeeklyIndex.parseArticle(WeeklyIndex.download(id),WeeklyIndex.issueUrl(id),"");
                long links=issue.parts.stream().filter(p->p.containsKey("link")).count();
                if(issue.text.length()<500||issue.images==0||links==0)throw new AssertionError();
                String src=issue.parts.stream().filter(p->p.containsKey("src")).findFirst().get().get("src").toString();
                byte[] bytes=WeeklyIndex.image(src);
                if(bytes.length<32)throw new AssertionError();
                System.out.printf("Issue %d: %d chars, %d links, %d images, first image %d bytes%n",
                        id,issue.text.length(),links,issue.images,bytes.length);
            }
        }
    }
}
