package cn.shiye.reader;

import java.io.*;
import java.net.URL;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import javax.net.ssl.HttpsURLConnection;

/** 目录只提供期号和标题。公开正文内的图片另按允许的 HTTPS 主机及路径核验。 */
final class WeeklyIndex {
    static final String SITE="https://github.com/ruanyf/weekly";
    private static final Pattern ENTRY=Pattern.compile("\\[([^\\r\\n]{1,300}?)\\]\\((?:\\./)?docs/issue-([1-9][0-9]{0,4})\\.md\\)");
    static SortedMap<Integer,String> parse(String text){
        SortedMap<Integer,String> issues=new TreeMap<>(Collections.reverseOrder());
        Matcher m=ENTRY.matcher(text);
        while(m.find())issues.putIfAbsent(Integer.parseInt(m.group(2)),m.group(1));
        return issues;
    }
    static String file(int id){
        if(id<0||id>99999)throw new IllegalArgumentException();
        return id==0?"README.md":"docs/issue-"+id+".md";
    }
    static String download(int id) throws IOException {
        URL target=new URL("https://raw.githubusercontent.com/ruanyf/weekly/master/"+file(id));
        HttpsURLConnection c=(HttpsURLConnection)target.openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(7000);c.setReadTimeout(10000);
        try{
            if(c.getResponseCode()!=200)throw new IOException();
            try(InputStream in=c.getInputStream();ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
                byte[] buf=new byte[8192];
                for(int n;(n=in.read(buf))!=-1;){
                    if(bytes.size()+n>512*1024)throw new IOException();
                    bytes.write(buf,0,n);
                }
                String body=bytes.toString(StandardCharsets.UTF_8.name());
                if(body.trim().isEmpty())throw new IOException();
                return body;
            }
        }finally{c.disconnect();}
    }
    private static final Pattern HEADING=Pattern.compile("^(#{1,6})\\s+(.+)$");
    private static final Pattern LINKED_IMAGE=Pattern.compile(
            "\\[(!\\[[^\\[\\]\\n]{0,300}\\]\\([^\\s()]{1,2048}\\))\\]\\(([^\\s()]{1,2048})\\)");
    private static final Pattern INLINE=Pattern.compile(
            "(!?)\\[([^\\[\\]\\n]{0,300})\\]\\(([^\\s()]{1,2048})(?:\\s+\"[^\"]{0,300}\")?\\)"
            +"|<img\\s+([^>]{1,4096})>|\\*\\*([^*\\n]{1,500})\\*\\*|\u0060([^\u0060\\n]{1,500})\u0060",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE=Pattern.compile(
            "(?:^|\\s)(src|data-src|alt|width|height)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
            Pattern.CASE_INSENSITIVE);
    private static final String RAW="https://raw.githubusercontent.com/ruanyf/weekly/master/";

    // 相对图片从固定仓库获取，文章链接交给应用内浏览器；从不自动下载链接目标。
    static String resolve(String base,String raw,boolean picture){
        if(raw.isEmpty()||raw.length()>2048||raw.startsWith("#"))return "";
        try{
            URI uri=URI.create(base).resolve(raw.replace("&amp;","&")).normalize().parseServerAuthority();
            String scheme=uri.getScheme();
            if(uri.getHost()==null||uri.getRawUserInfo()!=null||uri.getPort()!=-1||
                !("https".equalsIgnoreCase(scheme)||"http".equalsIgnoreCase(scheme)))return "";
            String url="https"+uri.toASCIIString().substring(scheme.length());
            if(!picture){
                if(url.startsWith(RAW))return SITE+"/blob/master/"+url.substring(RAW.length());
                return url;
            }
            String host=uri.getHost().toLowerCase(Locale.ROOT);
            if(uri.getPath().contains("/../")||uri.getPath().contains("\\"))return "";
            if("raw.githubusercontent.com".equals(host)){
                if(!url.startsWith(RAW))return "";
            }else if("cdn.beekka.com".equals(host)||"www.ruanyifeng.com".equals(host)){
                if(!uri.getPath().startsWith("/blogimg/"))return "";
            }else if("gw.alipayobjects.com".equals(host)||"cdn.fliggy.com".equals(host)){
                String prefix=host.equals("gw.alipayobjects.com")?"/zos/":"/";
                if(!uri.getRawPath().startsWith(prefix)||uri.getRawQuery()!=null||
                        !uri.getRawPath().matches("(?i)/[a-z0-9_./-]+\\.(png|jpe?g|gif|webp)"))return "";
            }else if(!"cdn.tw93.fun".equals(host)&&!"tw93.fun".equals(host)&&!"weekly.tw93.fun".equals(host)
                    &&!"www.zhangxinxu.com".equals(host)&&!"image.zhangxinxu.com".equals(host))return "";
            return url;
        }catch(IllegalArgumentException|java.net.URISyntaxException e){return "";}
    }
    static byte[] image(String target) throws IOException{
        if(target.isEmpty()||!target.equals(resolve(RAW,target,true)))throw new IOException();
        HttpsURLConnection c=(HttpsURLConnection)new URL(target).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(6000);c.setReadTimeout(7500);
        c.setRequestProperty("User-Agent","Shiye/1.0 (RSS reader)");
        c.setRequestProperty("Accept","image/webp,image/png,image/jpeg,image/gif");
        c.setRequestProperty("Accept-Encoding","identity");
        try{
            if(c.getResponseCode()!=200)throw new IOException();
            long size=c.getContentLengthLong();
            if(size==0||size>4000000)throw new IOException();
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] data=new byte[8192];
                for(int n;(n=in.read(data))!=-1;){
                    if(n+out.size()>4000000)throw new IOException();
                    out.write(data,0,n);
                }
                if(size>=0&&size!=out.size())throw new IOException();
                return out.toByteArray();
            }
        }finally{c.disconnect();}
    }

    /** 只生成原生排版片段，不执行 HTML。超出排版限额时仍保留纯文本正文。 */
    static final class Page {
        final List<Map<String,Object>> parts=new ArrayList<>();
        final StringBuilder text=new StringBuilder();
        String title;
        int gap,images;
        boolean plain;
        Page(String fallback){title=fallback;}
        void emit(String value,String mark,String link){
            if(value.isEmpty())return;
            boolean photo="image".equals(mark);
            if(!photo){
                if(gap>0&&text.length()>0)text.append(gap==1?"\n":"\n\n");
                text.append(value);
            }
            if(parts.size()>=4096||text.length()>150000){plain=true;parts.clear();}
            if(plain){gap=0;return;}
            Map<String,Object> part=new HashMap<>();
            if(photo){
                if(images>=100)return;
                part.put("image",images++);part.put("src",value);part.put("alt",link);
            }else{
                part.put("text",value);
                if(!mark.isEmpty())part.put(mark,true);
                if(!link.isEmpty())part.put("link",link);
                if(gap>0)part.put("break",gap);
                gap=0;
            }
            parts.add(part);
        }
        void image(String base,String raw,String alt){
            String src=resolve(base,raw,true);
            if(!src.isEmpty())emit(src,"image",alt.substring(0,Math.min(180,alt.length())));
            else if(!alt.isEmpty())emit(alt,"caption","");
        }
        void imageTag(String base,String attrs){
            Matcher attr=ATTRIBUTE.matcher(attrs);
            String src="",alt="";
            while(attr.find()){
                String name=attr.group(1).toLowerCase(Locale.ROOT);
                String value=attr.group(2)!=null?attr.group(2):attr.group(3)!=null?attr.group(3):attr.group(4);
                if(name.equals("alt"))alt=value;
                else if(name.equals("data-src")||name.equals("src")&&src.isEmpty())src=value;
                else if((name.equals("width")||name.equals("height"))&&value.matches("[012]"))return;
            }
            image(base,src,alt);
        }
    }
    static Page parseArticle(String markdown,String base,String title){
        Page page=new Page(title);
        boolean code=false;
        for(String raw:markdown.split("\\n")){
            String line=raw.trim();
            if(line.startsWith("\u0060\u0060\u0060")){code=!code;continue;}
            if(line.isEmpty())continue;
            page.gap=code?1:2;
            if(code){page.emit(raw,"pre","");continue;}
            Matcher heading=HEADING.matcher(line);
            if(heading.matches()){
                if(heading.group(1).length()==1&&page.parts.isEmpty()&&page.text.length()==0)
                    page.title=heading.group(2);
                else page.emit(heading.group(2),"heading","");
                continue;
            }
            String style="";
            if(line.startsWith("> ")){style="quote";line=line.substring(2);}
            else if(line.startsWith("<small>")&&line.endsWith("</small>")){
                style="caption";line=line.substring(7,line.length()-8);
            }
            if(line.startsWith("* ")||line.startsWith("- "))line="• "+line.substring(2);
            // 带链接的配图仍可点按放大，原跳转作为单独的文字链接。
            if(line.contains("[!["))line=LINKED_IMAGE.matcher(line).replaceAll("$1[查看图片链接 ↗]($2)");
            Matcher m=INLINE.matcher(line);
            int from=0;
            while(m.find()){
                page.emit(line.substring(from,m.start()),style,"");
                if(m.group(4)!=null)page.imageTag(base,m.group(4));
                else if(m.group(5)!=null)page.emit(m.group(5),"b","");
                else if(m.group(6)!=null)page.emit(m.group(6),"code","");
                else if("!".equals(m.group(1)))page.image(base,m.group(3),m.group(2));
                else page.emit(m.group(2),style,resolve(base,m.group(3),false));
                from=m.end();
            }
            page.emit(line.substring(from),style,"");
        }
        return page;
    }
    static String issueUrl(int issue){return RAW+file(issue);}
    static String readable(String md){return parseArticle(md,RAW,"").text.toString();}
}
