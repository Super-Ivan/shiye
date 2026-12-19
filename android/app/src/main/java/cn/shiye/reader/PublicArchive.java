package cn.shiye.reader;

import android.content.Intent;
import android.os.Bundle;
import android.text.*;
import android.text.style.*;
import android.util.Xml;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import org.xmlpull.v1.XmlPullParser;

/** 只在读者点开时读取作者公开目录。不把来源 URL 或 Hub 身份交给第三方。 */
public final class PublicArchive extends ReaderActivity {
    enum Site {
        TW("Tw93 博客","https://tw93.fun/"),
        TIDE("潮流周刊","https://weekly.tw93.fun/"),
        ZHANG("张鑫旭","https://www.zhangxinxu.com/wordpress/");
        final String label, home;
        Site(String label,String home){this.label=label;this.home=home;}
        String catalog(int page){
            if(this==TW)return home+"api/posts.jsonl";
            if(this==TIDE)return home+"api/posts.json";
            return home+"feed/"+(page==1?"":"?paged="+page);
        }
    }
    static Site identify(String address){
        for(Site site:Site.values())if(address.startsWith(site.home))return site;
        return null;
    }
    static void open(ReaderActivity owner,Site site){
        owner.startActivity(new Intent(owner,PublicArchive.class).putExtra("site",site.name()));
    }

    static String fetch(String url) throws IOException {
        HttpsURLConnection c=(HttpsURLConnection)new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setRequestProperty("User-Agent","Shiye/0.12.0 (personal RSS reader)");
        c.setConnectTimeout(6500);c.setReadTimeout(10000);
        try{
            if(c.getResponseCode()!=200)throw new IOException();
            try(InputStream in=c.getInputStream();ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
                byte[] block=new byte[8192];
                for(int n;(n=in.read(block))!=-1;){
                    if(bytes.size()+n>3000000)throw new IOException();
                    bytes.write(block,0,n);
                }
                return bytes.toString("UTF-8");
            }
        }finally{c.disconnect();}
    }

