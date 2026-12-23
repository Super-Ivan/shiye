package cn.shiye.reader;

import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;

/** 视频列表和详情都使用通栏 16:9 画框。竖图完整显示，播放操作在画框之外。 */
final class VideoPoster extends ImageView {
    private VideoPoster(Main m){
        super(m);
        setBackground(m.round(0xff1b292b,12));
        setClipToOutline(true);
        setScaleType(ScaleType.FIT_CENTER);
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int w=MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(w,resolveSize(Math.round(w*9f/16),heightSpec));
    }

    static void addTo(Main m,LinearLayout parent,JSONObject item,boolean detail){
        VideoPoster poster=new VideoPoster(m);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        if(detail)lp.bottomMargin=m.dp(16);
        else lp.topMargin=m.dp(15);
        if(detail&&item.optString("url").startsWith("https://")){
            poster.setContentDescription("观看原视频");
            poster.setOnClickListener(v->m.openOriginal(item));
        }else poster.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(poster,lp);
        Pictures.show(poster,m.hub,item,detail?1000:900);
    }

    // 微博常用整段正文充当标题。优先提取完整的首个话题或首句。
    static String heading(JSONObject item,String field){
        String title=Main.titleOf(item).trim();
        if(!WeiboPost.matches(item))return title;
        String text=item.optString(field).trim();
        if(text.isEmpty()||ArticleLinks.placeholder(text))text=title;
        if(text.isEmpty()||ArticleLinks.placeholder(text))return "微博视频";
        if(!title.isEmpty()&&!ArticleLinks.placeholder(title)&&!WeiboPost.repeats(title,text))return title;
        int end=text.startsWith("#")?text.indexOf('#',1):-1;
        if(end>1&&end<=48)return text.substring(0,end+1);
        for(int i=0;i<Math.min(48,text.length());i++){
            if(i>0&&"。！？!?\n".indexOf(text.charAt(i))>=0)return text.substring(0,i+1).trim();
        }
        if(text.codePointCount(0,text.length())<=48)return text;
        int limit=text.offsetByCodePoints(0,40);
        for(int i=limit-1;i>=12;i--)
            if("，；,、 ".indexOf(text.charAt(i))>=0)return text.substring(0,i+1).trim();
        return text.substring(0,limit)+"…";
    }

    // 只移除已提升为标题的开头。忽略富文本分段引入的空格或换行。
    private static int prefix(CharSequence text,String heading){
        String title=heading.replaceFirst("(…+|\\.{3,})$","");
        int i=0,j=0;
        while(j<title.length()){
            char c=title.charAt(j++);
            if(Character.isWhitespace(c))continue;
            while(i<text.length()&&Character.isWhitespace(text.charAt(i)))i++;
            if(i>=text.length()||text.charAt(i++)!=c)return 0;
        }
        if(i==0)return 0;
        if(!title.equals(heading)&&text.toString().startsWith(heading))i=heading.length();
        if(i<text.length()&&title.equals(heading)&&Character.isLetterOrDigit(title.charAt(title.length()-1))
                &&Character.isLetterOrDigit(text.charAt(i)))return 0;
        while(i<text.length()&&Character.isWhitespace(text.charAt(i)))i++;
        return i;
    }

    static String remainder(String text,String title){
        return text.substring(prefix(text,title)).trim();
    }

    static void promoteLinks(TextView title,SpannableStringBuilder text){
        int cut=prefix(text,title.getText().toString());
        if(cut==0)return;
        ClickableSpan[] links=text.getSpans(0,cut,ClickableSpan.class);
        if(links.length>0){
            SpannableStringBuilder heading=new SpannableStringBuilder(text.toString().substring(0,cut).trim());
            for(ClickableSpan link:links){
                int start=text.getSpanStart(link),end=Math.min(text.getSpanEnd(link),heading.length());
                if(start>=0&&start<end)heading.setSpan(link,start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            title.setText(heading);
            title.setLinkTextColor(Main.INK);
            title.setTextIsSelectable(false);
            title.setMovementMethod(LinkMovementMethod.getInstance());
        }
        text.delete(0,cut);
    }
}
