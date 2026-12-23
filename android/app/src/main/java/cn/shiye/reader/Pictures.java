package cn.shiye.reader;

import android.graphics.*;
import android.util.LruCache;
import android.widget.ImageView;
import android.view.View;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** 封面走文章图片入口。仅兼容旧版内网响应时使用原来的受限直连。 */
final class Pictures {
    private static volatile long epoch;
    static synchronized void clear(){epoch++;memory.evictAll();}
    private static final ExecutorService workers=Executors.newFixedThreadPool(2);
    private static final LruCache<String,Bitmap> memory=new LruCache<>(16*1024*1024){
        protected int sizeOf(String k,Bitmap v){return v.getByteCount();}
    };

    static boolean has(JSONObject item){
        return item.has("cover")?item.optBoolean("cover"):!item.optString("image").isEmpty();
    }

    static String coverPath(JSONObject item){
        String id=item.optString("id");
        int revision=item.optInt("revision");
        if(revision<=0||!id.matches("[0-9a-f]{32}"))return "";
        return "items/"+id+"/images/"+revision+"/9999";
    }

    static boolean usable(Bitmap image,int width){
        // 以解码后的像素判断，缩略图与海报采用各自的最低尺寸。
        int small=Math.min(image.getWidth(),image.getHeight()),large=Math.max(image.getWidth(),image.getHeight());
        return width<=300?small>=80&&large>=96:small>=180&&large>=320;
    }

    private static void display(ImageView target,Bitmap image,boolean weibo,int width){
        if((weibo||target instanceof VideoPoster)&&!usable(image,width)){
            target.setVisibility(View.GONE);return;
        }
        target.setImageBitmap(image);
        target.setVisibility(View.VISIBLE);
    }

    static void show(ImageView target,Hub hub,JSONObject item,int width){
        boolean weibo=WeiboPost.matches(item);
        if(weibo&&!(target instanceof VideoPoster))target.setVisibility(View.GONE);
        boolean proxy=item.optBoolean("cover");
        String path=proxy?coverPath(item):item.optString("image");
        if(!has(item)||path.isEmpty()){target.setVisibility(View.GONE);return;}
        String session=hub.generation(),binding=hub.routeBinding();
        long started=epoch;
        String key=session+"|"+binding+"|"+path+"@"+width;
        target.setTag(key);
        Bitmap cached=memory.get(key);
        if(cached!=null){display(target,cached,weibo,width);return;}
        // 列表测量、快速滚动会产生不可见的行。等视图实际停留后才发起请求。
        class Request implements View.OnAttachStateChangeListener,Runnable {
            private volatile boolean attached;
            @Override public void onViewAttachedToWindow(View v){
                attached=true;
                v.postDelayed(this,width<=300?90:0);
            }
            @Override public void onViewDetachedFromWindow(View v){
                attached=false;
                v.removeCallbacks(this);
            }
            private boolean current(){
                return attached&&started==epoch&&session.equals(hub.generation())&&binding.equals(hub.routeBinding());
            }
            @Override public void run(){
                if(!current()||!key.equals(target.getTag())||target.getDrawable()!=null)return;
                workers.execute(()->{
                    if(!current())return;
                    try{
                        Bitmap bitmap=memory.get(key);
                        if(bitmap==null){
                            bitmap=proxy?ArticlePicture.load(hub,path,session,width,()->hub.picture(path,session)):
                                         legacy(path,width);
                            synchronized(Pictures.class){
                                if(started!=epoch||!session.equals(hub.generation()))return;
                                memory.put(key,bitmap);
                            }
                        }
                        Bitmap image=bitmap;
                        target.post(()->{
                            if(current()&&key.equals(target.getTag()))display(target,image,weibo,width);
                        });
                    }catch(Exception e){
                        target.post(()->{
                            if(current()&&key.equals(target.getTag()))target.setVisibility(View.GONE);
                        });
                    }
                });
            }
        }
        Request request=new Request();
        target.addOnAttachStateChangeListener(request);
        if(target.isAttachedToWindow())request.onViewAttachedToWindow(target);
    }

    private static Bitmap legacy(String url,int width) throws IOException {
        URL u=new URL(url);
        if(!u.getProtocol().equals("https")||u.getPort()!=-1||u.getUserInfo()!=null||
                !u.getHost().matches("(cdn\\.beekka\\.com|img\\.ithome\\.com|i[1-4]\\.ytimg\\.com|ichef\\.bbci\\.co\\.uk|pbs\\.twimg\\.com|i[0-9]\\.hdslb\\.com|cdn[0-9]+\\.telesco\\.pe|img[0-9]+\\.360buyimg\\.com)"))
            throw new IOException();
        HttpsURLConnection c=(HttpsURLConnection)u.openConnection();
        try{
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(3500);
            c.setReadTimeout(4500);
            if(c.getResponseCode()!=200||c.getContentLength()>3000000)throw new IOException();
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buf=new byte[16384];
                for(int n;(n=in.read(buf))!=-1;){
                    if(n+out.size()>3000000)throw new IOException();
                    out.write(buf,0,n);
                }
                return ArticlePicture.decodeBytes(out.toByteArray(),width);
            }
        }finally{c.disconnect();}
    }
}
