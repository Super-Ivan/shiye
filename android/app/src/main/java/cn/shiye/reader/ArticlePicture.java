package cn.shiye.reader;

import android.app.Dialog;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** 图片按当前配对、条目及修订隔离，屏幕附近才解码。 */
final class ArticlePicture extends FrameLayout {
    private static final ExecutorService pool=Executors.newFixedThreadPool(2);
    private final ReaderActivity m;
    private final boolean archive;
    private final String path,session;
    private final ImageView photo;
    private final TextView hint;
    private final String caption;
    private boolean busy,failed;
    private volatile int ticket;
    ArticlePicture(ReaderActivity owner,String url,int index,int total,String alt,boolean publicArchive){
        super(owner);m=owner;path=url;session=m.hub.generation();
        archive=publicArchive;
        caption="图 "+index+(total>1?" / "+total:"")+(alt.isEmpty()?"":" · "+alt);
        int space=m.dp(total>1?6:12);
        setPadding(0,space,0,space);
        photo=new ImageView(m);photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photo.setBackground(m.round(0xffedf1ef,10));photo.setClipToOutline(true);
        addView(photo,new LayoutParams(-1,m.dp(190)));
        hint=m.text(caption+" · 加载中",13,Main.MUTED,false);
        hint.setMaxLines(3);hint.setGravity(Gravity.CENTER);m.pad(hint,14,10);
        addView(hint,new LayoutParams(-1,-2,Gravity.CENTER));
        if(total>1){
            TextView number=m.text(index+" / "+total,12,Color.WHITE,true);
            number.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            number.setBackground(m.round(0xaa172f3b,12));m.pad(number,8,3);
            LayoutParams params=new LayoutParams(-2,-2,Gravity.END|Gravity.BOTTOM);
            params.bottomMargin=params.rightMargin=m.dp(8);addView(number,params);
        }
        setContentDescription(caption);
        setOnClickListener(v->{
            if(failed){failed=false;fetch();}
            else if(photo.getDrawable()!=null)zoom();
        });
    }
    private static File dir(Hub h){return new File(h.ctx.getCacheDir(),"rss-images");}
    private static synchronized void trim(Hub h,long maximum){
        File[] files=dir(h).listFiles();if(files==null)return;
        Arrays.sort(files,Comparator.comparingLong(File::lastModified));
        long total=0;
        for(File f:files)total+=f.length();
        for(File f:files){
            if(maximum>0&&total<=maximum)break;
            long bytes=f.length();if(f.delete())total-=bytes;
        }
    }
    static void clear(Hub h){pool.execute(()->trim(h,0));}
    // 同一张图的列表缩略图、详情和放大视图可能同时请求。相同路径只下载一次，
    // 后到者复用已校验的原图字节，按各自尺寸解码；不占用全局缓存锁等待网络。
    private static final Object[] locks=new Object[64];
    static {Arrays.setAll(locks,i->new Object());}
    static Bitmap load(Hub hub,String path,String session,int limit,Callable<byte[]> download) throws Exception{
        if(session.isEmpty()||!session.equals(hub.generation()))throw new IOException();
        String binding=hub.routeBinding();
        String digest=session+"|"+binding+"|"+path;
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(digest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder name=new StringBuilder();
        for(byte b:hash)name.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
        synchronized(locks[hash[0]&63]){
            if(!session.equals(hub.generation())||!binding.equals(hub.routeBinding()))throw new IOException();
            Bitmap result=read(hub,name.toString(),session,binding,limit,download);
            if(!session.equals(hub.generation())||!binding.equals(hub.routeBinding()))throw new IOException();
            return result;
        }
    }
    private static Bitmap read(Hub hub,String name,String session,String binding,int limit,Callable<byte[]> download) throws Exception{
        File folder=dir(hub),file=new File(folder,name);
        if(file.isFile()&&file.length()<=4000000){
            try{return decodeBytes(Files.readAllBytes(file.toPath()),limit);}
            catch(IOException invalid){file.delete();}
        }
        byte[] data=download.call();
        Bitmap decoded=decodeBytes(data,limit);
        synchronized(ArticlePicture.class){
            if(!session.equals(hub.generation())||!binding.equals(hub.routeBinding()))throw new IOException();
            try{
                Files.createDirectories(folder.toPath());
                File temp=File.createTempFile("new",".tmp",folder);
                try{
                    Files.write(temp.toPath(),data);
                    Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING);
                }finally{temp.delete();}
                trim(hub,64L*1024*1024);
            }catch(IOException ignored){/* 磁盘空间不足仍可在线阅读。 */}
        }
        return decoded;
    }
    private Bitmap decode(int limit) throws Exception{
        if(archive)return load(m.hub,"public-archive:"+path,session,limit,()->{
            if(!m.hub.prefs.getBoolean("images",true)||!m.hub.prefs.getBoolean("richText",true))
                throw new IOException();
            return WeeklyIndex.image(path);
        });
        return load(m.hub,path,session,limit,()->m.hub.picture(path,session));
    }
    static Bitmap decodeBytes(byte[] bytes,int limit) throws IOException{
        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        if(opts.outWidth<=0||opts.outHeight<=0||opts.outWidth>30000||opts.outHeight>30000)throw new IOException();
        opts.inJustDecodeBounds=false;opts.inSampleSize=1;
        while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>limit||
            (long)opts.outWidth*opts.outHeight/opts.inSampleSize/opts.inSampleSize>3200000)opts.inSampleSize*=2;
        Bitmap result=BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        if(result==null)throw new IOException();
        return result;
    }
    void fetch(){
        if(busy||failed||photo.getDrawable()!=null||getWidth()==0)return;
        int n=++ticket;busy=true;hint.setText(caption+" · 加载中");hint.setVisibility(VISIBLE);
        pool.execute(()->{
            if(n!=ticket)return;
            Bitmap decoded=null;
            try{decoded=decode(1600);}catch(Exception ignored){}
            Bitmap bitmap=decoded;
            m.runOnUiThread(()->{
                if(ticket!=n||!isAttachedToWindow()||!session.equals(m.hub.generation()))return;
                busy=false;failed=bitmap==null;
                if(failed){
                    hint.setText(caption+" · 配图未加载，点此重试");
                    setContentDescription(hint.getText());
                    LayoutParams size=(LayoutParams)photo.getLayoutParams();
                    size.height=m.dp(108);photo.setLayoutParams(size);return;
                }
                hint.setVisibility(GONE);
                int height=Math.round((getWidth()-getPaddingLeft()-getPaddingRight())*((float)bitmap.getHeight()/bitmap.getWidth()));
                LayoutParams params=(LayoutParams)photo.getLayoutParams();
                params.height=Math.max(m.dp(60),Math.min(m.dp(460),height));
                photo.setLayoutParams(params);photo.setImageBitmap(bitmap);
                setContentDescription(caption+"，点按放大");
            });
        });
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        if(oldH>0&&h!=oldH&&getParent() instanceof RichArticle article){
            int local=article.scroll.getScrollY()-article.getTop()-getTop();
            if(local>0){
                int delta=Math.round((h-oldH)*Math.min(1f,(float)local/oldH));
                article.scroll.scrollBy(0,delta);
            }
        }
    }
    void release(){
        if(busy){ticket++;busy=false;}
        photo.setImageDrawable(null);
    }
    @Override protected void onDetachedFromWindow(){release();super.onDetachedFromWindow();}
    private void zoom(){
        Dialog dialog=new Dialog(m,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        FrameLayout frame=new FrameLayout(m);frame.setBackgroundColor(Color.BLACK);
        ImageView image=new ImageView(m);image.setImageDrawable(photo.getDrawable());image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(caption);frame.addView(image,new LayoutParams(-1,-1));
        TextView close=m.action("关闭",dialog::dismiss);close.setTextColor(Color.WHITE);
        close.setBackground(m.round(0xaa21302e,18));
        LayoutParams pos=new LayoutParams(-2,-2,Gravity.TOP|Gravity.END);
        pos.topMargin=m.dp(16);pos.rightMargin=m.dp(16);frame.addView(close,pos);
        image.setOnClickListener(v->dialog.dismiss());
        class Zoom extends ScaleGestureDetector.SimpleOnScaleGestureListener implements OnTouchListener {
            float factor=1,x,y;
            final ScaleGestureDetector scale=new ScaleGestureDetector(m,this);
            final GestureDetector taps=new GestureDetector(m,new GestureDetector.SimpleOnGestureListener(){
                @Override public boolean onDown(MotionEvent e){return true;}
                @Override public boolean onSingleTapConfirmed(MotionEvent e){image.performClick();return true;}
                @Override public boolean onDoubleTap(MotionEvent e){
                    update(factor>1?1:2.5f);return true;
                }
            });
            void update(float value){
                factor=Math.max(1,Math.min(5,value));image.setScaleX(factor);image.setScaleY(factor);
                float dx=image.getWidth()*(factor-1)/2,dy=image.getHeight()*(factor-1)/2;
                image.setTranslationX(Math.max(-dx,Math.min(dx,image.getTranslationX())));
                image.setTranslationY(Math.max(-dy,Math.min(dy,image.getTranslationY())));
            }
            @Override public boolean onScale(ScaleGestureDetector d){update(factor*d.getScaleFactor());return true;}
            @Override public boolean onTouch(View v,MotionEvent e){
                scale.onTouchEvent(e);taps.onTouchEvent(e);
                if(e.getActionMasked()==MotionEvent.ACTION_MOVE&&e.getPointerCount()==1&&factor>1){
                    image.setTranslationX(image.getTranslationX()+e.getX()-x);
                    image.setTranslationY(image.getTranslationY()+e.getY()-y);update(factor);
                }
                x=e.getX();y=e.getY();return true;
            }
        }
        frame.setOnTouchListener(new Zoom());image.setClickable(false);
        dialog.setContentView(frame);dialog.show();
        pool.execute(()->{
            try{Bitmap large=decode(2900);m.runOnUiThread(()->{
                if(dialog.isShowing()&&session.equals(m.hub.generation()))image.setImageBitmap(large);
            });}
            catch(Exception ignored){}
        });
    }
}
