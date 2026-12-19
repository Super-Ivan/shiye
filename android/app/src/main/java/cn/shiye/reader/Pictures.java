package cn.shiye.reader;

import android.graphics.*;
import android.util.LruCache;
import android.widget.ImageView;
import android.view.View;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

final class Pictures {
    private static volatile long epoch;
    static synchronized void clear(){epoch++;memory.evictAll();}
    private static final ExecutorService workers=Executors.newFixedThreadPool(3);
    private static final LruCache<String,Bitmap> memory=new LruCache<>(16*1024*1024){
        protected int sizeOf(String k,Bitmap v){return v.getByteCount();}
    };

    static void show(ImageView target,String url,int width){
        long started=epoch;
        String key=url+"@"+width;
        target.setTag(key);
        Bitmap cached=memory.get(key);
        if(cached!=null){target.setImageBitmap(cached);return;}
        workers.execute(()->{
            if(started!=epoch)return;
            HttpsURLConnection c=null;
            try {
                URL u=new URL(url);
                if(!u.getProtocol().equals("https") || u.getPort()!=-1 || u.getUserInfo()!=null ||
                        !u.getHost().matches("(cdn\\.beekka\\.com|img\\.ithome\\.com|i[1-4]\\.ytimg\\.com|ichef\\.bbci\\.co\\.uk|pbs\\.twimg\\.com|i[0-9]\\.hdslb\\.com|cdn[0-9]+\\.telesco\\.pe|img[0-9]+\\.360buyimg\\.com)"))
                    throw new IOException();
                c=(HttpsURLConnection)u.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(3500);
                c.setReadTimeout(4500);
                if(c.getResponseCode()!=200 || c.getContentLength()>3000000)throw new IOException();
                try(InputStream in=c.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()){
                    byte[] buf=new byte[16384];
                    for(int n;(n=in.read(buf))!=-1;){
                        if(n+out.size()>3000000)throw new IOException();
                        out.write(buf,0,n);
                    }
                    byte[] bytes=out.toByteArray();
                    BitmapFactory.Options opt=new BitmapFactory.Options();
                    opt.inJustDecodeBounds=true;
                    BitmapFactory.decodeByteArray(bytes,0,bytes.length,opt);
                    if(opt.outWidth<80||opt.outHeight<60)throw new IOException();
                    opt.inSampleSize=1;
                    while(opt.outWidth/opt.inSampleSize>width*1.5 || opt.outHeight/opt.inSampleSize>1500)opt.inSampleSize*=2;
                    opt.inJustDecodeBounds=false;
                    Bitmap image=BitmapFactory.decodeByteArray(bytes,0,bytes.length,opt);
                    if(image==null)throw new IOException();
                    synchronized(Pictures.class){
                        if(started!=epoch)return;
                        memory.put(key,image);
                    }
                    target.post(()->{if(started==epoch&&key.equals(target.getTag()))target.setImageBitmap(image);});
                }
            }catch(Exception e){
                target.post(()->{if(started==epoch&&key.equals(target.getTag()))target.setVisibility(View.GONE);});
            }finally{if(c!=null)c.disconnect();}
        });
    }
}

