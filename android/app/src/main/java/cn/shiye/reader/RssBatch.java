package cn.shiye.reader;

import android.util.Xml;
import java.io.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import org.xmlpull.v1.XmlPullParser;

/** 只解析本机文件和粘贴文本。网络、首抓和实际去重依然由 Hub 负责。 */
final class RssBatch {
    static final int BYTES=1024*1024, ROWS=500;
    static final class Entry {
        final String name,url,folder,skip;
        boolean checked;
        String result="";
        Entry(String name,String url,String folder,String skip){
            this.name=name;this.url=url;this.folder=folder;this.skip=skip;
        }
    }
    final List<Entry> rows=new ArrayList<>();
    private final Map<String,String> existing=new HashMap<>();
    private final Set<String> seen=new HashSet<>();
    final int capacity;
    int eligible;
    private RssBatch(JSONArray sources) throws JSONException {
        capacity=Math.max(0,100-sources.length());
        for(int i=0;i<sources.length();i++){
            JSONObject s=sources.getJSONObject(i);
            String url=canonical(s.optString("url"));
            if(!url.isEmpty())existing.put(url,s.optBoolean("archived")?"已归档":s.optBoolean("enabled")?"已订阅":"已停用");
        }
    }
    static String read(InputStream input) throws IOException {
        if(input==null)throw new IOException();
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buf=new byte[8192];
        for(int n;(n=input.read(buf))!=-1;){
            if(out.size()+n>BYTES)throw new IllegalArgumentException("文件超过 1 MB，请拆分后再导入");
            out.write(buf,0,n);
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
    }
    static String canonical(String value){
        try{
            if(value.length()>2048||!value.matches("[!-~]+"))return "";
            URI u=URI.create(value);
            if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||
               u.getRawUserInfo()!=null||(u.getPort()!=-1&&u.getPort()!=443))return "";
            String host=u.getHost().toLowerCase(Locale.ROOT);
            if(!host.contains(".")||!host.matches("[a-z0-9.-]+")||host.endsWith(".local")||
                host.endsWith(".localhost")||host.matches("[0-9.]+"))return "";
            String path=u.getRawPath(),query=u.getRawQuery();
            return "https://"+host+(path.isEmpty()?"/":path)+(query==null||query.isEmpty()?"":"?"+query);
        }catch(IllegalArgumentException invalid){return "";}
    }
    static String clean(String text,int max){
        String value=text.replaceAll("[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069]"," ").trim();
        return value.codePointCount(0,value.length())<=max?value:value.substring(0,value.offsetByCodePoints(0,max));
    }
    private void add(String name,String raw,String group){
        if(rows.size()>=ROWS)throw new IllegalArgumentException("一次最多预览 500 条，请拆分后导入");
        String url=canonical(raw.trim());
        String skip=url.isEmpty()?"无效地址，仅支持公开 HTTPS":existing.getOrDefault(url,"");
        if(skip.isEmpty()&&!seen.add(url))skip="本次重复";
        if(name.trim().isEmpty())name=url.isEmpty()?"第 "+(rows.size()+1)+" 条":URI.create(url).getHost();
        Entry row=new Entry(clean(name,60),url,clean(group,30),skip);
        if(skip.isEmpty()){
            eligible++;
            row.checked=eligible<=capacity;
        }
        rows.add(row);
    }
    RssBatch retry(JSONArray sources) throws JSONException {
        RssBatch pending=new RssBatch(sources);
        for(Entry row:rows)if(row.checked&&!"已添加".equals(row.result))
            pending.add(row.name,row.url,row.folder);
        return pending;
    }
    static RssBatch parse(String raw,JSONArray sources) throws JSONException {
        if(raw.length()>BYTES||raw.getBytes(StandardCharsets.UTF_8).length>BYTES)
            throw new IllegalArgumentException("输入超过 1 MB，请拆分后导入");
        String text=raw.trim().replaceFirst("^\uFEFF","").trim();
        RssBatch result=new RssBatch(sources);
        if(text.startsWith("<"))result.opml(text);
        else for(String line:text.split("[\\r\\n]+")){
            String s=line.trim();
            if(s.isEmpty()||s.startsWith("#"))continue;
            int start=s.toLowerCase(Locale.ROOT).indexOf("https://");
            if(start>0&&Character.isWhitespace(s.charAt(start-1)))result.add(s.substring(0,start),s.substring(start),"");
            else result.add("",s,"");
        }
        if(result.rows.isEmpty())throw new IllegalArgumentException("没有找到订阅地址，请检查列表或 OPML 文件");
        return result;
    }
    private void opml(String text){
        String lower=text.toLowerCase(Locale.ROOT);
        if(lower.contains("<!doctype")||lower.contains("<!entity")||text.indexOf(0)>=0)
            throw new IllegalArgumentException("不支持含文档类型或实体声明的文件");
        try{
            XmlPullParser xml=Xml.newPullParser();
            xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
            xml.setInput(new StringReader(text));
            String[] folders=new String[34];
            folders[0]="";boolean body=false;
            for(int e=xml.next();e!=XmlPullParser.END_DOCUMENT;e=xml.next()){
                int d=xml.getDepth();
                if(e==XmlPullParser.END_TAG&&d==2)body=false;
                if(e!=XmlPullParser.START_TAG)continue;
                if(d>32)throw new IllegalArgumentException("OPML 目录层级过多");
                String tag=xml.getName();
                if(d==1&&!"opml".equalsIgnoreCase(tag))throw new IllegalArgumentException("请选择 OPML 订阅清单，单个 RSS 请粘贴地址");
                if(d==2)body="body".equalsIgnoreCase(tag);
                folders[d]=folders[d-1];
                if(!body||!"outline".equalsIgnoreCase(tag))continue;
                String url=null,title="",name="";
                for(int i=0;i<xml.getAttributeCount();i++){
                    String key=xml.getAttributeName(i),v=xml.getAttributeValue(i);
                    if("xmlUrl".equalsIgnoreCase(key))url=v;
                    if("text".equalsIgnoreCase(key))name=v;
                    if("title".equalsIgnoreCase(key))title=v;
                }
                if(title.trim().isEmpty())title=name;
                if(url!=null)add(title,url,folders[d]);
                else if(!title.trim().isEmpty())folders[d]=title;
            }
        }catch(IllegalArgumentException invalid){throw invalid;}
        catch(Exception bad){throw new IllegalArgumentException("OPML 格式不完整，请检查文件");}
    }
}
