package cn.shiye.reader;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.os.SystemClock;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import android.widget.TextView;
import org.json.JSONObject;
import org.json.JSONException;

/** 只在独立调试包内运行。使用保留域名，不读取服务器、配对或真实文章。 */
public final class ReaderCheck extends Instrumentation {
    private static final String SAMPLE="https://example.invalid/article";
    private volatile boolean missing;
    private volatile SampleBrowser browser;
    private String stage;
    public static final class SampleBrowser extends Original {
        volatile String loaded="";
        @Override WebViewClient createClient(){
            return new ReaderClient(){
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
                    String html="<meta name='viewport' content='width=device-width'>"+
                        "<a style='display:block;height:95vh' href='/second' target='_blank'>next</a>";
                    return new WebResourceResponse("text/html","UTF-8",
                        new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
                }
                @Override public void onPageFinished(WebView v,String url){loaded=url;}
            };
        }
    }

    public static final class MissingBrowser extends Original {
        @Override WebView createBrowser(){throw new IllegalStateException("test");}
    }
    public static final class SampleFeed extends Main {
        volatile String briefId;
        @Override protected void onNewIntent(Intent intent){
            if("cn.shiye.reader.BRIEF".equals(intent.getAction()))briefId=intent.getStringExtra("item");
            else super.onNewIntent(intent);
        }
        @Override SourceLink resolveShare(String address){
            return SourceLink.parse("https://m.bilibili.com/space/45678");
        }
        Intent videoIntent;
        int attempts;
        boolean unavailable,webFallback;
        @Override void checkSession(){} // 独立样例从不登录
        int pulls;
        @Override void refresh(){
            if(getIntent().getBooleanExtra("swipe",false))pulls++;
            else super.refresh();
        }
        @Override void load(boolean more){
            if(!getIntent().getBooleanExtra("swipe",false)){super.load(more);return;}
            pageHint();
        }
        @Override void async(Job job,Done done,Failed fail){
            if(!"detail".equals(page))throw new AssertionError("unexpected request");
            try{done.accept(items.get(34));}catch(Exception e){throw new AssertionError(e);}
        }
        @Override public void startActivity(Intent intent){
            if(Intent.ACTION_VIEW.equals(intent.getAction())){
                videoIntent=intent;attempts++;
                if(!"detail".equals(page))throw new AssertionError("no return page");
                if(unavailable)throw new android.content.ActivityNotFoundException();
                // 用隔离样例页模拟外部播放器的前后台切换。
                super.startActivity(new Intent(this,Original.class).putExtra("url",SAMPLE));
            }else if(intent.getComponent()!=null&&Original.class.getName().equals(intent.getComponent().getClassName())){
                webFallback=true;
            }else super.startActivity(intent);
        }
        @Override void enter(Intent intent){
            tab=intent.getIntExtra("tab",0);
            section=1;
            try{
                for(int i=0;i<65;i++)items.add(new JSONObject().put("id","sample-"+i)
                    .put("title","测试文章 "+i).put("starred",true).put("read",false));
                if(intent.hasExtra("sampleUrl"))items.get(34).put("url",intent.getStringExtra("sampleUrl"))
                        .put("kind",intent.getStringExtra("kind")).put("read",true).put("body","示例正文");
            }catch(JSONException e){throw new AssertionError(e);}
            savedIndex=34;
            savedTop=-dp(12);
            showFeed(true);
        }
    }
    @Override public Activity newActivity(ClassLoader loader,String name,Intent intent)
            throws InstantiationException,IllegalAccessException,ClassNotFoundException{
        if(missing&&name.equals(Original.class.getName()))return new MissingBrowser();
        if(name.equals(Original.class.getName()))return browser=new SampleBrowser();
        if(name.equals(Main.class.getName()))return new SampleFeed();
        return super.newActivity(loader,name,intent);
    }
    private boolean videosOnly;
    private String publicShare;
    @Override public void onCreate(Bundle args){
        videosOnly=args!=null&&"1".equals(args.getString("videos"));
        publicShare=args==null?null:args.getString("publicShare");
        start();
    }

