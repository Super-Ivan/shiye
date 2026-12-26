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
        Intent videoIntent,firstIntent;
        String telegramPackage, fallbackUrl;
        int attempts;
        boolean unavailable,webFallback,hotLaunch,hotDenied;
        int hotReads;
        @Override void change(JSONObject item,String key,boolean value){
            if(!hotLaunch){super.change(item,key,value);return;}
            if(!"read".equals(key)||!value)throw new AssertionError("unexpected hot mutation");
            hotReads++;
        }
        @Override void checkSession(){} // 独立样例从不登录
        int pulls;
        int listRequests;
        Done listReply;
        Failed listFailure;
        @Override void refresh(){
            if(getIntent().getBooleanExtra("swipe",false))pulls++;
            else super.refresh();
        }
        @Override void load(boolean more){
            if(!getIntent().getBooleanExtra("swipe",false)){super.load(more);return;}
            pageHint();
        }
        @Override void async(Job job,Done done,Failed fail){
            // 顶栏用例只核对连接页导航，不在未配对的样例中运行网络检查。
            if(getIntent().getBooleanExtra("readingTap",false)&&"connections".equals(page))return;
            if(getIntent().getBooleanExtra("readingTap",false)&&"feed".equals(page)){
                listRequests++;listReply=done;listFailure=fail;return;
            }
            if(sessionDialog!=null&&sessionDialog.isShowing()&&"feed".equals(page)){
                fail.accept(new java.io.IOException());return;
            }
            if("personal".equals(page)||"agent".equals(page)||"connections".equals(page)||"pair".equals(page)||"sources".equals(page)&&getIntent().getBooleanExtra("manage",false)){
                super.async(job,done,fail);return;
            }
            if(!"detail".equals(page))throw new AssertionError("unexpected request");
            try{done.accept(items.get(34));}catch(Exception e){throw new AssertionError(e);}
        }
        @Override public void startActivity(Intent intent){
            if(Intent.ACTION_VIEW.equals(intent.getAction())){
                videoIntent=intent;if(attempts++==0)firstIntent=intent;
                if(hotLaunch){
                    if(!"feed".equals(page)||!"hot".equals(filter()))throw new AssertionError("hot launch left list");
                    if(hotDenied)throw new SecurityException();
                    if(unavailable)throw new android.content.ActivityNotFoundException();
                    return;
                }
                if(!"detail".equals(page))throw new AssertionError("no return page");
                if("tg".equals(intent.getScheme())){
                    if("denied".equals(telegramPackage))throw new SecurityException();
                    if(!intent.getPackage().equals(telegramPackage))throw new android.content.ActivityNotFoundException();
                }
                if(unavailable)throw new android.content.ActivityNotFoundException();
                // 用隔离样例页模拟外部播放器的前后台切换。
                super.startActivity(new Intent(this,Original.class).putExtra("url",SAMPLE));
            }else if(intent.getComponent()!=null&&Original.class.getName().equals(intent.getComponent().getClassName())){
                webFallback=true;fallbackUrl=intent.getStringExtra("url");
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
        if(exitCase==null&&name.equals(Main.class.getName()))return new SampleFeed();
        return super.newActivity(loader,name,intent);
    }
    private boolean weibo;
    private boolean videosOnly;
    private String exitCase;
    private boolean preview;
    private boolean telegramLayout;
    private boolean readingTap;
    private String unreadCase;
    private boolean publicArchives;
    private String routeCert,publicOrigin,expectedLan,probeUser;
    private boolean inspectPublic;
    private boolean routeProbe;
    private boolean accounts,mixedDelivery;
    private boolean register,manage;
    private String invite;
    private String sample;
    private String probeResult="";
    private String publicShare;
    @Override public void onCreate(Bundle args){
        exitCase=args==null?null:args.getString("exitCase");
        videosOnly=args!=null&&"1".equals(args.getString("videos"));
        preview=args!=null&&"1".equals(args.getString("preview"));
        telegramLayout=args!=null&&"1".equals(args.getString("telegramLayout"));
        weibo=args!=null&&"1".equals(args.getString("weibo"));
        readingTap=args!=null&&"1".equals(args.getString("readingTap"));
        unreadCase=args==null?null:args.getString("unreadCase");
        publicArchives=args!=null&&"1".equals(args.getString("publicArchives"));
        routeCert=args==null?null:args.getString("routeCert");
        routeProbe=args!=null&&"1".equals(args.getString("routeProbe"));
        accounts=args!=null&&"1".equals(args.getString("accounts"));
        publicOrigin=args==null?"":args.getString("publicOrigin","");
        expectedLan=args==null?"":args.getString("expectedLan","");
        probeUser=args==null?"alice":args.getString("probeUser","alice");
        inspectPublic=args!=null&&"1".equals(args.getString("inspectPublic"));
        mixedDelivery=args!=null&&"1".equals(args.getString("mixedDelivery"));
        register=args!=null&&"1".equals(args.getString("register"));
        manage=register&&"1".equals(args.getString("manage"));
        invite=register?args.getString("invite",""):"";
        sample=register||accounts||!publicOrigin.isEmpty()?args.getString("sample"):null;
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
                StringBuilder trace=new StringBuilder(error.getClass().getSimpleName());
            for(StackTraceElement frame:error.getStackTrace())if(frame.getClassName().startsWith("cn.shiye.reader"))
                trace.append(" ").append(frame.getMethodName()).append(":").append(frame.getLineNumber());
            result.putString("failure",trace.toString());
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
    private void widgetPreview() throws Exception {
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        String[][] stories={{"科技爱好者周刊","在城市里寻找一条安静的散步路线"},
            {"Tw93","今年让我惊喜的十二件小物"},
            {"张鑫旭","让网页里的图片加载得更自然"},
            {"潮流周刊","周末来信：一座海边的小书店"},{"测试频道","午后随笔"}};
        org.json.JSONArray items=new org.json.JSONArray();
        for(int i=0;i<stories.length;i++)items.put(new JSONObject().put("id","demo"+i)
            .put("source_name",stories[i][0]).put("title",stories[i][1]).put("published",1797465600-i*100000));
        JSONObject data=new JSONObject().put("items",items).put("fetched",1797465600000L).put("updated",1797465600);
        try{
            View[] widget=new View[1];
            runOnMainSync(()->{
                android.appwidget.AppWidgetHostView host=new android.appwidget.AppWidgetHostView(feed);
                widget[0]=Shelf.views(feed,42,"picks",true,data,false,false).apply(feed,host);
                host.addView(widget[0]);
                feed.setContentView(host,new ViewGroup.LayoutParams(feed.dp(338),feed.dp(346)));
            });
            waitForIdleSync();
            runOnMainSync(()->{
                View v=widget[0];
                int inset=feed.dp(12);
                android.graphics.Bitmap bmp=android.graphics.Bitmap.createBitmap(v.getWidth()+2*inset,v.getHeight()+2*inset,android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas canvas=new android.graphics.Canvas(bmp);
                canvas.drawColor(0xff202d34);canvas.translate(inset,inset);v.draw(canvas);
                try(java.io.FileOutputStream file=feed.openFileOutput("widget-preview.png",0)){
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,file);
                }catch(java.io.IOException e){throw new AssertionError(e);}
            });
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private String checkPublicArchives() throws Exception{
        StringBuilder result=new StringBuilder();
        for(PublicArchive.Site site:PublicArchive.Site.values()){
            try{
                String url=site.catalog(site==PublicArchive.Site.ZHANG?2:1);
                java.util.List<JSONObject> data=PublicArchive.parse(site,PublicArchive.fetch(url));
                JSONObject post=data.get(0);
                String md=switch(site){
                    case TW -> post.getString("contentMarkdown");
                    case ZHANG -> PublicArchive.wordpress(post.getString("html"));
                    case TIDE -> new JSONObject(PublicArchive.fetch(site.home+"api/posts/"+post.getInt("issue")+".json")).getString("contentMarkdown");
                };
                JSONObject sample=WeeklyArchive.article(md,post.getString("url"),post.getString("title"));
                if(sample.getString("body").length()<50)throw new AssertionError("empty "+site);
                result.append(site).append("=").append(data.size()).append(" ");
            }catch(Exception e){throw new AssertionError(site+" "+e.getClass().getSimpleName());}
        }
        JSONObject issue=WeeklyArchive.article(422,WeeklyIndex.download(422));
        org.json.JSONArray parts=issue.getJSONObject("layout").getJSONArray("parts");
        for(int i=0;i<parts.length();i++){
            JSONObject part=parts.getJSONObject(i);
            if(!part.has("src"))continue;
            byte[] bytes=WeeklyIndex.image(part.getString("src"));
            android.graphics.Bitmap b=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.length);
            if(b==null)throw new AssertionError("decode");
            return result.append("weekly 422 image ").append(b.getWidth()).append("x").append(b.getHeight()).toString();
        }
        throw new AssertionError("no image");
    }
    private void pairedRoutes() throws Exception {
        String name="test-"+java.util.UUID.randomUUID();
        android.content.Context isolated=new android.content.ContextWrapper(getTargetContext()){
            @Override public android.content.Context getApplicationContext(){return this;}
            @Override public android.content.SharedPreferences getSharedPreferences(String ignored,int mode){
                return super.getSharedPreferences(name,mode);
            }
        };
        Hub h=new Hub(isolated);
        try{
            if(accounts&&mixedDelivery){
                if(!"cn.shiye.reader.lab".equals(getTargetContext().getPackageName())||routeCert==null)
                    throw new AssertionError("lab required");
                h.finishPair(h.prepareLogin("https://127.0.0.1:19243","reader_fixture",sample,routeCert,h.generation()));
                h.disableRoutes();
                SampleFeed demo=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                        .putExtra("swipe",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                Hub original=demo.hub;
                try{
                    runOnMainSync(()->demo.hub=h);
                    GrantUiCheck.mixed(this,demo,h);
                    probeResult+="; mixed deliveries";
                }finally{runOnMainSync(()->{demo.hub=original;demo.finish();});waitForIdleSync();}
                return;
            }
            if(register){
                if(sample==null||sample.length()<16||publicOrigin.isEmpty()&&routeCert==null)
                    throw new AssertionError("missing registration fixture");
                checkRegistration(h);
                if(publicOrigin.isEmpty()){
                    if(!probeUser.equals(h.get("session").getString("account")))
                        throw new AssertionError("registration session");
                    return;
                }
            }
            if(!publicOrigin.isEmpty()){
                if(sample==null||sample.length()<16)throw new AssertionError("missing temporary account");
                if(!register)h.finishPair(h.prepareLogin(publicOrigin,probeUser,sample,routeCert==null?"":routeCert,h.generation()));
                Hub reopened=new Hub(isolated);
                String[] addresses=reopened.addresses();
                int route=java.util.Arrays.asList(addresses).indexOf(Hub.enteredOrigin(publicOrigin));
                if(!probeUser.equals(reopened.account())||!reopened.routesEnabled()||route<1||
                        !reopened.server().equals(addresses[0])||reopened.server().equals(publicOrigin)||
                        !expectedLan.isEmpty()&&!reopened.server().equals(Hub.enteredOrigin(expectedLan))||
                        reopened.prefs.getAll().toString().contains(sample))
                    throw new AssertionError("public route persistence");
                int connected=reopened.prefs.getInt("loginRoute",-1);
                if(connected!=route&&!(route==RoutePolicy.DIRECT&&connected==RoutePolicy.BACKUP))
                    throw new AssertionError("unexpected route");
                if(inspectPublic&&!probeUser.equals(reopened.inspectRoute(connected,true).getString("account")))
                    throw new AssertionError("public session");
                if(inspectPublic&&probeUser.matches("qa[0-9a-f]{16}")){
                    long started=android.os.SystemClock.elapsedRealtime();
                    JSONObject row=reopened.get("items?filter=following").getJSONArray("items").getJSONObject(0);
                    long lap=android.os.SystemClock.elapsedRealtime();
                    JSONObject article=reopened.get("items/"+row.getString("id"));
                    long end=android.os.SystemClock.elapsedRealtime();
                    JSONObject diary=reopened.get("reports/"+article.getJSONArray("reports").getJSONObject(0).getString("id"));
                    if(!"QA markdown".equals(diary.optString("markdown")))throw new AssertionError("report roundtrip");
                    probeResult+=" coldMs="+(lap-started)+" warmMs="+(end-lap);
                }
                probeResult+=" line="+connected;
                return;
            }
            h.pair("https://127.0.0.1:19243","12345678",routeCert);
            h.syncRoutes();
            String iv=h.prefs.getString("routeIv","");
            if(iv.isEmpty()||!h.routesEnabled()||h.remoteActive())throw new AssertionError("profile");
            if(h.prefs.getAll().toString().contains("example.org"))throw new AssertionError("plaintext");
            h.syncRoutes();
            if(!iv.equals(h.prefs.getString("routeIv","")))throw new AssertionError("repeated grant");
            String previous=h.generation();
            if(!routeProbe){
                h.prefs.edit().putString("article.marker","kept").apply();
                if(h.addresses().length!=3||h.inspectRoute(RoutePolicy.LAN,true).getInt("line")!=0||
                        h.preference()!=RoutePolicy.LAN)throw new AssertionError("manual route");
                h.clearRoutes();
                if(h.preference()!=RoutePolicy.LAN)throw new AssertionError("local preference");
                h.inspectRoute(Hub.AUTO,true);
                if(h.preference()!=Hub.AUTO)throw new AssertionError("auto");
                try{h.preparePair(h.server(),"00000000",routeCert,previous);throw new AssertionError("wrong code");}
                catch(Hub.Problem denied){if(denied.status!=401)throw denied;}
                if(!previous.equals(h.generation())||!h.prefs.contains("article.marker"))throw new AssertionError("lost pairing");
            }
            if(h.get("items?filter=following").getJSONArray("items").length()!=1)throw new AssertionError("LAN");
            if(routeProbe){
                // 独立模拟器撤掉虚构内网端口，实际请求由手机选路。只在合成库中写入状态。
                try(java.net.Socket trigger=new java.net.Socket("127.0.0.1",19247)){
                    trigger.setSoTimeout(6000);
                    if(trigger.getInputStream().read()!=1)throw new AssertionError("fixture offline");
                }
                JSONObject list=h.get("items?filter=following");
                if(!Hub.remoteResult(list)||list.getJSONArray("items").length()!=1)throw new AssertionError("route");
                JSONObject row=list.getJSONArray("items").getJSONObject(0);
                if(!"Fixture-2".equals(row.getString("title")))throw new AssertionError("fixture");
                String item="items/"+row.getString("id");
                h.call(item+"/state","PATCH",new JSONObject().put("read",false));
                if(h.get(item).getBoolean("read"))throw new AssertionError("state");
                probeResult=" "+h.routeLabel();
                try(java.net.Socket trigger=new java.net.Socket("127.0.0.1",19247)){
                    trigger.setSoTimeout(6000);
                    if(trigger.getInputStream().read()!=1)throw new AssertionError("fixture online");
                }
                android.os.SystemClock.sleep(25500);
                if(Hub.remoteResult(h.get("session"))||!h.paired())throw new AssertionError("return LAN");
                probeResult+=" -> LAN";
            }
            h.disableRoutes();
            h.syncRoutes();
            if(h.routesEnabled()||!h.paired())throw new AssertionError("local disable");
            h.enableRoutes();h.syncRoutes();
            if(!h.routesEnabled())throw new AssertionError("resume");
            h.syncRoutes();
            if(h.routesEnabled()||!h.paired())throw new AssertionError("revoke");
            if(!routeProbe){
                try{h.inspectRoute(RoutePolicy.BACKUP,true);throw new AssertionError("unapproved route");}
                catch(Hub.Problem denied){if(h.preference()!=Hub.AUTO)throw new AssertionError("wrong preference");}
                h.syncRoutes();
                if(!h.routesEnabled()||h.prefs.getInt("routeCount",0)<1)throw new AssertionError("authorize");
                if(!h.prefs.getBoolean("followAll",false))throw new AssertionError("follow");
                checkConnectionPage(h);
                checkGroupSwitch(h);
                JSONObject pending=h.preparePair(Hub.enteredOrigin("127.0.0.1:19243"),"87654321",routeCert,previous);
                if(!previous.equals(h.generation())||!h.prefs.contains("article.marker"))throw new AssertionError("early switch");
                h.finishPair(pending);
                if(!h.paired()||previous.equals(h.generation())||h.prefs.contains("article.marker")||h.routesEnabled())
                    throw new AssertionError("isolation");
                try{h.finishPair(pending);throw new AssertionError("stale switch");}catch(java.io.IOException expected){}
                if(h.get("items?filter=following").getJSONArray("items").length()!=1)throw new AssertionError("new session");
                if(accounts)checkAccounts(h);
            }
        }finally{getTargetContext().deleteSharedPreferences(name);}
    }
    private static android.widget.EditText field(View view,String hint){
        if(view instanceof android.widget.EditText input&&hint.contentEquals(input.getHint()))return input;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            android.widget.EditText input=field(group.getChildAt(i),hint);
            if(input!=null)return input;
        }
        return null;
    }
    private void checkRegistration(Hub h) throws Exception {
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .putExtra("swipe",true).putExtra("manage",manage).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Hub original=feed.hub;
        String target=publicOrigin.isEmpty()?"https://127.0.0.1:19243":publicOrigin;
        try{
            runOnMainSync(()->{
                feed.hub=h;feed.pair();
                feed.setProfile(target,routeCert==null?"":routeCert);
                feed.loginRemember.setChecked(false);
                find(feed.screen,"注册账号").performClick();
                if(feed.loginRemember.isChecked()||!target.contentEquals(feed.serverAddress.getText()))
                    throw new AssertionError("lost registration settings");
                field(feed.screen,"账号").setText(probeUser);
                field(feed.screen,"密码").setText(sample);
                field(feed.screen,"确认密码").setText(sample);
                field(feed.screen,"邀请码").setText(invite);
                find(feed.screen,"注册并登录").performClick();
            });
            Hub.IO.submit(()->{}).get(40,java.util.concurrent.TimeUnit.SECONDS);
            waitForIdleSync();
            runOnMainSync(()->{
                if(!"feed".equals(feed.page)||!h.paired()||!probeUser.equals(h.account())||h.remember())
                    throw new AssertionError("registration did not activate account");
            });
            String prefs=h.prefs.getAll().toString();
            if(prefs.contains(sample)||!invite.isEmpty()&&prefs.contains(invite))
                throw new AssertionError("registration secret stored");
            if(manage){
                checkManagement(feed,h);
                PersonalCheck.check(this,feed,h,sample);
                GrantUiCheck.check(this,feed,h,sample);
                probeResult+="; personal data and grant";
            }
        }finally{runOnMainSync(()->{feed.hub=original;feed.finish();});waitForIdleSync();}
    }
    // 仅在本次新注册的空账号测试，不访问外部订阅。
    private void checkManagement(SampleFeed feed,Hub h) throws Exception {
        boolean remote=!publicOrigin.isEmpty();
        int line=remote?h.prefs.getInt("loginRoute",-1):RoutePolicy.LAN;
        if(remote&&line<RoutePolicy.DIRECT)throw new AssertionError("expected remote registration");
        // 登录回调在主线程排入首次线路同步，等它完成再检查线路。
        Hub.IO.submit(()->{}).get(40,java.util.concurrent.TimeUnit.SECONDS);
        JSONObject info=h.inspectRoute(line,true);
        String usage=ConnectionPage.describeQuota(info.optJSONObject("quota"));
        if(!usage.contains("4 个订阅")||!usage.contains("0 篇文章"))
            throw new AssertionError("registration quota");
        JSONObject catalog=h.get("sources");
        if(Hub.remoteResult(catalog)!=remote||remote&&!catalog.optBoolean("manage")||
                catalog.getJSONArray("sources").length()!=4||catalog.getJSONArray("groups").length()!=0)
            throw new AssertionError("expected four starter boards");
        java.util.Set<String> boards=new java.util.HashSet<>();
        for(int i=0;i<4;i++){
            JSONObject row=catalog.getJSONArray("sources").getJSONObject(i);
            if(!row.getString("category").equals("hot")||!row.getBoolean("enabled"))
                throw new AssertionError("unexpected initial source");
            boards.add(row.getString("name"));
        }
        if(!boards.containsAll(java.util.Arrays.asList("微博热搜","知乎热榜","百度热搜","B 站综合热门")))
            throw new AssertionError("default board names");
        runOnMainSync(()->find(feed.screen,"点此查看或添加订阅源").performClick());
        Hub.IO.submit(()->{}).get(40,java.util.concurrent.TimeUnit.SECONDS);
        waitForIdleSync();
        runOnMainSync(()->{
            if(!find(feed.screen,"＋ 添加订阅").isShown()||!find(feed.screen,"批量导入").isShown()||
                    find(feed.screen,"新建分组")!=null)throw new AssertionError("subscription tools");
            find(feed.screen,"我的分组").performClick();
            if(!find(feed.screen,"新建分组").isShown())throw new AssertionError("group action");
            find(feed.screen,"按来源").performClick();
            ((View)find(feed.screen,"批量导入").getParent()).performClick();
            android.widget.ListView menu=feed.sessionDialog.getListView();
            if(menu.getCount()!=3||!"用分享码导入".equals(menu.getItemAtPosition(0))||
                    !"选择 OPML 文件".equals(menu.getItemAtPosition(1))||
                    !"批量粘贴 RSS".equals(menu.getItemAtPosition(2)))throw new AssertionError("import menu");
            feed.sessionDialog.dismiss();
        });
        String name="fixture_group";
        for(String action:new String[]{"create","delete"}){
            boolean create="create".equals(action);
            JSONObject body=new JSONObject().put("version",catalog.getString("group_version")).put("action",action)
                    .put("before",create?"":name).put("after",create?name:"");
            if(create)body.put("members",new org.json.JSONArray());
            JSONObject edited=h.call("source-groups/edit","POST",body);
            catalog=h.get("sources");
            if(remote!=Hub.remoteResult(edited)||remote!=Hub.remoteResult(catalog)||
                    catalog.getJSONObject("group_ids").has(name)!=create)
                throw new AssertionError("personal group "+action);
            if(remote&&(h.prefs.contains("sourceIndex")||h.prefs.getAll().toString().contains(name)))
                throw new AssertionError("remote catalog stored");
        }
        probeResult+="; starter boards, personal group create and delete";
    }
    private int readCalls,firstCalls;
    private JSONObject encryptedRead(String credential,String path,JSONObject body,PublicLogin.Transport transport) throws Exception {
        String method=body==null?"GET":"PATCH";
        if(!RoutePolicy.accountRoute(path,method))throw new AssertionError("unrecognized account read");
        JSONObject request=new JSONObject().put("method",method).put("path","account/"+path)
                .put("credential",credential).put("body",body==null?new JSONObject():body);
        RoutePolicy.Attempt attempt=new RoutePolicy.Attempt(RoutePolicy.DIRECT);
        int[] trips={0};
        JSONObject response=body==null?PublicLogin.read("https://read.example.org:19093",request,routeCert,
                packet->{trips[0]++;return transport.send(packet);},attempt,22L,"fixture"):
                PublicLogin.remote("https://read.example.org:19093",request,routeCert,transport,attempt);
        if(body==null){
            if(readCalls++==0)firstCalls=trips[0];
            else if(trips[0]!=1)throw new AssertionError("expected one warm exchange");
        }
        if(!attempt.sent)throw new AssertionError("missing authenticated exchange");
        return response;
    }
    private String checkAccountReading(String credential,PublicLogin.Transport transport) throws Exception {
        JSONObject catalog=encryptedRead(credential,"sources",null,transport);
        if(!catalog.getBoolean("account_read")||!catalog.getBoolean("manage")||
                catalog.getJSONArray("sources").length()!=6||
                !catalog.getJSONObject("group_ids").has("PrivateFixture")||
                !catalog.getJSONArray("read_only_groups").toString().contains("PrivateFixture"))
            throw new AssertionError("incomplete account catalog");
        boolean privateRow=false;
        for(int i=0;i<catalog.getJSONArray("sources").length();i++){
            JSONObject row=catalog.getJSONArray("sources").getJSONObject(i);
            if("AgentFixture".equals(row.optString("name")))
                privateRow=row.getBoolean("read_only")&&!row.has("url");
        }
        if(!privateRow)throw new AssertionError("missing read-only source");
        String id=encryptedRead(credential,"items?filter=all&q=DailyFixture",null,transport)
                .getJSONArray("items").getJSONObject(0).getString("id");
        JSONObject group=encryptedRead(credential,"items?filter=all&group=PrivateFixture",null,transport);
        if(!id.equals(group.getJSONArray("items").getJSONObject(0).getString("id")))
            throw new AssertionError("agent group");
        JSONObject article=encryptedRead(credential,"items/"+id,null,transport);
        if(!"BodyFixture".equals(article.getString("body"))||article.has("native_id"))
            throw new AssertionError("agent body");
        String key=article.getJSONArray("reports").getJSONObject(0).getString("id");
        JSONObject report=encryptedRead(credential,"reports/"+key,null,transport);
        if(!"MarkdownFixture".equals(report.getString("markdown"))||
                !"ReportFixture".equals(report.getString("title"))||
                !id.equals(report.getJSONArray("items").getJSONObject(0).getString("id")))
            throw new AssertionError("report");
        encryptedRead(credential,"items/"+id+"/state",new JSONObject().put("starred",true).put("read",true),transport);
        JSONObject star=encryptedRead(credential,"items?filter=starred",null,transport)
                .getJSONArray("items").getJSONObject(0);
        if(!id.equals(star.getString("id"))||!star.getBoolean("read")||!star.getBoolean("starred"))
            throw new AssertionError("agent status");
        JSONObject widget=encryptedRead(credential,"widget/highlights?mode=picks",null,transport);
        if(widget.getInt("widget_policy")!=2||!widget.getJSONArray("items").toString().contains("DailyFixture"))
            throw new AssertionError("new delivery not eligible for widget");
        if(catalog.optString("account_group_version").isEmpty())throw new AssertionError("missing group capability");
        String rss=encryptedRead(credential,"items?filter=all&q=Sample",null,transport)
                .getJSONArray("items").getJSONObject(0).getString("id");
        JSONObject large=encryptedRead(credential,"items/"+rss,null,transport);
        if(!Pictures.has(large)||!Pictures.coverPath(large).endsWith("/9999")||large.has("image"))
            throw new AssertionError("cover identity");
        if(Pictures.has(new JSONObject().put("cover",false).put("image","https://example.org/p.jpg")))
            throw new AssertionError("suppressed cover");
        if(!"标题 \"引号\"".equals(Main.titleOf(new JSONObject().put("title","标题 &quot;引号&quot;"))))
            throw new AssertionError("title entities");
        probeResult+="; cold="+firstCalls+", warm=1 x"+(readCalls-1);
        if(large.getString("body").length()<130000||!large.has("layout"))throw new AssertionError("large article");
        return id;
    }
    private void checkAccounts(Hub h) throws Exception {
        // 与会被保存的测试证书完全独立，仅来自本次临时服务器。
        final String secret=sample;
        if(secret==null||secret.length()<16||routeCert.contains(secret))throw new AssertionError("invalid test data");
        checkSavedServers(h);
        String privateId="g-11111111111111111111111111111111";
        JSONObject layout=new JSONObject().put("order",new org.json.JSONArray().put(privateId))
                .put("names",new JSONObject().put(privateId,"PrivateTitle"))
                .put("aliases",new JSONObject().put(privateId,"PrivateAlias"));
        h.save(ReadingSections.PREF,layout);
        String localNames=h.prefs.getString("groupNames",null);
        h.prefs.edit().remove("groupNames").apply();
        ReadingSections model=new ReadingSections(h);
        h.prefs.edit().putString("groupNames",localNames).apply();
        model.revealNames(false);
        if(!"我的分组".equals(model.label(privateId)))throw new AssertionError("private alias before authorization");
        model.revealNames(true);
        if(!"PrivateAlias".equals(model.label(privateId)))throw new AssertionError("authorized alias");
        model.revealNames(false);
        if(!"我的分组".equals(model.label(privateId))||!h.cached(ReadingSections.PREF).toString().equals(layout.toString()))
            throw new AssertionError("denied group layout");
        SectionNamesCheck.verify(model,privateId);
        String[] modes={"picks","latest",privateId};
        JSONObject snapshot=new JSONObject().put("items",new org.json.JSONArray().put(new JSONObject().put("title","private")));
        for(String mode:modes)h.save("shelf."+mode,snapshot);
        long epoch=Shelf.privacyEpoch;
        Shelf.hidePrivate(h,"other-session");
        if(epoch!=Shelf.privacyEpoch||!h.prefs.contains("shelf.picks"))throw new AssertionError("stale widget revoke");
        Shelf.hidePrivate(h,h.generation());
        if(epoch==Shelf.privacyEpoch)throw new AssertionError("stale widget service");
        for(String mode:modes)if(h.prefs.contains("shelf."+mode)||h.prefs.contains("shelf."+mode+".at"))
            throw new AssertionError("private widget cache");
        h.prefs.edit().remove(ReadingSections.PREF).remove(ReadingSections.PREF+".at").apply();
        String scope=h.generation();
        for(int status:new int[]{401,403,410}){
            JSONObject cached=new JSONObject().put("items",new org.json.JSONArray().put(
                    new JSONObject().put("private_agent",true).put("title","private-fixture")));
            h.save("shelf.picks",cached);
            Shelf.discardIfDenied(h,"picks",scope,new java.net.SocketTimeoutException());
            Shelf.discardIfDenied(h,"picks","other-session",new Hub.Problem(status,"denied",true));
            if(!h.prefs.contains("shelf.picks"))throw new AssertionError("offline snapshot lost");
            Shelf.discardIfDenied(h,"picks",scope,new Hub.Problem(status,"denied",true));
            if(h.prefs.contains("shelf.picks")||h.prefs.contains("shelf.picks.at"))
                throw new AssertionError("denied widget retained private titles");
        }
        JSONObject login=new JSONObject().put("username","alice").put("password",secret);
        JSONObject remote=PublicLogin.remote("https://read.example.org:19093",login,routeCert,packet->{
            if(packet.toString().contains(secret))throw new AssertionError("plaintext credential");
            return PublicLogin.fetch(h.server(),"connect",packet,h.factory(routeCert));
        });
        if(!"alice".equals(remote.getString("account"))||!remote.getJSONObject("routes").getBoolean("enabled"))
            throw new AssertionError("remote TLS login");
        boolean managed=remote.getJSONObject("routes").optBoolean("manage");
        boolean complete=remote.getJSONObject("routes").optBoolean("account_read");
        String reportItem="";
        if(managed){
            String credential=remote.getJSONObject("routes").getString("direct_token");
            PublicLogin.Transport transport=packet->{
                if(packet.toString().contains(credential)||packet.toString().contains("DailyFixture"))
                    throw new AssertionError("plaintext request");
                return PublicLogin.fetch(h.server(),"connect",packet,h.factory(routeCert));
            };
            for(String method:new String[]{"POST","GET"}){
                JSONObject payload=new JSONObject();
                if(method.equals("POST"))payload.put("name","Fixture").put("url","https://example.org/feed");
                JSONObject req=new JSONObject().put("method",method).put("path","sources")
                        .put("credential",credential).put("body",payload);
                RoutePolicy.Attempt attempt=new RoutePolicy.Attempt(RoutePolicy.DIRECT);
                JSONObject result=PublicLogin.remote("https://read.example.org:19093",req,routeCert,transport,attempt);
                if(!attempt.sent||method.equals("GET")&&(!result.getBoolean("manage")||
                        result.getJSONArray("sources").length()!=1))throw new AssertionError("remote management");
            }
            probeResult+="; encrypted source add and list";
            if(complete){
                reportItem=checkAccountReading(credential,transport);
                probeResult+="; account report and state, large body";
            }
            JSONObject exit=new JSONObject().put("method","DELETE").put("path","session")
                    .put("body",new JSONObject()).put("credential",credential);
            String endpoint="https://read.example.org:19093";
            JSONObject receipt=PublicLogin.remote(endpoint,exit,routeCert,transport,new RoutePolicy.Attempt(RoutePolicy.DIRECT));
            if(!receipt.getBoolean("ok"))throw new AssertionError("missing logout receipt");
            try{
                PublicLogin.remote(endpoint,exit,routeCert,transport,new RoutePolicy.Attempt(RoutePolicy.DIRECT));
                throw new AssertionError("revoked credential accepted");
            }catch(Hub.Problem denied){if(denied.status!=401)throw denied;}
            probeResult+="; revoke own device";
        }
        String primary=h.account();
        if(!"admin".equals(primary)&&!"reader_fixture".equals(primary))throw new AssertionError("pair account");
        if("reader_fixture".equals(primary)){
            String prior=h.generation();
            h.prefs.edit().putString("account","admin").remove("deviceId").putString("article.marker","kept").apply();
            h.inspectRoute(Hub.AUTO,false);
            if(!prior.equals(h.generation())||!primary.equals(h.account())||!h.prefs.contains("article.marker"))
                throw new AssertionError("legacy paired account upgrade");
        }
        h.disableRoutes(); // 与既有远程授权次数验收隔离。
        h.finishPair(h.prepareLogin(h.server(),"alice",secret,routeCert,h.generation()));
        if(!"alice".equals(h.account())||!"alice".equals(h.get("session").getString("account"))||
                h.get("items?filter=following").getJSONArray("items").length()!=(complete?2:managed?1:0))throw new AssertionError("alice session");
        if(complete){
            JSONObject same=h.get("items/"+reportItem);
            if(!same.getBoolean("read")||!same.getBoolean("starred")||!"DailyFixture".equals(same.getString("title")))
                throw new AssertionError("LAN and public state differ");
        }
        String previous=h.generation();
        ReadingSections first=new ReadingSections(h);
        first.visible.clear();
        first.visible.add("hot");
        first.aliases.put("hot","AliceForgotten");
        first.save(h);
        String[] keys={"article.marker","items?filter=following","shelf.picks","position.marker","columnSpot.following","groupNames","mode.1"};
        for(String key:keys)h.prefs.edit().putString(key,"alice-fixture").apply();
        Intent oldClick=new Intent().setData(Shelf.widgetUri(h.ctx,"open","1")).putExtra("item","marker")
                .putExtra("rowSession",h.sessionTag());
        if(!"marker".equals(Shelf.clickedItem(h,oldClick)))throw new AssertionError("current click");
        try{h.prepareLogin(h.server(),"bob","wrong-password",routeCert,previous);throw new AssertionError("wrong login");}
        catch(Hub.Problem denied){if(denied.status!=401)throw denied;}
        if(!previous.equals(h.generation())||!h.prefs.contains(keys[0])||!"alice".equals(h.get("session").getString("account")))
            throw new AssertionError("wrong password replaced session");
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .putExtra("swipe",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Hub original=feed.hub;
        try{
            runOnMainSync(()->{
                feed.hub=h;feed.connections();
                if(find(feed.screen,"alice")==null)throw new AssertionError("account display");
                find(feed.screen,"切换账号").performClick();
                if(!feed.importedCertificate.equals(routeCert)||!feed.serverAddress.isEnabled())
                    throw new AssertionError("login binding");
                find(feed.screen,"注册账号").performClick();
                field(feed.screen,"账号").setText("canceled_fixture");
                field(feed.screen,"密码").setText(secret);
                field(feed.screen,"确认密码").setText(secret);
                find(feed.screen,"注册并切换").performClick();
                feed.sessionDialog.cancel();
                feed.onBackPressed();
                if(!feed.importedCertificate.equals(routeCert)||field(feed.screen,"密码").length()!=0)
                    throw new AssertionError("cancel registration");
                feed.onBackPressed();
                if(!previous.equals(h.generation())||!h.prefs.contains(keys[0]))throw new AssertionError("cancel login");
                feed.query="alice search";feed.searching=true;feed.sourceName="alice source";
                find(feed.screen,"切换账号").performClick();
                field(feed.screen,"账号").setText("bob");
                android.widget.EditText password=field(feed.screen,"密码");
                if(password.isSaveEnabled()||password.getImportantForAutofill()!=View.IMPORTANT_FOR_AUTOFILL_NO)
                    throw new AssertionError("password retention");
                password.setText(secret);
                find(feed.screen,"登录并切换").performClick();
                feed.sessionDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
            });
            waitForIdleSync();
            Hub.IO.submit(()->{}).get(20,java.util.concurrent.TimeUnit.SECONDS);
            waitForIdleSync();
            runOnMainSync(()->{
                if(!"feed".equals(feed.page)||feed.searching||!feed.query.isEmpty()||!feed.sourceName.isEmpty()||
                        !feed.items.isEmpty()||!feed.selected.isEmpty())throw new AssertionError("old page");
            });
        }finally{runOnMainSync(()->{feed.hub=original;feed.finish();});waitForIdleSync();}
        if(previous.equals(h.generation())||!"bob".equals(h.account())||!"bob".equals(h.get("session").getString("account"))||
                h.get("items?filter=following").getJSONArray("items").length()!=0)throw new AssertionError("bob session");
        if(Shelf.clickedItem(h,oldClick)!=null||Shelf.clickedItem(h,oldClick.setData(Shelf.widgetUri(h.ctx,"open","1")))!=null||
                Shelf.clickedItem(h,new Intent().putExtra("item","legacy"))!=null)throw new AssertionError("stale widget click");
        Shelf.sources(h,previous,new JSONObject().put("sources",new org.json.JSONArray()));
        try{h.call("session","GET",null,previous);throw new AssertionError("stale background task");}
        catch(java.io.IOException expected){}
        for(String key:keys)if(h.prefs.contains(key))throw new AssertionError("stale cache "+key);
        if(h.prefs.getAll().toString().contains(secret))throw new AssertionError("password stored");
        String bob=h.generation();
        if(h.prefs.getString("savedAccounts","").contains("alice")||h.prefs.getAll().toString().contains("AliceForgotten"))
            throw new AssertionError("plaintext profile or layout");
        JSONObject catalog=editSectionGroup(h,h.get("sources"),"","BobGroup");
        catalog=editSectionGroup(h,catalog,"","ReplaceMe");
        JSONObject ids=catalog.getJSONObject("group_ids");
        String keep="g-"+ids.getString("BobGroup"),drop="g-"+ids.getString("ReplaceMe");
        ReadingSections sections=new ReadingSections(h);
        if(sections.aliases.containsValue("AliceForgotten"))throw new AssertionError("alice layout in bob");
        sections.setGroups(ids);
        sections.visible.clear();
        sections.visible.addAll(java.util.Arrays.asList("all",keep,drop,"unread"));
        sections.aliases.put(keep,"BobAlias");
        sections.aliases.put(drop,"OldAlias");
        sections.save(h);
        catalog=editSectionGroup(h,catalog,"ReplaceMe","");
        catalog=editSectionGroup(h,catalog,"","ReplaceMe");
        if(drop.equals("g-"+catalog.getJSONObject("group_ids").getString("ReplaceMe")))
            throw new AssertionError("recreated group reused id");
        // 不再拉目录，留到切回账号后用新名称验证恢复。
        h.call("source-groups/edit","POST",new JSONObject().put("version",catalog.getString("group_version"))
                .put("action","save").put("before","BobGroup").put("after","BobRenamed")
                .put("members",new org.json.JSONArray()));
        String savedAlice=savedId(h,"alice");
        JSONObject pending=h.prepareSaved(savedAlice,bob);
        if(!bob.equals(h.generation()))throw new AssertionError("early quick switch");
        h.saved.remove(savedAlice,null);
        try{h.finishPair(pending);throw new AssertionError("forgotten profile reused");}
        catch(java.io.IOException expected){}
        if(!bob.equals(h.generation()))throw new AssertionError("forget changed current");
        h.finishPair(h.prepareLogin(h.server(),"alice",secret,routeCert,h.generation()));
        h.get("sources");
        ReadingSections second=new ReadingSections(h);
        if(h.prefs.getAll().toString().contains("BobAlias")||second.visible.contains(keep)||
                second.aliases.containsValue("AliceForgotten"))throw new AssertionError("forgotten or foreign layout");
        second.visible.clear();
        second.visible.addAll(java.util.Arrays.asList("unread","following"));
        second.aliases.put("unread","AliceAlias");
        second.save(h);
        h.finishPair(h.prepareSaved(savedId(h,"bob"),h.generation()));
        if(!"bob".equals(h.account())||bob.equals(h.generation()))throw new AssertionError("quick switch generation");
        JSONObject currentIds=h.get("sources").getJSONObject("group_ids");
        ReadingSections restored=new ReadingSections(h);
        if(!restored.visible.equals(java.util.Arrays.asList("all",keep,"unread"))||
                !"BobRenamed".equals(restored.titles.get(keep))||!"BobAlias".equals(restored.aliases.get(keep))||
                restored.aliases.containsKey(drop)||restored.aliases.containsValue("AliceAlias"))
            throw new AssertionError("saved layout order, rename or replaced group");
        // 仅在内存中模拟切换入口，不应用候选，也不向合成地址发请求。
        JSONObject outgoing=new JSONObject().put("origin","https://one.example.org").put("certificate","")
                .put("account","bob").put(ReadingSections.DRAFT,ReadingSections.draft(h.cached(ReadingSections.PREF),false));
        JSONObject alternate=new JSONObject().put("origin","https://two.example.org").put("certificate","").put("account","bob");
        JSONObject other=new JSONObject(alternate.toString()).put("account","alice");
        h.saved.stage(alternate,outgoing);
        h.saved.stage(other,outgoing);
        JSONObject cross=alternate.getJSONObject(ReadingSections.DRAFT);
        if(!cross.getBoolean("cross")||cross.has("aliases")||cross.has("names")||other.has(ReadingSections.DRAFT))
            throw new AssertionError("alternate entry leaked layout");
        JSONObject matched=ReadingSections.restored(cross,currentIds);
        if(matched==null||!matched.getJSONArray("order").toString().equals(new org.json.JSONArray(restored.visible).toString())||
                matched.toString().contains("BobAlias")||ReadingSections.restored(cross,new JSONObject()
                        .put("BobGroup",currentIds.getString("ReplaceMe")))!=null)
            throw new AssertionError("alternate entry requires matching group identity");
        // 模拟管理员撤权，切到另一账号，再核对失效记录不会注销当前用户。
        h.call("session","DELETE",null);
        h.finishPair(h.prepareSaved(savedId(h,"alice"),h.generation()));
        String alice=h.generation();
        h.get("sources");
        ReadingSections back=new ReadingSections(h);
        if(!back.visible.equals(java.util.Arrays.asList("unread","following"))||
                !"AliceAlias".equals(back.aliases.get("unread"))||back.titles.containsKey(keep))
            throw new AssertionError("alice layout after switching back");
        if(previous.equals(alice)||Shelf.clickedItem(h,oldClick)!=null)throw new AssertionError("reactivated stale session");
        try{h.prepareSaved(savedId(h,"bob"),alice);throw new AssertionError("revoked quick switch");}
        catch(Hub.Problem denied){if(denied.status!=401)throw denied;}
        if(!alice.equals(h.generation())||!"alice".equals(h.get("session").getString("account")))
            throw new AssertionError("revocation logged out another account");
        h.call("session","DELETE",null);h.forget();
        if(h.paired()||h.saved.choices().getJSONArray("rows").length()!=1)throw new AssertionError("logout scope");
        h.finishPair(h.prepareSaved(savedId(h,primary),h.generation()));
        if(!primary.equals(h.account())||h.saved.any())throw new AssertionError("resume after logout");
        probeResult+="; login, encrypted quick switch, layout isolation, revocation and cache isolation";
    }
    private static JSONObject editSectionGroup(Hub h,JSONObject catalog,String before,String after) throws Exception {
        JSONObject body=new JSONObject().put("version",catalog.getString("group_version"))
                .put("action",before.isEmpty()?"create":"delete").put("before",before).put("after",after);
        if(before.isEmpty())body.put("members",new org.json.JSONArray());
        h.call("source-groups/edit","POST",body);
        return h.get("sources");
    }
    private static void checkSavedServers(Hub h) throws Exception {
        if(h.saved.any())throw new AssertionError("duplicate account after re-pair");
        String sampleToken=java.util.UUID.randomUUID().toString();
        // 合成地址只参与密文索引，不向这些主机发请求。
        for(String[] site:new String[][]{{"one.example.org","a"},{"two.example.org","a"},
                {"ONE.example.org:443","a"},{"one.example.org","b"}}){
            JSONObject pending=new JSONObject().put("origin","https://next.example.org")
                    .put("certificate","").put("account","bob");
            JSONObject outgoing=new JSONObject().put("origin","https://"+site[0]).put("account","alice")
                    .put("certificate",site[1]).put("token",sampleToken);
            h.saved.stage(pending,outgoing);
            android.content.SharedPreferences.Editor editor=h.prefs.edit();
            h.saved.apply(editor,pending);editor.apply();
        }
        org.json.JSONArray rows=h.saved.choices().getJSONArray("rows");
        String ciphertext=h.prefs.getString("savedAccounts","");
        if(rows.length()!=3||ciphertext.contains("alice")||ciphertext.contains("example.org")||
                ciphertext.contains(sampleToken)||rows.toString().contains(sampleToken))
            throw new AssertionError("server and certificate isolation");
        for(int i=0;i<rows.length();i++){
            String id=rows.getJSONObject(i).getString("id");
            if(!sampleToken.equals(h.saved.open(id).getString("token")))throw new AssertionError("saved credential");
            h.saved.remove(id,null);
        }
        if(h.saved.any())throw new AssertionError("forgotten entry");
    }
    private static String savedId(Hub hub,String account) throws Exception {
        org.json.JSONArray rows=hub.saved.choices().getJSONArray("rows");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(account.equals(row.getString("name"))&&Hub.enteredOrigin("127.0.0.1:19243").equals(row.getString("server")))
                return row.getString("id");
        }
        throw new AssertionError("saved profile missing");
    }
    private static void checkLoginRules() throws Exception {
        LoginAddressCheck.run();
        if(!ConnectionPage.routeNotice("follow",false,Hub.AUTO,true).isEmpty())
            throw new AssertionError("normal account should not require manual sync");
        for(String state:new String[]{"pending","custom","disabled","expired","unconfigured","changed"})
            if(ConnectionPage.routeNotice(state,false,Hub.AUTO,true).isEmpty())
                throw new AssertionError("missing route state");
        if(!ConnectionPage.routeNotice("",true,RoutePolicy.LAN,false).contains("恢复自动")||
                !ConnectionPage.routeNotice("follow",false,RoutePolicy.LAN,true).contains("固定"))
            throw new AssertionError("local preference");
        JSONObject caps=new JSONObject().put("sources",2).put("items",10).put("mib",128).put("fetches",120);
        String warning=ConnectionPage.describeQuota(new JSONObject().put("limits",caps).put("used",caps)
                .put("total_sources",100).put("source_cap",100));
        if(!warning.contains("归档")||!warning.contains("文章或空间")||!warning.contains("抓取次数"))
            throw new AssertionError("quota messages");
        org.json.JSONArray rows=new org.json.JSONArray().put(new JSONObject().put("widget",true))
                .put(new JSONObject().put("widget",false)).put(new JSONObject().put("private_agent",true))
                .put(new JSONObject());
        Shelf.enforcePolicy(rows,true);
        if(rows.length()!=1||!rows.getJSONObject(0).getBoolean("widget"))
            throw new AssertionError("widget policy");
        String shortPass="x2345678",longPass=new String(new char[128]).replace('\0','x');
        if(!LoginPage.registrationError("a_1",shortPass,shortPass).isEmpty()||
                !LoginPage.registrationError("a23456789012345678901234",longPass,longPass).isEmpty())
            throw new AssertionError("valid registration limits");
        for(String name:new String[]{"ab","admin","1abc","A_1","a234567890123456789012345"})
            if(LoginPage.registrationError(name,shortPass,shortPass).isEmpty())throw new AssertionError("account name");
        for(String pass:new String[]{"","1234567"," "+shortPass,shortPass+"　",longPass+"9"})
            if(LoginPage.registrationError("abc",pass,pass).isEmpty())throw new AssertionError("password limits");
        if(!Hub.enteredOrigin("127.0.0.1").equals("https://127.0.0.1:18443")||
                !Hub.enteredOrigin("reader.example.org").equals("https://reader.example.org")||
                !Hub.enteredOrigin("READER.example.org:443/").equals("https://reader.example.org")||
                !Hub.enteredOrigin("reader.example.org:8443").equals("https://reader.example.org:8443"))
            throw new AssertionError("default login port");
        if(!BuildConfig.SHIYE_DIRECT.isEmpty()&&!Hub.enteredOrigin(
                java.net.URI.create(BuildConfig.SHIYE_DIRECT).getHost()).equals(BuildConfig.SHIYE_DIRECT))
            throw new AssertionError("preset direct port");
        String id="0123456789abcdef";
        JSONObject valid=new JSONObject().put("id",id).put("account","reader_fixture").put("previous_account","admin");
        Hub.verifyAccount("admin",id,valid);
        for(String[] invalid:new String[][]{{"admin",""},{"admin","abcdef0123456789"},{"alice",id}}){
            try{Hub.verifyAccount(invalid[0],invalid[1],valid);throw new AssertionError("unsafe alias");}
            catch(java.io.IOException expected){}
        }
        valid.remove("previous_account");
        try{Hub.verifyAccount("admin",id,valid);throw new AssertionError("alias without proof");}
        catch(java.io.IOException expected){}
    }
    private static void openConnectionFromHeader(Main feed){
        ViewGroup bar=(ViewGroup)feed.screen.getChildAt(0);
        if(bar.getChildCount()!=4)throw new AssertionError("unexpected header action count");
        View search=bar.getChildAt(2),entry=bar.getChildAt(3);
        if(!(search instanceof android.widget.ImageView)||!"搜索".equals(search.getContentDescription())||
                !search.isClickable()||!(entry instanceof android.widget.ImageView)||
                !"连接与设备".equals(entry.getContentDescription())||find(bar,"连接")!=null)
            throw new AssertionError("search and connection icons");
        if(!entry.performClick()||!"connections".equals(feed.page)||find(feed.screen,"连接与设备")==null)
            throw new AssertionError("direct connection entry");
    }
    private void checkGroupSwitch(Hub h) throws Exception {
        String first="g-11111111111111111111111111111111",next="g-22222222222222222222222222222222";
        String key=ReadingSections.PREF;
        String old=h.prefs.getString(key,null),groups=h.prefs.getString("groupNames",null);
        JSONObject config=new JSONObject().put("order",new org.json.JSONArray().put(first).put(next).put("video"))
                .put("names",new JSONObject().put(first,"综合推荐").put(next,"Agent 日报"));
        SampleFeed m=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .putExtra("readingTap",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Hub original=m.hub;
        try{
            h.prefs.edit().remove("groupNames").putString(key,config.toString()).apply();
            runOnMainSync(()->{
                m.hub=h;m.sections=null;m.section=0;m.tab=0;m.showFeed(false);
            });
            waitForIdleSync();
            JSONObject reply=new JSONObject().put("sectionName","综合推荐").put("items",new org.json.JSONArray());
            runOnMainSync(()->{
                try{m.listReply.accept(reply);}catch(Exception e){throw new AssertionError(e);}
                m.pager.select(1);
            });
            SystemClock.sleep(550);waitForIdleSync();
            if(!m.loading||m.section!=1||!"综合推荐".contentEquals(m.pager.labels.get(0).getText())||
                    !"Agent 日报".contentEquals(m.pager.labels.get(1).getText()))throw new AssertionError("group flash");
            android.graphics.Bitmap shot=getUiAutomation().takeScreenshot();
            try(java.io.FileOutputStream out=getTargetContext().openFileOutput("group-loading.png",0)){
                shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
            }finally{shot.recycle();}
            runOnMainSync(()->m.listFailure.accept(new Hub.Problem(403,"denied",true)));
            waitForIdleSync();
            if(!"我的分组".contentEquals(m.pager.labels.get(1).getText()))throw new AssertionError("group leak");
            runOnMainSync(()->{
                m.searching=true;m.query="saved";m.showFeed(false);
                m.items.add(new JSONObject());m.cursor="next";
                m.searchField.setText("unsent");m.searchField.setSelection(3);
                int version=m.version,requests=m.listRequests;
                m.recheckSearch(0);
                if(!m.items.isEmpty()||!m.cursor.isEmpty()||m.loading||m.version==version||
                   !m.searchField.getText().toString().equals("unsent")||m.searchField.getSelectionStart()!=3)
                    throw new AssertionError("search network loss");
                m.recheckSearch(42);
                if(m.listRequests!=requests||!m.query.isEmpty())throw new AssertionError("draft sent");
                m.query="unsent";m.recheckSearch(43);
                if(m.listRequests!=requests+1||!m.loading)throw new AssertionError("search recheck");
            });
            probeResult+="; stable group tabs, refusal and search scope";
        }finally{
            runOnMainSync(()->{m.hub=original;m.finish();});
            waitForIdleSync();
            h.prefs.edit().putString(key,old).putString("groupNames",groups).apply();
        }
    }

    private void checkConnectionPage(Hub h) throws Exception {
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Hub original=feed.hub;
        String old=h.generation();
        try{
            runOnMainSync(()->{
                feed.hub=h;
                openConnectionFromHeader(feed);
                if(find(feed.screen,"外出阅读")!=null||find(feed.screen,"同步线路")!=null)
                    throw new AssertionError("obsolete access panel");
            });
            Hub.IO.submit(()->{}).get(20,java.util.concurrent.TimeUnit.SECONDS);
            waitForIdleSync();
            runOnMainSync(()->{
                View info=find(feed.screen,"连接详情");
                if(find(feed.screen,"已连接 · 自动")==null||find(feed.screen,"切换线路").isShown()||
                        info==null||!info.performClick()||!find(feed.screen,"切换线路").isShown())
                    throw new AssertionError("route details");
                if(!find(feed.screen,"切换线路").performClick())throw new AssertionError("route menu");
            });
            // 等地址解密及 UI 回调完成，再核对实际弹窗中的条目。无障碍焦点可能仍在背后的页面。
            Hub.IO.submit(()->{}).get(20,java.util.concurrent.TimeUnit.SECONDS);
            waitForIdleSync();
            runOnMainSync(()->{
                if(feed.sessionDialog==null||!feed.sessionDialog.isShowing())throw new AssertionError("route dialog");
                android.widget.ListView routes=feed.sessionDialog.getListView();
                if(routes==null||routes.getCount()!=4||
                        !routes.getItemAtPosition(3).toString().contains("backup.example.org"))
                    throw new AssertionError("verified domains");
                feed.sessionDialog.cancel();
            });
            waitForIdleSync();
            runOnMainSync(()->{
                find(feed.screen,"更换服务器").performClick();
                if(!"pair".equals(feed.page))throw new AssertionError("pair entry");
                feed.onBackPressed();
                if(!"connections".equals(feed.page)||!old.equals(h.generation()))throw new AssertionError("cancel");
            });
        }finally{runOnMainSync(()->{feed.hub=original;feed.finish();});waitForIdleSync();}
    }
    private void offlineHelp() throws Exception {
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            waitForIdleSync();
            runOnMainSync(()->{
                feed.pair();
                if(field(feed.screen,"密码")==null)throw new AssertionError("account login");
                feed.setProfile("reader.example.org","");
                find(feed.screen,"注册账号").performClick();
                for(String name:new String[]{"密码","确认密码","邀请码"}){
                    android.widget.EditText field=field(feed.screen,name);
                    if(field.isSaveEnabled()||field.getImportantForAutofill()!=View.IMPORTANT_FOR_AUTOFILL_NO)
                        throw new AssertionError("registration retention");
                }
                View submit=find(feed.screen,"注册并登录");
                field(feed.screen,"账号").setText("1bad");submit.performClick();
                if(!feed.pairMessage.getText().toString().contains("账号"))throw new AssertionError("invalid username");
                field(feed.screen,"账号").setText("test_user");
                field(feed.screen,"密码").setText(" invalid");submit.performClick();
                if(!feed.pairMessage.getText().toString().contains("首尾"))throw new AssertionError("password spaces");
                field(feed.screen,"密码").setText("sample_password");submit.performClick();
                if(!feed.pairMessage.getText().toString().contains("不一致"))throw new AssertionError("password mismatch");
                feed.onBackPressed();
                if(field(feed.screen,"密码").length()!=0||field(feed.screen,"邀请码")!=null)
                    throw new AssertionError("back from registration");
                find(feed.screen,"高级设置").performClick();
                find(feed.screen,"使用配对码").performClick();
                if(field(feed.screen,"8 位配对码")==null)throw new AssertionError("code login");
                View help=find(feed.screen,"帮助与关于");
                if(help==null||!help.performClick())throw new AssertionError("offline help");
            });
            waitForIdleSync();
            getUiAutomation().waitForIdle(200,4000);
            android.view.accessibility.AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root==null||root.findAccessibilityNodeInfosByText("第一次连接").isEmpty())
                throw new AssertionError("help content");
            sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void archives() throws Exception {
        String url="https://tw93.fun/2026-12-01/sample.html";
        String raw=new JSONObject().put("url",url).put("title","Sample").put("contentMarkdown","Hello").toString();
        if(PublicArchive.identify("https://tw93.fun.example.org/")!=null||
                PublicArchive.parse(PublicArchive.Site.TW,raw).size()!=1)throw new AssertionError("archive host");
        String xml="<rss xmlns:content='http://purl.org/rss/1.0/modules/content/'><channel><item>"+
                "<link>https://www.zhangxinxu.com/wordpress/sample/</link><title>文章</title>"+
                "<content:encoded><![CDATA[<p>正文 <a href='more'>更多</a></p><img src='photo.jpg'>]]></content:encoded>"+
                "</item></channel></rss>";
        JSONObject post=PublicArchive.parse(PublicArchive.Site.ZHANG,xml).get(0);
        String md=PublicArchive.wordpress(post.getString("html"));
        if(!md.contains("photo.jpg")||!md.contains("[更多](more)"))throw new AssertionError("WP content");
        JSONObject data=WeeklyArchive.article(42,"# 旧刊\n\n## 小标题\n\n**重点**与[链接](https://example.org)\n\n![图](image.jpg)\n\n结尾");
        JSONObject gallery=new JSONObject().put("layout",new JSONObject().put("parts",new org.json.JSONArray()
                .put(new JSONObject().put("image",0).put("alt","前景"))
                .put(new JSONObject().put("image",1).put("alt","远景"))));
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            runOnMainSync(()->{
                if(!feed.when(0).equals("日期不详")||!Main.stamp(0).equals("日期不详"))throw new AssertionError("no date");
                RichArticle article=new RichArticle(feed,data,new android.widget.ScrollView(feed),data.optString("body"),true);
                article.render();
                boolean image=false,link=false;
                for(int i=0;i<article.getChildCount();i++){
                    View child=article.getChildAt(i);
                    if(child instanceof ArticlePicture)image=true;
                    if(child instanceof TextView t&&t.getText() instanceof android.text.Spanned s
                            &&s.getSpans(0,s.length(),android.text.style.ClickableSpan.class).length>0)link=true;
                }
                if(!image||!link||find(article,"结尾")==null)throw new AssertionError("weekly rich layout");
                RichArticle photos=new RichArticle(feed,gallery,new android.widget.ScrollView(feed),"");
                photos.render();
                if(photos.getChildCount()!=2||find(photos,"1 / 2")==null||find(photos,"2 / 2")==null||
                    !"图 2 / 2 · 远景".contentEquals(photos.getChildAt(1).getContentDescription()))
                    throw new AssertionError("gallery order");
            });
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }

    private void scrollBriefs() throws Exception {
        JSONObject data=new JSONObject().put("items",new org.json.JSONArray());
        org.json.JSONArray extra=new org.json.JSONArray();
        for(int i=0;i<40;i++)extra.put(new JSONObject().put("id","sample"+i).put("title","简讯 "+i)
                .put("source_name","测试频道").put("published",1700000000).put("excerpt","不应缓存")
                .put("category",i==0?"knowledge":i==1?"agent":"subscription").put("private_agent",i==2));
        Shelf.expand(data,extra);
        if(data.getJSONArray("items").length()!=30||data.toString().contains("excerpt")||
                !data.getJSONArray("items").getJSONObject(0).getString("id").equals("sample3"))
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
                expected[0]=data.optJSONArray("items").optJSONObject(list.getFirstVisiblePosition()+1).optString("id");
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
            View refresh=rendered[0].findViewById(R.id.reload);
            if(!(refresh instanceof android.widget.ImageView)||refresh.getBackground()!=null||
                    refresh.getWidth()<feed.dp(40)||!refresh.isClickable())throw new AssertionError("widget refresh icon");
            if(ref[0].getFirstVisiblePosition()!=0||!label.matches("同步 [0-9]{2}:[0-9]{2}")||
                !rendered[0].findViewById(R.id.stamp).getContentDescription().toString().contains("来源更新"))
                throw new AssertionError("reset position or sync stamp");
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void linkPreview(){
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            runOnMainSync(feed::newSource);
            runOnMainSync(()->SourceFormCheck.verify(feed));
            waitForIdleSync();
            runOnMainSync(()->{
                View root=feed.sessionDialog.getWindow().getDecorView();
                ((android.widget.EditText)root.findViewWithTag("sourceAddress")).setText("【样例的个人空间-哔哩哔哩】 https://bili2233.cn/Example");
            });
            SystemClock.sleep(850);waitForIdleSync();
            runOnMainSync(()->{
                View root=feed.sessionDialog.getWindow().getDecorView();
                android.widget.EditText input=root.findViewWithTag("sourceAddress");
                if(find(root,"全部")!=null||find(root,"动态")!=null||find(root,"B 站 · 45678")==null||
                        !find(root,"B 站仅订阅").isShown())throw new AssertionError("Bili preview");
                input.setText("https://x.com/example");
                if(find(root,"B 站仅订阅").isShown()||find(root,"X · example")==null)throw new AssertionError("X preview");
                feed.sessionDialog.cancel();
            });
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void original(String url,String pkg){
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
                .putExtra("sampleUrl",url).putExtra("kind","article").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            runOnMainSync(()->feed.detail("sample-34"));
            waitForIdleSync();
            runOnMainSync(()->{
                if(feed.attempts!=0)throw new AssertionError("early launch");
                feed.unavailable=true;
                boolean weibo="com.sina.weibo".equals(pkg);
                find(feed.screen,weibo?"打开微博":"com.twitter.android".equals(pkg)?"在 X 打开":"打开原文").performClick();
                if(weibo&&(!"sinaweibo://detail?mblogid=4331051486294436".equals(feed.firstIntent.getDataString())||
                        !feed.firstIntent.hasCategory(Intent.CATEGORY_DEFAULT)))throw new AssertionError("weibo detail");
                if(feed.attempts!=(weibo?4:1)||!pkg.equals(feed.firstIntent.getPackage())||
                        !feed.webFallback||!url.equals(feed.fallbackUrl))throw new AssertionError("original fallback");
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
                if(kind.equals("video")&&find(feed.screen,"观看原视频")==null)
                    throw new AssertionError("video action");
                if(unavailable){
                    find(feed.screen,"观看原视频").performClick();
                    if(!feed.webFallback)throw new AssertionError("manual fallback");
                }
                feed.onBackPressed();
                if(!"feed".equals(feed.page)||feed.savedIndex!=34)throw new AssertionError("back to feed");
            });
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void checkTelegramLayout() throws Exception{
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
            .putExtra("sampleUrl","https://t.me/Sample_News/123").putExtra("kind","article")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            waitForIdleSync();
            runOnMainSync(()->feed.detail("sample-34"));
            waitForIdleSync();
            TextView button=(TextView)find(feed.screen,"Telegram");
            if(button==null)throw new AssertionError("missing Telegram button");
            for(TextView v:new TextView[]{button,feed.readButton}){
                if(v.getLineCount()!=1||v.getLayout().getEllipsisCount(0)!=0||
                        v.getPaint().measureText(v.getText().toString())>v.getWidth()-v.getPaddingLeft()-v.getPaddingRight()+1)
                    throw new AssertionError("label wraps or clips: "+v.getText()+" lines="+v.getLineCount());
            }
            runOnMainSync(()->{
                View bar=(View)button.getParent();
                android.graphics.Bitmap bmp=android.graphics.Bitmap.createBitmap(bar.getWidth(),bar.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas canvas=new android.graphics.Canvas(bmp);
                canvas.drawColor(Main.PAPER);bar.draw(canvas);
                try(java.io.FileOutputStream f=feed.openFileOutput("telegram-bar.png",0)){
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,f);
                }catch(java.io.IOException e){throw new AssertionError(e);}
            });
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private void telegram(String kind,String installed){
        browser=null;
        String url="https://t.me/s/Sample_News/12345?embed=1&single#preview";
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
            .putExtra("sampleUrl",url).putExtra("kind",kind).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            waitForIdleSync();
            runOnMainSync(()->{
                feed.telegramPackage=installed;
                View card=find(feed.list,"测试文章 34");
                while(card!=null&&!card.isClickable())card=(View)card.getParent();
                if(card==null||!card.performClick())throw new AssertionError("telegram card");
                if(feed.attempts!=0||feed.webFallback)throw new AssertionError("unexpected auto launch");
                View button=find(feed.screen,"video".equals(kind)?"观看原视频":"Telegram");
                if(button==null||!button.performClick())throw new AssertionError("telegram button");
            });
            waitForIdleSync();
            Intent out=feed.videoIntent;
            if(out==null||!"tg://resolve?domain=Sample_News&post=12345".equals(out.getDataString())||
                    !out.hasCategory(Intent.CATEGORY_BROWSABLE))throw new AssertionError("telegram target");
            int attempts=feed.attempts;
            if(installed.startsWith("org.")){
                if(!installed.equals(out.getPackage())||feed.webFallback)throw new AssertionError("telegram package");
                awaitPage(SAMPLE);
                runOnMainSync(()->browser.finish());waitForIdleSync();
            }else if(!feed.webFallback||!url.equals(feed.fallbackUrl))throw new AssertionError("telegram fallback");
            runOnMainSync(()->{
                if(!"detail".equals(feed.page)||feed.attempts!=attempts)throw new AssertionError("telegram return");
                feed.onBackPressed();
                if(!"feed".equals(feed.page)||feed.savedIndex!=34)throw new AssertionError("telegram list");
            });
        }finally{runOnMainSync(feed::finish);waitForIdleSync();}
    }
    private static View bottom(Main feed,int index){
        return ((ViewGroup)feed.screen.getChildAt(feed.screen.getChildCount()-1)).getChildAt(index);
    }
    private void awaitUnreadRow(SampleFeed feed,int row){
        long deadline=SystemClock.elapsedRealtime()+4000;
        int[] state=new int[5];
        do{
            waitForIdleSync();
            runOnMainSync(()->{
                state[0]=feed.list.getFirstVisiblePosition();
                state[1]=feed.list.getChildCount();
                state[2]=feed.listRequests;
                state[3]=feed.list.isLayoutRequested()?1:0;
                state[4]=state[1]==0?0:feed.list.getChildAt(0).getTop();
            });
            if(state[0]==row&&state[1]>0&&state[3]==0)return;
            SystemClock.sleep(40);
        }while(SystemClock.elapsedRealtime()<deadline);
        throw new AssertionError("unread expected="+row+" first="+state[0]+" top="+state[4]+" children="+state[1]+" requests="+state[2]);
    }
    private void checkUnreadRefresh(boolean cache){
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
            .putExtra("readingTap",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        String key="items?filter=unread",spot="columnSpot.unread";
        android.content.SharedPreferences prefs=feed.hub.prefs;
        String oldPage=prefs.getString(key,null),oldSpot=prefs.getString(spot,null);
        long at=prefs.getLong(key+".at",0);
        try{
            waitForIdleSync();
            if(!cache){
                runOnMainSync(()->feed.list.setSelectionFromTop(0,0));
                awaitUnreadRow(feed,0);
                runOnMainSync(()->feed.pager.release(true));
                // 刷新提示会改变列表高度，等提示完成布局后再模拟用户继续滑动。
                SystemClock.sleep(250);awaitUnreadRow(feed,0);
                runOnMainSync(()->feed.list.setSelectionFromTop(12,-feed.dp(9)));
                awaitUnreadRow(feed,12);
                runOnMainSync(()->{
                    if(feed.listRequests!=1)throw new AssertionError("unread requests="+feed.listRequests);
                    try{
                        org.json.JSONArray rows=new org.json.JSONArray().put(new JSONObject().put("id","new").put("title","新增"));
                        for(int i=0;i<29;i++)rows.put(feed.items.get(i));
                        feed.listReply.accept(new JSONObject().put("items",rows).put("next","cursor"));
                    }catch(Exception e){throw new AssertionError(e);}
                });
                SystemClock.sleep(250);awaitUnreadRow(feed,13);
                runOnMainSync(()->{
                    if(!"sample-12".equals(feed.items.get(13).optString("id"))
                            ||feed.list.getChildAt(0).getTop()!=-feed.dp(9))
                        throw new AssertionError("late unread refresh top="+feed.list.getChildAt(0).getTop());
                });
                return;
            }
            // 冷启动直接恢复内网快照，首次触底必须追加，不能由于没有上一页网络记录而清空列表。
            runOnMainSync(()->{
                try{
                    feed.hub.save(key,new JSONObject().put("items",new org.json.JSONArray(feed.items)).put("next","p2"));
                    prefs.edit().putString(spot,new JSONObject().put("id","sample-34").put("top",-feed.dp(12)).toString()).apply();
                    feed.showFeed(false);
                }catch(Exception e){throw new AssertionError(e);}
            });
            SystemClock.sleep(200);awaitUnreadRow(feed,34);
            runOnMainSync(()->{
                if(feed.list.getFirstVisiblePosition()!=34||feed.listRequests!=0)
                    throw new AssertionError("cached unread setup");
                feed.load(true);
                if(feed.items.size()!=65)throw new AssertionError("pagination cleared cached unread");
                try{
                    feed.listReply.accept(new JSONObject().put("items",new org.json.JSONArray()
                        .put(new JSONObject().put("id","sample-65").put("title","测试文章 65"))).put("next","p3"));
                }catch(Exception e){throw new AssertionError(e);}
            });
            SystemClock.sleep(200);waitForIdleSync();
            runOnMainSync(()->{
                if(feed.list.getFirstVisiblePosition()!=34||feed.items.size()!=66)
                    throw new AssertionError("cached unread append");
                feed.load(false);
                try{
                    feed.listReply.accept(new JSONObject().put("items",new org.json.JSONArray(feed.items.subList(0,30)))
                        .put("next","p2"));
                }catch(Exception e){throw new AssertionError(e);}
            });
            SystemClock.sleep(200);waitForIdleSync();
            runOnMainSync(()->{
                if(feed.list.getFirstVisiblePosition()!=34||feed.items.size()!=66||!"p3".equals(feed.cursor))
                    throw new AssertionError("lost deeper unread page");
            });
        }finally{
            runOnMainSync(feed::finish);waitForIdleSync();
            android.content.SharedPreferences.Editor restore=prefs.edit().putString(key,oldPage).putString(spot,oldSpot);
            if(at==0)restore.remove(key+".at");else restore.putLong(key+".at",at);
            restore.apply();
        }
    }
    private void checkReadingTap(){
        checkUnreadRefresh(true);
        checkUnreadRefresh(false);
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
            .putExtra("readingTap",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        int wait=android.view.ViewConfiguration.getDoubleTapTimeout()+120;
        String key="items?filter=unread",spot="columnSpot.unread";
        android.content.SharedPreferences prefs=feed.hub.prefs;
        String oldPage=prefs.getString(key,null),oldSpot=prefs.getString(spot,null);
        long at=prefs.getLong(key+".at",0);
        try{
            waitForIdleSync();
            runOnMainSync(()->{
                if(feed.list.getFirstVisiblePosition()<1||feed.section!=1)throw new AssertionError("initial position");
                bottom(feed,0).performClick();bottom(feed,0).performClick();
                if(feed.listRequests!=1||feed.section!=1)throw new AssertionError("double refresh");
            });
            // ListView 在下一次布局才会应用 setSelectionFromTop。等布局后再投递模拟回执。
            SystemClock.sleep(150);
            waitForIdleSync();
            runOnMainSync(()->{
                if(feed.list.getFirstVisiblePosition()!=0)throw new AssertionError("delayed return to top "+feed.list.getFirstVisiblePosition());
                try{feed.listReply.accept(new JSONObject().put("items",new org.json.JSONArray(feed.items)));}
                catch(Exception e){throw new AssertionError(e);}
            });
            SystemClock.sleep(wait);waitForIdleSync();
            runOnMainSync(()->{
                if(feed.listRequests!=1||feed.list.getFirstVisiblePosition()!=0||
                    feed.list.getChildAt(0).getTop()!=0)throw new AssertionError("jump after refresh");
                bottom(feed,0).performClick();bottom(feed,1).performClick();
            });
            SystemClock.sleep(wait);waitForIdleSync();
            runOnMainSync(()->{
                if(feed.tab!=1||feed.listRequests!=2)throw new AssertionError("delayed tap over favorites");
                bottom(feed,0).performClick();
                if(feed.tab!=0||feed.listRequests!=3)throw new AssertionError("immediate tab change");
                bottom(feed,0).performClick();
                if(feed.listRequests!=3)throw new AssertionError("duplicate request on entry");
                feed.loading=false;
                bottom(feed,0).performClick();
            });
            SystemClock.sleep(wait);waitForIdleSync();
            runOnMainSync(()->{
                if(feed.listRequests!=4||feed.tab!=0||feed.section!=1)throw new AssertionError("single tap");
                bottom(feed,0).performClick();feed.pager.select(2);
            });
            SystemClock.sleep(wait);waitForIdleSync();
            if(feed.section!=2||feed.listRequests!=5)throw new AssertionError("delayed tap after column change");
            runOnMainSync(()->{
                openConnectionFromHeader(feed);
                feed.onBackPressed();
                bottom(feed,1).performClick();
                if(feed.tab!=1)throw new AssertionError("favorites header");
                openConnectionFromHeader(feed);
                feed.onBackPressed();
                if(feed.tab!=1||!"feed".equals(feed.page))throw new AssertionError("return to favorites");
            });
        }finally{
            runOnMainSync(feed::finish);waitForIdleSync();
            android.content.SharedPreferences.Editor restore=prefs.edit().putString(key,oldPage).putString(spot,oldSpot);
            if(at==0)restore.remove(key+".at");else restore.putLong(key+".at",at);
            restore.apply();
        }
    }
    private void checkSwipes(){
        SampleFeed feed=(SampleFeed)startActivitySync(new Intent(getTargetContext(),Main.class)
            .putExtra("swipe",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            int[] directions={0,1,1,-1,-1,-1,-1,-1,-1,1};
            int[] expected={1,0,0,1,2,3,3,3,3,2};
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
            if(weibo){
                WeiboCheck.run(this);
                result.putString("result","PASS Weibo article and video");
                finish(Activity.RESULT_OK,result);return;
            }
            if("cache".equals(unreadCase)||"refresh".equals(unreadCase)){
                checkUnreadRefresh("cache".equals(unreadCase));
                result.putString("result","PASS unread "+unreadCase);
                finish(Activity.RESULT_OK,result);return;
            }
            if(readingTap){
                checkReadingTap();
                result.putString("result","PASS reading taps");
                finish(Activity.RESULT_OK,result);return;
            }
            if(exitCase!=null){
                String outcome="first".equals(exitCase)?DiscoverCheck.first(this,routeCert,sample):
                        "desk".equals(exitCase)?UnreadCheck.run(this,routeCert,sample):
                        "discover".equals(exitCase)?DiscoverCheck.run(this,routeCert,sample):
                        "roam".equals(exitCase)?RoamingCheck.run(this,routeCert,sample):
                        "share".equals(exitCase)?ShareFlowCheck.run(this,routeCert,sample):
                        "edition".equals(exitCase)?SourceFormCheck.edition(this,routeCert,sample):"lan".equals(exitCase)?LanHttpCheck.run(this,sample):("subscriptions".equals(exitCase)||"pending".equals(exitCase))?
                        SourceFormCheck.integration(this,routeCert,sample,"pending".equals(exitCase)):
                        PersonalCheck.exit(this,routeCert,sample,exitCase);
                result.putString("exit",outcome);
                finish(outcome.startsWith("PASS")?Activity.RESULT_OK:Activity.RESULT_CANCELED,result);
                return;
            }
            checkLoginRules();
            AgentInstructionsCheck.verify();
            if(register){
                pairedRoutes();result.putString("result","PASS registration, auto login and credential storage"+probeResult);
                finish(Activity.RESULT_OK,result);return;
            }
            if(!publicOrigin.isEmpty()){
                pairedRoutes();result.putString("result","PASS public login, routes and credential storage"+(inspectPublic?", public session":"")+probeResult);
                finish(Activity.RESULT_OK,result);return;
            }
            if(routeCert!=null){
                pairedRoutes();result.putString("result","PASS mobile enrollment, encrypted storage and LAN preference"+probeResult);
                finish(Activity.RESULT_OK,result);return;
            }
            if(telegramLayout){
                checkTelegramLayout();result.putString("result","PASS single line Telegram");
                finish(Activity.RESULT_OK,result);return;
            }
            if(preview){
                widgetPreview();result.putString("result","PASS widget preview");
                finish(Activity.RESULT_OK,result);return;
            }
            if(publicArchives){
                result.putString("public",checkPublicArchives());
                finish(Activity.RESULT_OK,result);return;
            }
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
            offlineHelp();
            archives();
            telegram("article","org.telegram.messenger");
            telegram("video","org.telegram.messenger.web");
            telegram("article","org.thunderdog.challegram");
            telegram("article","missing");
            telegram("video","denied");
            rssPreview();
            ArticleLinksCheck.main(new String[0]);
            checkSwipes();
            checkReadingTap();
            JSONObject oldUnread=new JSONObject("{\"items\":[{\"category\":\"hot\"},{\"category\":\"subscription\"},{\"category\":\"agent\"}],\"next\":\"3.2.1\"}");
            if(LocalCache.visiblePage("items?filter=all",oldUnread).getJSONArray("items").length()!=3||
                    LocalCache.visiblePage("items?filter=unread&cursor=9.8.7",oldUnread).getJSONArray("items").length()!=2||
                    !oldUnread.getString("next").equals("3.2.1"))throw new AssertionError("unread compatibility");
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
            video("video","https://x.com/example/status/12345",null,false);
            original("https://weibo.com/1234/Hd1N2qpta","com.sina.weibo");
            original("https://x.com/example/status/12345","com.twitter.android");
            original("https://t.bilibili.com/54321","tv.danmaku.bili");
            original("https://www.youtube.com/watch?v=12345678901","com.google.android.youtube");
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
            StringBuilder trace=new StringBuilder(error.getClass().getSimpleName());
            if(unreadCase!=null&&error instanceof AssertionError)trace.append(" ").append(error.getMessage());
            for(StackTraceElement frame:error.getStackTrace())if(frame.getClassName().startsWith("cn.shiye.reader"))
                trace.append(" ").append(frame.getMethodName()).append(":").append(frame.getLineNumber());
            result.putString("failure",trace.toString());
            finish(Activity.RESULT_CANCELED,result);
        }
    }
}
