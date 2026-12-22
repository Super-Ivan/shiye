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
            for(String mode:new String[]{"poster","portrait","tiny","empty","article","off","failed"}){
                boolean portrait=mode.equals("portrait");
                boolean article=mode.equals("article"),poster=mode.equals("poster")||portrait,tiny=mode.equals("tiny");
                JSONObject item=feed.items.get(34);
                item.put("id",ID).put("weibo",true).put("source_name","微博 · 湖畔散步")
                    .put("published",1798012800).put("kind",article?"article":"video").put("title",BODY)
                    .put("body",article?BODY+" 记录手记":BODY).put("revision",tiny?2:portrait?3:1)
                    .put("cover",!article&&!mode.equals("empty"))
                    .put("layout",article?new JSONObject().put("parts",new JSONArray()
                        .put(new JSONObject().put("text",BODY))
                        .put(new JSONObject().put("text"," 记录手记").put("link","https://example.invalid/journal"))):null);
                if(poster||tiny)seed(sample,item,tiny,portrait);
                if(mode.equals("failed"))sample.prefs.edit().remove("iv").apply();
                sample.prefs.edit().putBoolean("images",!mode.equals("off")).apply();
                test.runOnMainSync(()->feed.detail(ID));
                test.waitForIdleSync();
                for(int i=0;i<60;i++){
                    boolean[] ready={false};
                    test.runOnMainSync(()->{
                        ImageView image=find(find(feed.screen,RichArticle.class),ImageView.class);
                        ready[0]=feed.screen.getWidth()>0&&(!poster||image!=null&&image.getHeight()>0);
                    });
                    if(ready[0])break;
                    SystemClock.sleep(50);
                }
                test.runOnMainSync(()->check(feed,mode));
            }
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
    private static void check(ReaderCheck.SampleFeed feed,String mode){
        RichArticle article=find(feed.screen,RichArticle.class);
        if(article==null||copies(feed.screen)!=1)throw new AssertionError(mode+" body");
        TextView body=(TextView)article.getChildAt(0);
        if(mode.equals("article")){
            if(!(body.getText() instanceof Spanned s)||s.getSpans(0,s.length(),ClickableSpan.class).length!=1)
                throw new AssertionError("missing article link");
        }else{
            FrameLayout card=(FrameLayout)article.getChildAt(article.getChildCount()-1);
            ImageView image=find(card,ImageView.class);
            boolean large=mode.equals("poster")||mode.equals("portrait");
            if(large!=(image!=null&&image.isShown()&&image.getDrawable()!=null)||
                    (!large&&card.getHeight()>feed.dp(80))||card.getTop()<body.getBottom())
                throw new AssertionError(mode+" poster");
            if(mode.equals("portrait")&&(image.getHeight()<=image.getWidth()||image.getScaleType()!=ImageView.ScaleType.FIT_CENTER))
                throw new AssertionError("portrait cropped");
            if(mode.equals("poster")){
                if(feed.attempts!=0)throw new AssertionError("early launch");
                card.performClick();
                if(feed.attempts!=4||!URL.equals(feed.fallbackUrl))throw new AssertionError("video fallback");
            }
        }
        Bitmap shot=Bitmap.createBitmap(feed.screen.getWidth(),feed.screen.getHeight(),Bitmap.Config.ARGB_8888);
        feed.screen.draw(new Canvas(shot));
        try(FileOutputStream out=feed.openFileOutput("weibo-"+mode+".png",0)){
            shot.compress(Bitmap.CompressFormat.PNG,100,out);
        }catch(IOException failure){throw new AssertionError(failure);}
    }
}