    static List<JSONObject> parse(Site site,String data) throws Exception{
        List<JSONObject> result=new ArrayList<>();
        if(site==Site.ZHANG){
            if(data.contains("<!DOCTYPE"))throw new IOException();
            XmlPullParser xml=Xml.newPullParser();
            xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
            xml.setInput(new StringReader(data));
            JSONObject entry=null;
            while(xml.next()!=XmlPullParser.END_DOCUMENT&&result.size()<50){
                String tag=xml.getName();
                if(xml.getEventType()==XmlPullParser.START_TAG){
                    if(xml.getDepth()==3&&"item".equals(tag))entry=new JSONObject();
                    else if(entry!=null&&xml.getDepth()==4){
                        if("title".equals(tag))entry.put("title",xml.nextText());
                        if("link".equals(tag))entry.put("url",xml.nextText().trim());
                        if("pubDate".equals(tag))entry.put("date",xml.nextText());
                        if("encoded".equals(tag))entry.put("html",xml.nextText());
                    }
                }else if(xml.getEventType()==XmlPullParser.END_TAG&&"item".equals(tag)&&entry!=null){
                    if(identify(entry.optString("url"))==site&&entry.has("title"))result.add(entry);
                    entry=null;
                }
            }
        }else{
            JSONArray entries=new JSONArray();
            if(site==Site.TW){
                BufferedReader reader=new BufferedReader(new StringReader(data));
                for(String line;(line=reader.readLine())!=null&&entries.length()<2000;)
                    if(!line.trim().isEmpty())entries.put(new JSONObject(line));
            }else entries=new JSONObject(data).getJSONArray("issues");
            for(int i=0;i<Math.min(entries.length(),2000);i++){
                JSONObject x=entries.getJSONObject(i);
                if(identify(x.optString("url"))!=site||!x.has("title"))continue;
                if(site==Site.TIDE&&(x.optInt("issue")<=0||x.optInt("issue")>99999))continue;
                result.add(x);
            }
        }
        return result;
    }
    static String wordpress(String html){
        // Android 的 HTML 文本解析器只生成 span，图片加载统一交给原生阅读器。
        Spanned s=Html.fromHtml(html,Html.FROM_HTML_MODE_COMPACT);
        StringBuilder md=new StringBuilder();
        int at=0;
        for(int end;at<s.length();at=end){
            end=Math.min(s.nextSpanTransition(at,s.length(),ImageSpan.class),
                    s.nextSpanTransition(at,s.length(),URLSpan.class));
            ImageSpan[] images=s.getSpans(at,end,ImageSpan.class);
            URLSpan[] links=s.getSpans(at,end,URLSpan.class);
            if(images.length>0)md.append("\n![](").append(images[0].getSource()).append(")\n");
            else if(links.length>0)md.append('[').append(s,at,end).append("](").append(links[0].getURL()).append(')');
            else md.append(s,at,end);
        }
        return md.toString();
    }

    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final List<JSONObject> entries=new ArrayList<>(),visible=new ArrayList<>();
    final Set<String> seen=new HashSet<>();
    Site site;
    LinearLayout catalog;
    TextView info,more;
    EditText query;
    BaseAdapter rows;
    int page=0,request;
    boolean busy;

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        site=Site.valueOf(getIntent().getStringExtra("site"));
        if(!bindSession(state))return;
        screen=catalog=box(false);catalog.setBackgroundColor(PAPER);setContentView(screen);
        header(site.label+" · 往期",true).addView(action("作者网站 ↗",()->Original.open(this,site.home)));
        query=new EditText(this);query.setHint(site==Site.ZHANG?"搜索已加载的标题":"搜索标题或日期");
        query.setSingleLine();query.setTextSize(16);pad(query,18,12);catalog.addView(query);
        info=text("",13,MUTED,false);pad(info,18,10);catalog.addView(info);
        ListView list=new ListView(this);list.setDivider(null);add(catalog,list,MATCH,0,1);
        more=action("继续加载",this::load);catalog.addView(more);
        rows=new BaseAdapter(){
            public int getCount(){return visible.size();}
            public JSONObject getItem(int i){return visible.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                JSONObject item=getItem(i);
                LinearLayout box=box(false);pad(box,18,0);gap(box,14);
                String date=item.optString("date");
                if(site==Site.ZHANG)try{
                    date=java.time.ZonedDateTime.parse(date,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toLocalDate().toString();
                }catch(java.time.DateTimeException ignored){}
                box.addView(text(date,13,GREEN,true));gap(box,5);
                box.addView(text(item.optString("title"),17,INK,true));gap(box,14);line(box);
                return box;
            }
        };
        list.setAdapter(rows);
        list.setOnItemClickListener((p,v,pos,id)->read(visible.get(pos)));
        query.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable s){filter();list.setSelection(0);}
        });
        load();
    }
    void filter(){
        String q=query.getText().toString().trim().toLowerCase(Locale.ROOT);
        visible.clear();
        for(JSONObject x:entries)if((x.optString("title")+" "+x.optString("date")).toLowerCase(Locale.ROOT).contains(q))visible.add(x);
        rows.notifyDataSetChanged();
        info.setText(visible.size()+" 篇  ·  公开目录，不同步收藏和已读");
    }
    void load(){
        if(busy)return;
        busy=true;more.setVisibility(View.GONE);info.setText("正在读取作者目录…");
        int next=page+1;
        worker.execute(()->{
            try{
                List<JSONObject> result=parse(site,fetch(site.catalog(next)));
                if(result.isEmpty()&&next==1)throw new IOException();
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    int old=entries.size();
                    for(JSONObject x:result)if(seen.add(x.optString("url")))entries.add(x);
                    page=next;busy=false;filter();
                    if(site==Site.ZHANG&&old<entries.size()&&page<100){
                        more.setText("加载更早的文章");more.setVisibility(View.VISIBLE);
                    }
                });
            }catch(Exception ex){
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    busy=false;info.setText("目录暂时无法读取，已加载的文章仍可阅读");
                    more.setText("重试");more.setVisibility(View.VISIBLE);
                });
            }
        });
    }
    void read(JSONObject item){
        String url=item.optString("url");
        int ticket=++request;
        screen=box(false);screen.setBackgroundColor(PAPER);setContentView(screen);
        LinearLayout bar=header(site.label,true);
        TextView typography=action("Aa",()->{});typography.setEnabled(false);
        typography.setContentDescription("阅读排版");bar.addView(typography);
        bar.addView(action("原文 ↗",()->Original.open(this,url)));line(screen);
        TextView status=action("正在读取正文…",()->{});screen.addView(status);
        worker.execute(()->{
            try{
                String md;
                if(site==Site.TW)md=item.getString("contentMarkdown");
                else if(site==Site.TIDE)md=new JSONObject(fetch(site.home+"api/posts/"+item.getInt("issue")+".json")).getString("contentMarkdown");
                else md=wordpress(item.getString("html"));
                if(md.trim().isEmpty())throw new IOException();
                JSONObject data=WeeklyArchive.article(md,url,item.optString("title"));
                runOnUiThread(()->{
                    if(ticket!=request||isDestroyed()||isFinishing())return;
                    status.setVisibility(View.GONE);WeeklyArchive.render(this,data,typography);
                });
            }catch(Exception ex){
                runOnUiThread(()->{
                    if(ticket!=request||isDestroyed()||isFinishing())return;
                    status.setText("正文读取失败，点此重试或查看原文");status.setOnClickListener(v->read(item));
                });
            }
        });
    }
    @Override public void onBackPressed(){
        if(screen==catalog){super.onBackPressed();return;}
        request++;screen=catalog;setContentView(catalog);
    }
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
}
