package cn.shiye.reader;

import android.content.*;
import android.graphics.*;
import android.os.SystemClock;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import org.json.*;

/** 只在 ReaderCheck 隔离样例运行。将合成海报放入独立的文章图片缓存。 */
final class WeiboCheck {
    private static final String URL="https://weibo.com/1234/Hd1N2qpta";
    private static final String BODY="日落前的湖面，风停了一会儿。";
    private static final String ID="1234567890abcdef1234567890abcdef";

    static void run(ReaderCheck test) throws Exception {
        if(WeiboPost.matches(new JSONObject().put("category","subscription").put("url","https://m.weibo.cn/search?containerid=100103type%3D1%26q%3Dabc"))||
                WeiboPost.matches(new JSONObject().put("url",URL).put("category","hot"))||
                WeiboPost.matches(new JSONObject().put("url",URL).put("category","agent"))||
                WeiboPost.matches(new JSONObject().put("url",URL).put("category","subscription").put("weibo",false))||
                !WeiboPost.matches(new JSONObject().put("url",URL).put("category","subscription")))throw new AssertionError("weibo scope");
        JSONObject longPost=new JSONObject().put("body",BODY+"\n"+new String(new char[200]).replace("\0","正文")+"尾段").put("title",BODY+"正文…");
        if(WeiboPost.independentTitle(longPost)||!WeiboPost.body(longPost).endsWith("尾段")||
                !WeiboPost.independentTitle(longPost.put("title","独立标题")))throw new AssertionError("weibo heading");
        Context context=test.getTargetContext();
        File root=Files.createTempDirectory(context.getCacheDir().toPath(),"weibo-test").toFile();
        Hub sample=new Hub(new ContextWrapper(context){
            @Override public Context getApplicationContext(){return this;}
            @Override public File getCacheDir(){return root;}
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                return super.getSharedPreferences(root.getName(),mode);
            }
        });
        sample.prefs.edit().putString("iv",root.getName()).apply();
        ReaderCheck.SampleFeed feed=(ReaderCheck.SampleFeed)test.startActivitySync(new Intent(context,Main.class)
                .putExtra("sampleUrl",URL).putExtra("kind","video").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            test.runOnMainSync(()->{feed.hub=sample;feed.unavailable=true;});
            for(String mode:new String[]{"poster","portrait","tiny","empty","article","off","bili","topic","failed"}){
                boolean portrait=mode.equals("portrait");
                boolean article=mode.equals("article"),poster=mode.equals("poster")||portrait||mode.equals("bili")||mode.equals("topic"),tiny=mode.equals("tiny");
                JSONObject item=feed.items.get(34);
                item.put("url",URL).put("id",ID).put("weibo",true).put("source_name","微博 · 湖畔散步")
                    .put("published",1798012800).put("kind",article?"article":"video").put("title",BODY)
                    .put("body",article?BODY+" 记录手记":BODY).put("revision",tiny?2:portrait?3:1)
                    .put("cover",!article&&!mode.equals("empty"))
                    .put("layout",article?new JSONObject().put("parts",new JSONArray()
                        .put(new JSONObject().put("text",BODY))
                        .put(new JSONObject().put("text"," 记录手记").put("link","https://example.invalid/journal"))):null);
                if(mode.equals("bili")){
                    item.put("weibo",false).put("source_name","B站 · 湖畔散步")
                        .put("url","https://www.bilibili.com/video/BV1234567890")
                        .put("body","湖上没有一丝涟漪，远山慢慢变成了剪影。");
                }
                if(mode.equals("topic")){
                    item.put("source_name","微博 · YouTube全球精选");
                    String title="#湖畔的日落#";
                    item.put("title",title+BODY).put("body",title+BODY).put("layout",new JSONObject().put("parts",
                        new JSONArray().put(new JSONObject().put("text",title).put("link","https://example.org/topic"))
                            .put(new JSONObject().put("text",BODY))));
                }
                if(poster||tiny)seed(sample,item,tiny,portrait);
                if(mode.equals("failed"))item.put("revision",17).put("id","invalid");
                sample.prefs.edit().putBoolean("images",!mode.equals("off")).apply();
                test.runOnMainSync(()->feed.detail(ID));
                test.waitForIdleSync();
                for(int i=0;i<60;i++){
                    boolean[] ready={false};
                    test.runOnMainSync(()->{
                        ImageView image=find(find(feed.screen,RichArticle.class),ImageView.class);
                        ready[0]=feed.screen.getWidth()>0&&feed.screen.isLaidOut()&&!feed.screen.isLayoutRequested()&&
                            (poster?image!=null&&image.getHeight()>0&&image.getDrawable()!=null:
                                image==null||image.getVisibility()==View.GONE);
                    });
                    if(ready[0])break;
                    SystemClock.sleep(50);
                }
                test.runOnMainSync(()->check(feed,mode));
            }
            test.runOnMainSync(()->checkInline(feed));
            checkList(test,feed,sample);
            checkHot(test,feed);
        }finally{
            test.runOnMainSync(feed::finish);test.waitForIdleSync();
            context.deleteSharedPreferences(root.getName());
            File folder=new File(root,"rss-images");
            File[] files=folder.listFiles();
            if(files!=null)for(File f:files)f.delete();
            folder.delete();root.delete();
        }
    }

    private static void seed(Hub hub,JSONObject item,boolean tiny,boolean portrait) throws Exception {
        Bitmap bitmap=Bitmap.createBitmap(tiny?32:portrait?480:960,tiny?32:portrait?853:540,Bitmap.Config.ARGB_8888);
        for(int width:new int[]{300,900,1000})
            if(Pictures.usable(bitmap,width)==tiny)throw new AssertionError("cover size "+width);
        Canvas c=new Canvas(bitmap);
        if(portrait){c.scale(1.58f,1.58f);c.translate(-490,0);}
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0,0,0,540,new int[]{0xff749cb4,0xffffd5a5,0xff426c79},null,Shader.TileMode.CLAMP));
        c.drawPaint(p);p.setShader(null);p.setColor(0xffffe8b8);c.drawCircle(725,185,58,p);
        p.setColor(0xff59757b);c.drawOval(-200,204,650,365,p);
        p.setColor(0xff375760);c.drawOval(458,235,1260,356,p);
        c.drawRect(0,300,960,365,p);
        p.setColor(0x99f4c797);
        for(int i=0;i<18;i++)c.drawRect(695+i%4*9,370+i*9,763-i%5*6,372+i*9,p);
        ByteArrayOutputStream png=new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG,100,png);
        ArticlePicture.load(hub,Pictures.coverPath(item),hub.generation(),1000,png::toByteArray);
    }

    private static <T extends View>T find(View view,Class<T> type){
        if(type.isInstance(view))return type.cast(view);
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            T result=find(group.getChildAt(i),type);if(result!=null)return result;
        }
        return null;
    }
    private static int copies(View view){
        if(view instanceof TextView t&&t.getText().toString().contains(BODY))return 1;
        int n=0;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++)n+=copies(group.getChildAt(i));
        return n;
    }
    private static void checkInline(Main feed){
        try{
            JSONObject cover=new JSONObject().put("image",1).put("cover",true);
            JSONArray parts=new JSONArray().put(cover);
            JSONObject x=new JSONObject().put("cover",true).put("layout",new JSONObject().put("parts",parts));
            RichArticle article=new RichArticle(feed,x,new ScrollView(feed),"独立简介");
            article.videoTitle=feed.text("标题",26,Main.INK,true);
            article.render();
            TextView summary=find(article,TextView.class);
            if(summary==null||!"独立简介".contentEquals(summary.getText()))throw new AssertionError("cover-only summary");
            parts.put(new JSONObject().put("image",2));
            article.render();
            ArticlePicture picture=find(article,ArticlePicture.class);
            if(picture==null||!"图 1".contentEquals(picture.getContentDescription()))
                throw new AssertionError("poster counted twice");
        }catch(org.json.JSONException e){throw new AssertionError(e);}
    }

    private static void checkHot(ReaderCheck test,ReaderCheck.SampleFeed feed)throws Exception{
        String url="https://www.bilibili.com/video/BV1234567890?p=2";
        JSONObject row=new JSONObject().put("id",ID).put("category","hot").put("source",4)
            .put("source_name","B 站综合热门").put("title","山间日出").put("rank",1)
            .put("read",true).put("has_body",true).put("excerpt","一段视频介绍。")
            .put("url",url+"&from=example");
        test.runOnMainSync(()->{
            feed.items.clear();feed.items.add(row);feed.sections=null;feed.section=3;
            feed.savedIndex=feed.savedTop=0;feed.showFeed(true);feed.hotLaunch=true;
        });
        test.waitForIdleSync();
        test.runOnMainSync(()->{
            LinearLayout outer=(LinearLayout)feed.list.getChildAt(0);
            View card=outer.getChildAt(outer.getChildCount()-1);
            for(boolean missing:new boolean[]{false,true}){
                feed.unavailable=missing;feed.attempts=0;feed.webFallback=false;feed.videoIntent=null;
                if(!card.performClick()||feed.attempts!=1||feed.videoIntent==null||
                    !"tv.danmaku.bili".equals(feed.videoIntent.getPackage())||
                    !url.equals(feed.videoIntent.getDataString())||feed.webFallback!=missing||
                    missing&&!url.equals(feed.fallbackUrl)||!"feed".equals(feed.page))
                    throw new AssertionError("hot video redirect");
            }
            feed.hotLaunch=false;
        });
        row.put("read",false);
        test.runOnMainSync(()->{
            feed.hotLaunch=true;feed.hotDenied=true;feed.unavailable=false;
            feed.cards.notifyDataSetChanged();
        });
        test.waitForIdleSync();
        test.runOnMainSync(()->{
            LinearLayout outer=(LinearLayout)feed.list.getChildAt(0);
            View card=outer.getChildAt(outer.getChildCount()-1);
            feed.webFallback=false;feed.offline=true;
            if(!card.performClick()||!feed.webFallback||feed.hotReads!=0)throw new AssertionError("offline hot");
            feed.offline=false;feed.webFallback=false;
            if(!card.performClick()||!feed.webFallback||feed.hotReads!=1)throw new AssertionError("mark hot read");
            feed.hotLaunch=false;
        });
    }

    private static void checkList(ReaderCheck test,ReaderCheck.SampleFeed feed,Hub sample)throws Exception{
        java.util.ArrayList<JSONObject> rows=new java.util.ArrayList<>();
        for(int i=0;i<3;i++){
            boolean weibo=i==1;
            JSONObject item=new JSONObject().put("id",ID).put("kind","video")
                .put("weibo",weibo).put("source_name",weibo?"微博 · 湖畔散步":i==0?"B站 · 湖畔散步":"YouTube · 湖畔散步")
                .put("cover",true).put("revision",1).put("published",1798012800)
                .put("title",weibo?BODY:"湖面上的最后一束光").put("excerpt","湖上没有一丝涟漪，远山慢慢变成了剪影。");
            rows.add(item);
        }
        sample.prefs.edit().putBoolean("images",true).apply();
        test.runOnMainSync(()->{
            feed.items.clear();feed.items.addAll(rows);feed.sections=null;feed.section=2;
            feed.savedIndex=feed.savedTop=0;feed.showFeed(true);
        });
        for(int i=0;i<60;i++){
            test.waitForIdleSync();
            boolean[] ready={false};
            test.runOnMainSync(()->{
                VideoPoster last=find(feed.list.getChildAt(1),VideoPoster.class);
                ready[0]=last!=null&&last.getDrawable()!=null&&last.getWidth()>0;
            });
            if(ready[0])break;
            SystemClock.sleep(50);
        }
        test.runOnMainSync(()->{
            VideoPoster first=find(feed.list.getChildAt(0),VideoPoster.class);
            VideoPoster next=find(feed.list.getChildAt(1),VideoPoster.class);
            if(!"video".equals(feed.filter())||first==null||next==null||first.getDrawable()==null||
                    next.getDrawable()==null||first.getWidth()!=next.getWidth()||first.getHeight()!=next.getHeight()
                    ||first.getWidth()<feed.list.getWidth()*.8f)throw new AssertionError("video list");
            capture(feed,"list");
        });
    }

    private static void check(ReaderCheck.SampleFeed feed,String mode){
        RichArticle article=find(feed.screen,RichArticle.class);
        if(article==null||copies(feed.screen)!=1)throw new AssertionError(mode+" body");
        if(mode.equals("article")){
            TextView body=(TextView)article.getChildAt(0);
            if(!(body.getText() instanceof Spanned s)||s.getSpans(0,s.length(),ClickableSpan.class).length!=1)
                throw new AssertionError("missing article link");
        }else{
            ViewGroup bar=(ViewGroup)feed.readButton.getParent();
            TextView action=(TextView)bar.getChildAt(1);
            if(!"观看原视频 ↗".contentEquals(action.getText())||action.getLineCount()!=1||article.videoTitle==null||
                    article.videoTitle.getBottom()>article.getTop())throw new AssertionError("video controls");
            VideoPoster image=find(article,VideoPoster.class);
            boolean large=mode.equals("poster")||mode.equals("portrait")||mode.equals("bili")||mode.equals("topic");
            if(large!=(image!=null&&image.isShown()&&image.getDrawable()!=null))throw new AssertionError(mode+" poster");
            if(large&&(image.getWidth()!=article.getWidth()||Math.abs(image.getHeight()*16-image.getWidth()*9)>8||
                    image.getScaleType()!=ImageView.ScaleType.FIT_CENTER||image!=article.getChildAt(0)))
                throw new AssertionError("poster layout");
            if(mode.equals("topic")){
                if(!(article.videoTitle.getText() instanceof Spanned s)||s.getSpans(0,s.length(),ClickableSpan.class).length!=1||
                        article.getChildCount()!=2||article.getChildAt(1).getTop()<image.getBottom())
                    throw new AssertionError("topic link or body order");
            }
            if(mode.equals("poster")){
                if(feed.attempts!=0)throw new AssertionError("early launch");
                action.performClick();
                if(feed.attempts!=4||!URL.equals(feed.fallbackUrl))throw new AssertionError("video fallback");
            }
        }
        capture(feed,mode);
    }

    private static void capture(ReaderCheck.SampleFeed feed,String mode){
        Bitmap shot=Bitmap.createBitmap(feed.screen.getWidth(),feed.screen.getHeight(),Bitmap.Config.ARGB_8888);
        feed.screen.draw(new Canvas(shot));
        try(FileOutputStream out=feed.openFileOutput("weibo-"+mode+".png",0)){
            shot.compress(Bitmap.CompressFormat.PNG,100,out);
        }catch(IOException failure){throw new AssertionError(failure);}
    }
}
