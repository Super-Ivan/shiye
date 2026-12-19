package cn.shiye.reader;
import android.view.View;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.*;
import android.text.style.*;
import android.view.Gravity;
import android.widget.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 用原生文本样式处理可读结构，正文和缓存都保留原值。 */
final class ReadingStyle {
    private static final Pattern HEADER=Pattern.compile("^(#{1,6})[ \\t]+(.+)$");
    private static final Pattern BULLET=Pattern.compile("^[-+*•][ \\t]+(.+)$");
    private static final Pattern NUMBER=Pattern.compile("^[0-9]{1,3}[.)、][ \\t]*\\S.*");
    private static final Pattern INLINE=Pattern.compile("\\*\\*([^*\\n]{1,500})\\*\\*|\u0060([^\u0060\\n]{1,500})\u0060");
    private static final int[] SIZES={15,17,18,20,22,24};
    private static final float[] HEIGHT={1.12f,1.30f,1.50f};
    private static final int FLAGS=Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;

    static String preview(String value){
        return INLINE.matcher(value.replaceAll("(?m)^#{1,6}[ \\t]+","")).replaceAll("$1$2").replaceAll("\\s+"," ").trim();
    }
    static void span(SpannableStringBuilder out,int begin,Object style){
        if(begin<out.length())out.setSpan(style,begin,out.length(),FLAGS);
    }
    static void inline(SpannableStringBuilder out,String line){
        Matcher matcher=INLINE.matcher(line);
        int from=0;
        while(matcher.find()){
            out.append(line,from,matcher.start());
            int start=out.length();
            if(matcher.group(1)!=null){
                out.append(matcher.group(1));span(out,start,new StyleSpan(Typeface.BOLD));
            }else{
                out.append(matcher.group(2));span(out,start,new TypefaceSpan("monospace"));
                span(out,start,new BackgroundColorSpan(0xffe6eeea));
            }
            from=matcher.end();
        }
        out.append(line,from,line.length());
    }
    static String paragraph(String line){
        if(line.length()<200||line.contains("**")||line.indexOf(96)>=0||line.contains("://"))return line;
        StringBuilder result=new StringBuilder(line.length()+16);
        int begin=0;
        for(int i=0;i<line.length()-40;i++){
            if(i-begin<95||"。！？".indexOf(line.charAt(i))<0)continue;
            while(i+1<line.length()&&"。！？’”」』）".indexOf(line.charAt(i+1))>=0)i++;
            result.append(line,begin,i+1).append("\n\n");
            begin=i+1;
        }
        return result.append(line,begin,line.length()).toString();
    }
    static CharSequence format(String raw,int indent){
        String[] lines=raw.replace("\r\n","\n").replace('\r','\n').split("\n",-1);
        if(lines.length>3000)return raw;
        SpannableStringBuilder out=new SpannableStringBuilder();
        boolean blank=false,lastList=false,fenced=false,afterCode=false;
        for(String original:lines){
            String line=original.trim();
            if(line.startsWith("\u0060\u0060\u0060")){
                fenced=!fenced;afterCode=!fenced;blank=true;continue;
            }
            if(fenced){
                if(out.length()!=0)out.append('\n');
                int start=out.length();
                out.append(original);
                span(out,start,new TypefaceSpan("monospace"));
                span(out,start,new BackgroundColorSpan(0xffe9f0eb));
                span(out,start,new RelativeSizeSpan(.9f));continue;
            }
            if(line.isEmpty()){blank=true;continue;}
            Matcher heading=HEADER.matcher(line),bullet=BULLET.matcher(line);
            boolean h=heading.matches(),b=bullet.matches(),number=NUMBER.matcher(line).matches();
            boolean quote=line.startsWith("> "),list=b||number;
            if(out.length()>0){
                out.append('\n');
                if(blank||h||afterCode||!(list&&lastList)){
                    int pos=out.length();out.append('\n');
                    span(out,pos,new RelativeSizeSpan(h?.64f:.32f));
                }
            }
            int start=out.length();
            if(b)out.append("•  ");
            if(!h&&!list&&!quote&&line.length()>=200){
                for(String section:paragraph(line).split("\n\n")){
                    if(out.length()>start){
                        out.append('\n');int pos=out.length();out.append('\n');
                        span(out,pos,new RelativeSizeSpan(.32f));
                    }
                    inline(out,section);
                }
            }else inline(out,h?heading.group(2):b?bullet.group(1):quote?line.substring(2):line);
            if(h){
                span(out,start,new RelativeSizeSpan(heading.group(1).length()<=2?1.20f:1.08f));
                span(out,start,new StyleSpan(Typeface.BOLD));
            }
            if(list)span(out,start,new LeadingMarginSpan.Standard(0,indent));
            if(quote){
                span(out,start,new LeadingMarginSpan.Standard(indent));
                span(out,start,new ForegroundColorSpan(Main.MUTED));
                span(out,start,new QuoteSpan(Main.GREEN));
            }
            blank=false;lastList=list;afterCode=false;
        }
        return out.length()>0?out:raw;
    }
    static int option(ReaderActivity m,String name,int initial,int size){
        return Math.min(size-1,Math.max(0,m.hub.prefs.getInt(name,initial)));
    }
    static void apply(ReaderActivity m,TextView view,String raw){
        int size=option(m,"readingSize",2,SIZES.length);
        int lines=option(m,"readingHeight",1,HEIGHT.length);
        view.setTextSize(SIZES[size]);
        view.setLineSpacing(0,HEIGHT[lines]);
        view.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        view.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        view.setText(m.hub.prefs.getBoolean("plainText",false)?raw:format(raw,Math.round(view.getTextSize())));
        view.setTextIsSelectable(true);
    }
    static void panel(ReaderActivity m,RichArticle article,ScrollView scroll){
        LinearLayout body=m.box(false);m.pad(body,18,8);
        ScrollView scroller=new ScrollView(m);scroller.addView(body);
        TextView preview=m.text("清晨，沿着河岸慢慢走。\n每一段文字，都有自己的节奏。",18,Main.INK,false);
        m.pad(preview,12,12);preview.setBackground(m.round(Main.MINT,12));body.addView(preview);
        int[] choice={option(m,"readingSize",2,SIZES.length),option(m,"readingHeight",1,HEIGHT.length)};
        TextView size=m.text("",16,Main.INK,true);size.setGravity(Gravity.CENTER);
        TextView[] height=new TextView[3];
        LinearLayout bar=m.box(true),controls=m.box(true);
        String[] names={"紧凑","舒适","宽松"};
        Runnable draw=()->{
            size.setText(SIZES[choice[0]]+" sp");
            preview.setTextSize(SIZES[choice[0]]);
            preview.setLineSpacing(0,HEIGHT[choice[1]]);
            for(int i=0;i<3;i++){
                height[i].setSelected(i==choice[1]);
                height[i].setBackground(m.round(i==choice[1]?Main.MINT:Main.PAPER,10));
            }
        };
        m.gap(body,14);body.addView(m.text("正文字号",14,Main.MUTED,true));
        m.fill(bar,m.action("A−",()->{choice[0]=Math.max(0,choice[0]-1);draw.run();}));
        m.fill(bar,size);
        m.fill(bar,m.action("A＋",()->{choice[0]=Math.min(SIZES.length-1,choice[0]+1);draw.run();}));body.addView(bar);
        body.addView(m.text("行距",14,Main.MUTED,true));
        for(int i=0;i<3;i++){
            int pos=i;
            height[i]=m.action(names[i],()->{choice[1]=pos;draw.run();});
            m.pad(height[i],2,5);m.fill(controls,height[i]);
        }
        body.addView(controls);m.gap(body,10);
        CheckBox rich=new CheckBox(m);rich.setText("图文模式");rich.setTextColor(Main.INK);
        rich.setChecked(article.hasLayout()&&m.hub.prefs.getBoolean("richText",true));
        if(article.hasLayout())body.addView(rich);
        CheckBox plain=new CheckBox(m);plain.setText("保留正文原始符号与换行");plain.setTextColor(Main.INK);
        plain.setChecked(m.hub.prefs.getBoolean("plainText",false));body.addView(plain);
        plain.setVisibility(rich.isChecked()?View.GONE:View.VISIBLE);
        rich.setOnCheckedChangeListener((view,on)->plain.setVisibility(on?View.GONE:View.VISIBLE));
        draw.run();
        AlertDialog d=new AlertDialog.Builder(m).setTitle("阅读排版").setView(scroller)
            .setPositiveButton("应用",(dialog,i)->{
                int top=scroll.getScrollY();
                int anchor=article.anchor();
                android.content.SharedPreferences.Editor editor=m.hub.prefs.edit();
                if(article.hasLayout())editor.putBoolean("richText",rich.isChecked());
                editor.putInt("readingSize",choice[0]).putInt("readingHeight",choice[1])
                    .putBoolean("plainText",plain.isChecked()).apply();
                article.render();article.restore(anchor,top);
            }).setNegativeButton("取消",null).setNeutralButton("恢复默认",null).show();
        d.getButton(-3).setOnClickListener(v->{choice[0]=2;choice[1]=1;rich.setChecked(article.hasLayout());plain.setChecked(false);draw.run();});
    }
}