    private static View find(View root,String label){
        if(label==null&&root instanceof WebView)return root;
        if(label!=null&&root instanceof TextView){
            String text=((TextView)root).getText().toString();
            if(label.equals("复制链接")||label.equals("在浏览器打开")){
                if(root.isClickable()&&text.equals(label))return root;
            }else if(text.contains(label))return root;
        }
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                View match=find(group.getChildAt(i),label);
                if(match!=null)return match;
            }
        }
        return null;
    }
    private void check(boolean unavailable){
        missing=unavailable;
        String url=SAMPLE+(unavailable?"/missing":"/renderer");
        Activity a=startActivitySync(new Intent(getTargetContext(),Original.class)
            .putExtra("url",url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForIdleSync();
        for(int i=0;i<40&&!a.hasWindowFocus();i++)android.os.SystemClock.sleep(50);
        Bundle result=new Bundle();
        runOnMainSync(()->{
            try{
                View root=a.getWindow().getDecorView();
                WebView web=(WebView)find(root,null);
                if(!unavailable){
                    if(web==null)throw new AssertionError("browser");
                    web.getWebViewClient().onRenderProcessGone(web,null);
                }
                if(find(root,null)!=null||find(root,unavailable?"无法启动":"停止响应")==null)
                    throw new AssertionError("message");
                if(!a.hasWindowFocus()||find(root,"在浏览器打开")==null)throw new AssertionError("focus");
                find(root,"复制链接").performClick();
                ClipboardManager clipboard=a.getSystemService(ClipboardManager.class);
                if(!url.contentEquals(clipboard.getPrimaryClip().getItemAt(0).getText()))
                    throw new AssertionError("copy");
                a.onBackPressed();
                if(!a.isFinishing())throw new AssertionError("back");
            }catch(Throwable error){
                result.putString("failure",error.getClass().getSimpleName()+" "+error.getMessage());
                a.finish();
            }
        });
        waitForIdleSync();
        if(result.containsKey("failure"))throw new AssertionError(result.getString("failure"));
    }
    private void awaitPage(String url){
        for(int i=0;i<120;i++){
            if(browser!=null&&url.equals(browser.loaded)&&browser.hasWindowFocus()){
                waitForIdleSync();
                return;
            }
            SystemClock.sleep(50);
        }
        throw new AssertionError(stage+" expected "+url+" got "+(browser==null?"no activity":browser.loaded));
    }
    private void clickLink(){
        int[] point=new int[2];
        runOnMainSync(()->{
            WebView v=(WebView)find(browser.getWindow().getDecorView(),null);
            v.getLocationOnScreen(point);
            point[0]+=v.getWidth()/2;
            point[1]+=v.getHeight()/2;
        });
        long at=SystemClock.uptimeMillis();
        for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
            MotionEvent e=MotionEvent.obtain(at,SystemClock.uptimeMillis(),action,point[0],point[1],0);
            sendPointerSync(e);
            e.recycle();
        }
        awaitPage("https://example.invalid/second");
    }
    private void navigation(){
        startActivitySync(new Intent(getTargetContext(),Original.class)
            .putExtra("url",SAMPLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            stage="first link";
            awaitPage(SAMPLE);
            clickLink();
            stage="back";
            runOnMainSync(()->browser.onBackPressed());
            awaitPage(SAMPLE);
            stage="second link";
            clickLink();
            stage="reload after renderer exit";
            SampleBrowser before=browser;
            runOnMainSync(()->{
                View root=before.getWindow().getDecorView();
                WebView v=(WebView)find(root,null);
                v.getWebViewClient().onRenderProcessGone(v,null);
                find(root,"刷新").performClick();
            });
            for(int i=0;i<100&&before==browser;i++)SystemClock.sleep(50);
            if(before==browser)throw new AssertionError("refresh did not restart");
            awaitPage("https://example.invalid/second");
            String[] copied={""};
            runOnMainSync(()->{
                find(browser.getWindow().getDecorView(),"复制链接").performClick();
                ClipboardManager manager=browser.getSystemService(ClipboardManager.class);
                copied[0]=manager.getPrimaryClip().getItemAt(0).getText().toString();
            });
            if(!"https://example.invalid/second".equals(copied[0]))throw new AssertionError("copy second");
        }finally{
            runOnMainSync(()->browser.finish());
            waitForIdleSync();
        }
    }
    private void checkPosition(int tab) throws JSONException {
        Main feed=(Main)startActivitySync(new Intent(getTargetContext(),Main.class)
            .putExtra("tab",tab).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            JSONObject states=new JSONObject().put("sample-2",new JSONObject()
                .put("starred",false).put("read",true)).put("sample-29",JSONObject.NULL);
            for(int stage=0;stage<4;stage++){
                waitForIdleSync();
                String[] position={""};
                runOnMainSync(()->{
                    int index=feed.list.getFirstVisiblePosition();
                    if(feed.list.getChildCount()>0&&index<feed.items.size())
                        position[0]=feed.items.get(index).optString("id")+"@"+feed.list.getChildAt(0).getTop();
                });
                String expected="sample-"+(stage>=2?35:34)+"@"+(-feed.dp(12));
                if(!expected.equals(position[0]))throw new AssertionError("stage "+stage+" "+position[0]+" expected "+expected);
                if(stage==3)break;
                if(stage==2){
                    JSONObject removed=new JSONObject().put("sample-10",JSONObject.NULL);
                    runOnMainSync(()->{
                        feed.savedIndex=feed.list.getFirstVisiblePosition();
                        feed.savedTop=feed.list.getChildAt(0).getTop();
                        feed.begin("detail");
                        feed.reconcile(removed);
                        feed.onBackPressed();
                    });
                    continue;
                }
                JSONObject changes=stage==0?states:new JSONObject().put("sample-34",JSONObject.NULL);
                runOnMainSync(()->feed.reconcile(changes));
            }
        }finally{
            runOnMainSync(feed::finish);
            waitForIdleSync();
        }
    }
    private void checkShelf() throws Exception {
        if(!Shelf.reason(new java.net.SocketTimeoutException()).equals("连接超时")||
            !Shelf.reason(new javax.net.ssl.SSLHandshakeException("fixture")).equals("证书验证失败")||
            !Shelf.reason(new Hub.Problem(403,"fixture")).equals("访问受限")||
            !Shelf.reason(new JSONException("fixture")).equals("响应格式异常"))
            throw new AssertionError("widget errors");
        JSONObject prior=new JSONObject().put("fetched",System.currentTimeMillis()).put("items",new org.json.JSONArray());
        runOnMainSync(()->{
            android.content.Context c=getTargetContext();
            View view=Shelf.views(c,0,"latest",true,prior,true,false)
                .apply(c,new android.appwidget.AppWidgetHostView(c));
            String stamp=((TextView)view.findViewById(R.id.stamp)).getText().toString();
            if(!stamp.startsWith("缓存 ")||!stamp.contains("打开拾页同步")||!view.findViewById(R.id.stamp).isClickable())
                throw new AssertionError("widget foreground recovery");
        });
        JSONObject group=new JSONObject().put("group_name","通勤").put("items",new org.json.JSONArray());
        for(boolean deleted:new boolean[]{false,true}){
            if(deleted)group.put("group_name","");
            runOnMainSync(()->{
                android.content.Context c=getTargetContext();
                View view=Shelf.views(c,0,"g-0123456789abcdef0123456789abcdef",true,group,false,false)
                    .apply(c,new android.appwidget.AppWidgetHostView(c));
                String title=((TextView)view.findViewById(R.id.mode)).getText().toString();
                String empty=((TextView)view.findViewById(R.id.empty_shelf)).getText().toString();
                if(!title.startsWith(deleted?"重选分组":"通勤")||
                    !empty.contains(deleted?"删除或合并":"本组暂无")||
                    view.findViewById(R.id.briefs).getVisibility()!=View.GONE)throw new AssertionError("widget group");
            });
        }
        Shelf.Batch batch=new Shelf.Batch();
        if(!batch.offer(new int[]{7})||batch.offer(new int[]{7,8,7})||
                !java.util.Arrays.equals(batch.take(),new int[]{7,8})||!batch.offer(new int[]{8}))
            throw new AssertionError("widget batch");
        JSONObject cache=new JSONObject("{\"updated\":1700000000,\"items\":[{\"title\":\"离线样例\",\"id\":\"sample\"}]}");
        for(int step=0;step<4;step++){
            int n=step;
            String[] actual=new String[3];
            runOnMainSync(()->{
                android.content.Context c=getTargetContext();
                  View view=Shelf.views(c,0,n==1?"picks":"latest",n!=3,n<2?cache:new JSONObject(),n==1,n!=1)
                      .apply(c,new android.appwidget.AppWidgetHostView(c));
                int i=0;
                  for(int id:new int[]{R.id.mode,R.id.stamp,R.id.empty_shelf})
                    actual[i++]=((TextView)view.findViewById(id)).getText().toString();
                  if(n<2){
                      android.widget.ListView list=view.findViewById(R.id.briefs);
                      View row=list.getAdapter().getView(0,null,list);
                      actual[2]=((TextView)row.findViewById(R.id.brief_title)).getText().toString();
                  }
            });
            if(!actual[0].startsWith(n==1?"精选":"最新")||
                    !actual[1].startsWith(n==3?"待配对":n==1?"未连上 Hub":"刷新中")||
                    !actual[2].equals(n==3?"打开拾页，连接你的订阅":n==2?"正在获取订阅…":"离线样例"))
                throw new AssertionError("widget state "+n);
        }
    }
    private void scrollBriefs() throws Exception {
        JSONObject data=new JSONObject().put("items",new org.json.JSONArray());
        org.json.JSONArray extra=new org.json.JSONArray();
        for(int i=0;i<40;i++)extra.put(new JSONObject().put("id","sample"+i).put("title","简讯 "+i)
                .put("source_name","测试频道").put("published",1700000000).put("excerpt","不应缓存")
                .put("category",i==0?"knowledge":"subscription"));
        Shelf.expand(data,extra);
        if(data.getJSONArray("items").length()!=30||data.toString().contains("excerpt")||
                data.getJSONArray("items").getJSONObject(0).getString("id").equals("sample0"))
            throw new AssertionError("brief scope");
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        android.widget.ListView[] ref=new android.widget.ListView[1];
        View[] rendered=new View[1];
        try{
            runOnMainSync(()->{
                android.appwidget.AppWidgetHostView host=new android.appwidget.AppWidgetHostView(feed);
                View view=Shelf.views(feed,42,"latest",true,data,true,false).apply(feed,host);
                rendered[0]=view;
                host.addView(view);
                feed.setContentView(host,new android.view.ViewGroup.LayoutParams(feed.dp(320),feed.dp(260)));
                ref[0]=view.findViewById(R.id.briefs);
            });
            waitForIdleSync();
            int[] xy=new int[2];
            runOnMainSync(()->{
                android.widget.ListView list=ref[0];
                if(list.getCount()!=30||!list.isVerticalScrollBarEnabled()||list.isScrollbarFadingEnabled()
                        ||list.getVerticalScrollbarPosition()!=View.SCROLLBAR_POSITION_RIGHT||!list.canScrollVertically(1))
                    throw new AssertionError("scroll not available");
                list.getLocationOnScreen(xy);
                xy[0]+=list.getWidth()-feed.dp(5);
                xy[1]+=list.getHeight()-feed.dp(12);
            });
            for(int swipe=0;swipe<4;swipe++){
                long start=SystemClock.uptimeMillis();
                for(int step=0;step<=12;step++){
                    MotionEvent event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),
                        step==0?MotionEvent.ACTION_DOWN:step==12?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE,
                        xy[0],xy[1]-feed.dp(step*14),0);
                    sendPointerSync(event);event.recycle();SystemClock.sleep(25);
                }
                SystemClock.sleep(350);
            }
            waitForIdleSync();
            if(ref[0].getFirstVisiblePosition()<5)throw new AssertionError("right drag failed");
            String[] expected=new String[1];
            runOnMainSync(()->{
                android.widget.ListView list=ref[0];
                expected[0]="sample"+(list.getFirstVisiblePosition()+2);
                list.performItemClick(list.getChildAt(1),list.getFirstVisiblePosition()+1,0);
            });
            for(int i=0;i<40&&feed.briefId==null;i++)SystemClock.sleep(50);
            if(!expected[0].equals(feed.briefId))throw new AssertionError("brief click "+feed.briefId);
            data.put("updated",1700000000).put("fetched",System.currentTimeMillis());
            runOnMainSync(()->{
                android.widget.RemoteViews next=Shelf.views(feed,42,"picks",true,data,false,false);
                Shelf.resetPosition(next,data);
                next.reapply(feed,rendered[0]);
            });
            for(int i=0;i<60&&ref[0].getFirstVisiblePosition()>0;i++)SystemClock.sleep(50);
            waitForIdleSync();
            String label=((TextView)rendered[0].findViewById(R.id.stamp)).getText().toString();
            if(ref[0].getFirstVisiblePosition()!=0||!label.startsWith("同步 ")||!label.contains("\n来源 "))
                throw new AssertionError("reset position or sync stamp");
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void linkPreview(){
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            runOnMainSync(feed::newSource);
            waitForIdleSync();
            runOnMainSync(()->{
                View root=feed.sessionDialog.getWindow().getDecorView();
                ViewGroup form=(ViewGroup)find(root,"全部").getParent().getParent();
                ((android.widget.EditText)form.getChildAt(1)).setText("【样例的个人空间-哔哩哔哩】 https://bili2233.cn/Example");
            });
            SystemClock.sleep(850);waitForIdleSync();
            runOnMainSync(()->{
                View root=feed.sessionDialog.getWindow().getDecorView();
                android.widget.RadioButton both=(android.widget.RadioButton)find(root,"全部");
                ViewGroup form=(ViewGroup)both.getParent().getParent();
                android.widget.EditText input=(android.widget.EditText)form.getChildAt(1);
                if(!both.isShown()||find(root,"B 站 · 45678")==null)throw new AssertionError("Bili preview");
                both.performClick();
                if(!both.isChecked())throw new AssertionError("scope");
                input.setText("https://x.com/example");
                if(both.isShown()||find(root,"X · example")==null)throw new AssertionError("X preview");
                feed.sessionDialog.cancel();
            });
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void video(String kind,String url,String pkg,boolean unavailable){
        browser=null;
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
            .putExtra("sampleUrl",url).putExtra("kind",kind).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            waitForIdleSync();
            runOnMainSync(()->{
                feed.unavailable=unavailable;
                View card=find(feed.list,"测试文章 34");
                while(card!=null&&!card.isClickable())card=(View)card.getParent();
                if(card==null||!card.performClick())throw new AssertionError("card");
            });
            waitForIdleSync();
            if(pkg!=null){
                if(feed.videoIntent==null||!pkg.equals(feed.videoIntent.getPackage())||
                        !feed.videoIntent.hasCategory(Intent.CATEGORY_BROWSABLE))throw new AssertionError("wrong target");
                if(!unavailable){
                    awaitPage(SAMPLE);
                    runOnMainSync(()->browser.finish());
                    waitForIdleSync();
                }
            }
            runOnMainSync(()->{
                if(!"detail".equals(feed.page)||!"sample-34".equals(feed.selected)||
                        find(feed.screen,"示例正文")==null||feed.attempts!=(pkg==null?0:1)||feed.webFallback)
                    throw new AssertionError("return to detail");
                if(unavailable){
                    find(feed.screen,"观看原视频").performClick();
                    if(!feed.webFallback)throw new AssertionError("manual fallback");
                }
                feed.onBackPressed();
                if(!"feed".equals(feed.page)||feed.savedIndex!=34)throw new AssertionError("back to feed");
            });
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void checkSwipes(){
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
            .putExtra("swipe",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            int[] directions={0,1,1,-1,-1,-1,-1,-1,-1,1};
            int[] expected={1,0,0,1,2,3,4,5,5,4};
            for(int n=0;n<directions.length;n++){
                waitForIdleSync();
                int direction=directions[n];
                runOnMainSync(()->{
                    View view=feed.list;
                    long start=SystemClock.uptimeMillis();
                    for(int i=0;i<=8;i++){
                        float x=view.getWidth()*(.5f+direction*(i-4)*.08f);
                        float y=view.getHeight()*(direction==0?.72f-i*.05f:.5f);
                        MotionEvent event=MotionEvent.obtain(start,start+i*25,
                            i==0?MotionEvent.ACTION_DOWN:i==8?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE,x,y,0);
                        view.dispatchTouchEvent(event);event.recycle();
                    }
                });
                if(feed.section!=expected[n]||!feed.page.equals("feed"))throw new AssertionError("swipe "+n);
            }
            waitForIdleSync();
            runOnMainSync(()->{
                feed.pager.finish();
                for(int delta:new int[]{feed.dp(60),feed.dp(150)}){
                    View view=feed.list;
                    long start=SystemClock.uptimeMillis();
                    for(int i=0;i<=5;i++){
                        MotionEvent e=MotionEvent.obtain(start,start+i*30,i==0?MotionEvent.ACTION_DOWN:
                            i==5?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE,100,80+delta*i/5f,0);
                        view.dispatchTouchEvent(e);e.recycle();
                    }
                }
            });
            if(feed.pulls!=1)throw new AssertionError("pull threshold "+feed.pulls);
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void rssPreview() throws Exception {
        org.json.JSONArray catalog=new org.json.JSONArray()
            .put(new JSONObject().put("url","https://existing.example.org/").put("enabled",false))
            .put(new JSONObject().put("url","https://archive.example.org/").put("archived",true));
        RssBatch batch=RssBatch.parse("\uFEFF# test\n科技 https://News.example.org:443/rss?a=1&b=2#first\n"+
            "https://news.example.org/rss?a=1&b=2\nhttps://existing.example.org\nhttps://archive.example.org\n"+
            "http://example.org/rss\nhttps://login@example.org/rss\nhttps://127.0.0.1/rss",catalog);
        if(batch.eligible!=1||batch.rows.size()!=7||!batch.rows.get(0).name.equals("科技")||
           !batch.rows.get(1).skip.equals("本次重复")||!batch.rows.get(2).skip.equals("已停用")||
           !batch.rows.get(3).skip.equals("已归档"))throw new AssertionError("batch filtering");
        String xml="<opml version='2.0'><body><outline text='全部'><outline text='科技'>"+
            "<outline title='甲 &amp; 乙' xmlUrl='https://example.org/one?a=1&amp;b=2'/>"+
            "<outline text='第二条' xmlUrl='https://example.org/two'/></outline></outline></body></opml>";
        batch=RssBatch.parse(xml,catalog);
        if(batch.eligible!=2||!batch.rows.get(0).name.equals("甲 & 乙")||
            !batch.rows.get(0).url.endsWith("a=1&b=2"))throw new AssertionError("OPML");
        batch.rows.get(0).result="已添加";
        RssBatch retry=batch.retry(catalog);
        if(retry.rows.size()!=1||!retry.rows.get(0).folder.equals("科技"))throw new AssertionError("retry");
        for(String invalid:new String[]{"<!DOCTYPE opml>"+xml,"<rss/>","<opml><body>"," #empty"}){
            try{RssBatch.parse(invalid,catalog);throw new AssertionError("invalid input");}
            catch(IllegalArgumentException expected){}
        }
        while(catalog.length()<99)catalog.put(new JSONObject());
        batch=RssBatch.parse(xml,catalog);
        if(!batch.rows.get(0).checked||batch.rows.get(1).checked)throw new AssertionError("capacity");
    }
    private void articleImageCache() throws Exception {
        // 测试进程使用 lab 的 UID。只使用随机子目录和同名偏好，避开实际配对数据。
        java.io.File root=java.nio.file.Files.createTempDirectory(getTargetContext().getCacheDir().toPath(),"image-test").toFile();
        android.content.Context test=new android.content.ContextWrapper(getTargetContext()){
            @Override public android.content.Context getApplicationContext(){return this;}
            @Override public java.io.File getCacheDir(){return root;}
            @Override public android.content.SharedPreferences getSharedPreferences(String name,int mode){
                return super.getSharedPreferences(root.getName(),mode);
            }
        };
        Hub widget=new Hub(test);
        String session="test-session",path="items/fixture/images/1/0";
        widget.prefs.edit().putString("iv",session).apply();
        java.io.File folder=new java.io.File(root,"rss-images");
        try{
            byte[] invalid=new byte[]{1,2,3};
            try{
                ArticlePicture.load(widget,path,session,1600,()->invalid);
                throw new AssertionError("invalid decode");
            }catch(java.io.IOException expected){}
            if(folder.exists()&&folder.list().length!=0)throw new AssertionError("bad bytes persisted");
            java.io.ByteArrayOutputStream png=new java.io.ByteArrayOutputStream();
            android.graphics.Bitmap.createBitmap(18,12,android.graphics.Bitmap.Config.ARGB_8888)
                .compress(android.graphics.Bitmap.CompressFormat.PNG,100,png);
            byte[] bytes=png.toByteArray();
            ArticlePicture.load(widget,path,session,1600,()->bytes);
            java.io.File[] files=folder.listFiles();
            if(files==null||files.length!=1)throw new AssertionError("image cache missing");
            java.nio.file.Files.write(files[0].toPath(),invalid);
            int[] calls={0};
            ArticlePicture.load(widget,path,session,1600,()->{calls[0]++;return bytes;});
            if(calls[0]!=1||ArticlePicture.load(widget,path,session,1600,
                    ()->{throw new AssertionError("cache miss");}).getWidth()!=18)
                throw new AssertionError("corrupt cache not recovered");
            widget.prefs.edit().remove("iv").apply();
            try{
                ArticlePicture.load(widget,path,session,1600,()->{throw new AssertionError("old request");});
                throw new AssertionError("old image after unpair");
            }catch(java.io.IOException expected){}
        }finally{
            getTargetContext().deleteSharedPreferences(root.getName());
            java.io.File[] files=folder.listFiles();
            if(files!=null)for(java.io.File file:files)file.delete();
            folder.delete();root.delete();
        }
    }
    private void groupingAndReading() throws Exception {
        if(!Original.weeklyEdition("https://www.ruanyifeng.com/blog/2026/12/weekly-issue-423.html")
                .equals("https://github.com/ruanyf/weekly/blob/master/docs/issue-423.md")||
            !Original.weeklyEdition("https://www.ruanyifeng.com.example.org/blog/2026/12/weekly-issue-423.html").isEmpty())
            throw new AssertionError("weekly source");
        java.util.ArrayList<JSONObject> rows=new java.util.ArrayList<>();
        for(int i=0;i<8;i++)rows.add(new JSONObject().put("id","n"+i));
        JSONObject spot=new JSONObject().put("id","n4").put("next","n5").put("index",4);
        rows.remove(0);
        if(ReadingPager.position(rows,spot)!=3)throw new AssertionError("column anchor");
        rows.remove(3);
        if(ReadingPager.position(rows,spot)!=3)throw new AssertionError("column next anchor");
        if(ReadingPager.position(rows,new JSONObject().put("index",35))!=5)throw new AssertionError("column bounds");
        String[][] types={{"rss","RSS / Atom"},{"youtube","YouTube 频道"},{"bili_video","B 站视频"},
                {"bili_dynamic","B 站动态"},{"telegram","Telegram 公开频道"},{"x","X 公开账号"}};
        for(String[] type:types)if(!SourceGroups.type(new JSONObject().put("kind",type[0])).equals(type[1]))
            throw new AssertionError("type label");
        if(!SourceGroups.type(new JSONObject().put("category","agent")).equals("Agent 投递"))
            throw new AssertionError("agent label");
        String raw="## 标题\n\n**重点** 和 `inline`\n- 第一项\n- 第二项\n> 引用\n```\n**原样**\n```";
        CharSequence styled=ReadingStyle.format(raw,20);
        if(!styled.toString().equals("标题\n\n重点 和 inline\n\n•  第一项\n•  第二项\n\n引用\n**原样**"))
            throw new AssertionError("article layout");
        android.text.Spanned sp=(android.text.Spanned)styled;
        if(sp.getSpans(0,sp.length(),android.text.style.StyleSpan.class).length!=2)
            throw new AssertionError("emphasis");
        String longLine=new String(new char[30]).replace("\0","这个句子有中文，也有 English。");
        String result=ReadingStyle.format(longLine,20).toString();
        if(!result.contains("\n\n")||!result.replace("\n","").equals(longLine))throw new AssertionError("paragraphs");
        if(!ReadingStyle.preview("## 简报\n**标题**").equals("简报 标题"))throw new AssertionError("summary");
        int count=ReadingPosition.count(raw,raw.indexOf("第一项"));
        int index=ReadingPosition.offset(styled,count);
        if(!styled.toString().startsWith("第一项",index))throw new AssertionError("reading position remap");
        if(ReadingPosition.offset(styled,0)!=0||ReadingPosition.offset(styled,100000)!=styled.length())
            throw new AssertionError("reading position bounds");
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        try{
            if(!getTargetContext().getPackageName().equals("cn.shiye.reader.lab"))throw new AssertionError("debug only");
            if(!XPage.identity(android.net.Uri.parse("https://accounts.google.com/o/oauth2/auth"))
                ||!XPage.identity(android.net.Uri.parse("https://appleid.apple.com/auth/authorize"))
                ||XPage.identity(android.net.Uri.parse("https://accounts.google.com.example.org/"))
                ||XPage.trusted("https://accounts.google.com/")||!XPage.trusted(XPage.HOME))
                throw new AssertionError("X login routing");
            if(publicShare!=null){
                SourceLink link=BiliShare.resolve(publicShare,BiliShare::redirect);
                result.putString("uid",link==null?"missing":link.value);
                finish(Activity.RESULT_OK,result);return;
            }
            rssPreview();
            checkSwipes();
            articleImageCache();
            groupingAndReading();
            checkShelf();
            scrollBriefs();
            linkPreview();
            String bili="https://www.bilibili.com/video/BV1234567890";
            video("video",bili,"tv.danmaku.bili",false);
            video("video","https://www.youtube.com/watch?v=12345678901","com.google.android.youtube",false);
            video("video",bili,"tv.danmaku.bili",true);
            video("article",bili,null,false);
            video("video",SAMPLE,null,false);
            if(videosOnly){
                result.putString("result","PASS shelf cache, right drag, share preview, video targets, return, fallback, article and unknown host");
                finish(Activity.RESULT_OK,result);return;
            }
            check(true);
            check(false);
            navigation();
            checkPosition(0);
            checkPosition(1);
            result.putString("result","PASS missing provider, new window link, back, renderer retry, copy, unread and starred scroll, widget cache and batch");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable error){
            result.putString("failure",error.getClass().getSimpleName()+" "+error.getMessage());
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
