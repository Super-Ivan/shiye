package cn.shiye.reader;

import android.graphics.Typeface;
import android.text.*;
import android.text.method.LinkMovementMethod;
import android.text.style.*;
import android.view.*;
import android.widget.*;
import org.json.*;

/** 图文和普通文本都以正文字数定位，图片不计入阅读位置。 */
final class RichArticle extends LinearLayout {
    final ReaderActivity m;
    private final boolean archive;
    final JSONObject item;
    final ScrollView scroll;
    final String raw;
    TextView videoTitle;
    final JSONArray parts;
    RichArticle(Main owner,JSONObject data,ScrollView scroller,String text){
        this(owner,data,scroller,text,false);
    }
    RichArticle(ReaderActivity owner,JSONObject data,ScrollView scroller,String text,boolean publicArchive){
        super(owner);m=owner;item=data;scroll=scroller;setOrientation(VERTICAL);
        archive=publicArchive;
        raw=text;
        JSONObject layout=data.optJSONObject("layout");
        parts=layout==null?null:layout.optJSONArray("parts");
    }
    boolean hasLayout(){return parts!=null&&parts.length()>0;}
    private void paragraph(SpannableStringBuilder out){
        if(out.length()==0)return;
        TextView t=m.text("",18,Main.INK,false);
        ReadingStyle.apply(m,t,"");
        t.setText(out);t.setLinkTextColor(Main.GREEN);
        if(out.getSpans(0,out.length(),ClickableSpan.class).length>0){
            t.setTextIsSelectable(false);
            t.setMovementMethod(LinkMovementMethod.getInstance());
        }
        addView(t,new LayoutParams(-1,-2));
        out.clear();out.clearSpans();
    }
    void render(){
        removeAllViews();
        boolean images=m.hub.prefs.getBoolean("images",true);
        if(videoTitle!=null&&images&&Pictures.has(item)&&m instanceof Main reader)
            VideoPoster.addTo(reader,this,item,true);
        renderBody(images);
    }
    private boolean inlineImage(JSONObject part){
        return part!=null&&part.has("image")&&
                !(videoTitle!=null&&part.optBoolean("cover")&&Pictures.has(item));
    }
    private void plain(){
        if(raw.isEmpty())return;
        TextView t=m.text("",18,Main.INK,false);
        ReadingStyle.apply(m,t,raw);
        addView(t,new LayoutParams(-1,-2));
    }
    private void renderBody(boolean images){
        int before=getChildCount();
        boolean rich=hasLayout()&&m.hub.prefs.getBoolean("richText",true);
        int inline=0;
        if(rich)for(int i=0;i<parts.length();i++)if(inlineImage(parts.optJSONObject(i)))inline++;
        if(!archive&&videoTitle==null&&m instanceof Main reader&&inline==0&&images&&Pictures.has(item)&&(!hasLayout()||rich)){
            m.add(this,reader.picture(item,1000),-1,m.dp(188),0);m.gap(this,16);
        }
        if(!rich){plain();return;}
        SpannableStringBuilder out=new SpannableStringBuilder();
        int count=0;
        for(int i=0;i<parts.length();i++){
            JSONObject part=parts.optJSONObject(i);if(part==null)continue;
            if(part.has("image")){
                if(!images||!inlineImage(part))continue;
                if(videoTitle!=null&&count==0)VideoPoster.promoteLinks(videoTitle,out);
                paragraph(out);
                String path=archive?part.optString("src"):part.optBoolean("cover")?Pictures.coverPath(item):
                        "items/"+item.optString("id")+"/images/"+item.optInt("revision")+"/"+part.optInt("image");
                addView(new ArticlePicture(m,path,++count,inline,part.optString("alt"),archive),new LayoutParams(-1,-2));
                continue;
            }
            String value=part.optString("text");if(value.isEmpty())continue;
            if(out.length()>0&&part.has("break"))out.append(part.optInt("break")==1?"\n":"\n\n");
            int start=out.length();out.append(value);
            if(part.optBoolean("heading")){
                ReadingStyle.span(out,start,new RelativeSizeSpan(1.18f));
                ReadingStyle.span(out,start,new ForegroundColorSpan(Main.GREEN));
            }
            if(part.optBoolean("b")||part.optBoolean("heading"))ReadingStyle.span(out,start,new StyleSpan(Typeface.BOLD));
            if(part.optBoolean("i"))ReadingStyle.span(out,start,new StyleSpan(Typeface.ITALIC));
            if(part.optBoolean("code")||part.optBoolean("pre")){
                ReadingStyle.span(out,start,new TypefaceSpan("monospace"));
                ReadingStyle.span(out,start,new BackgroundColorSpan(0xffe8efec));
                ReadingStyle.span(out,start,new RelativeSizeSpan(.9f));
            }
            if(part.optBoolean("quote")){
                ReadingStyle.span(out,start,new QuoteSpan(Main.GREEN));
                ReadingStyle.span(out,start,new ForegroundColorSpan(Main.MUTED));
            }
            if(part.optBoolean("caption"))ReadingStyle.span(out,start,new RelativeSizeSpan(.86f));
            String url=part.optString("link");
            String host=ArticleLinks.host(url);
            if(host!=null)ReadingStyle.span(out,start,new ClickableSpan(){
                @Override public void onClick(View widget){
                    new android.app.AlertDialog.Builder(m).setTitle("打开正文链接？")
                            .setMessage(host+"\n\n"+url).setNegativeButton("取消",null)
                            .setPositiveButton("打开",(d,n)->Original.open(m,url)).show();
                }
            });
        }
        if(videoTitle!=null&&count==0)VideoPoster.promoteLinks(videoTitle,out);
        paragraph(out);
        if(getChildCount()==before){
            if(videoTitle==null&&!images&&inline>0)addView(m.text("已隐藏 "+inline+" 张配图，可在阅读设置中开启。",15,Main.MUTED,false));
            else plain();
        }
        post(this::visibleImages);
    }
    void visibleImages(){
        if(!isAttachedToWindow())return;
        int y=scroll.getScrollY()-getTop(),h=scroll.getHeight();
        if(h<=0)return;
        for(int i=0;i<getChildCount();i++)if(getChildAt(i) instanceof ArticlePicture p){
            if(p.getBottom()>y-h/2&&p.getTop()<y+h+h/2)p.fetch();
            else if(p.getBottom()<y-2*h||p.getTop()>y+3*h)p.release();
        }
    }
    int anchor(){
        int y=scroll.getScrollY()-getTop(),total=0,picture=0;
        for(int i=0;i<getChildCount();i++){
            View child=getChildAt(i);
            if(child instanceof ArticlePicture){
                picture++;
                if(y>=child.getTop()&&y<child.getBottom()){
                    // 原有低位字符锚点供切回纯文字使用，另存 7 位图号和 5 位相对位置。
                    int fraction=(y-child.getTop())*32/child.getHeight();
                    return (1<<30)|(picture<<23)|(fraction<<18)|Math.min(total,0x3ffff);
                }
            }
            if(child.getTop()>=y)break;
            if(!(child instanceof TextView t))continue;
            Layout layout=t.getLayout();if(layout==null)continue;
            if(y>=child.getBottom()){total+=ReadingPosition.count(t.getText(),t.length());continue;}
            int local=y-child.getTop()-t.getTotalPaddingTop();
            int line=layout.getLineForVertical(local);
            if(line+1<layout.getLineCount()&&layout.getLineBottom(line)-local<(layout.getLineBottom(line)-layout.getLineTop(line))/2)line++;
            return total+ReadingPosition.count(t.getText(),layout.getLineStart(line));
        }
        return total;
    }
    void restore(int anchor,int fallback){
        getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            @Override public boolean onPreDraw(){
                getViewTreeObserver().removeOnPreDrawListener(this);
                int left=anchor,y=fallback;
                if((anchor&(1<<30))!=0){
                    int picture=(anchor>>>23)&127;
                    left=anchor&0x3ffff;
                    for(int i=0;i<getChildCount();i++)if(getChildAt(i) instanceof ArticlePicture p&&--picture==0){
                        y=getTop()+p.getTop()+(p.getHeight()*((anchor>>>18)&31))/32;
                        left=0;break;
                    }
                }
                for(int i=0;left>0&&i<getChildCount();i++){
                    if(!(getChildAt(i) instanceof TextView t)||t.getLayout()==null)continue;
                    int size=ReadingPosition.count(t.getText(),t.length());
                    if(size<left){left-=size;continue;}
                    Layout layout=t.getLayout();
                    y=getTop()+t.getTop()+t.getTotalPaddingTop()+
                        layout.getLineTop(layout.getLineForOffset(ReadingPosition.offset(t.getText(),left)));
                    break;
                }
                scroll.scrollTo(0,y);visibleImages();return true;
            }
        });
    }
}
