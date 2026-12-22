package cn.shiye.reader;

import java.util.ArrayList;
import java.util.List;

/** 仅为译文面板分段，原文和阅读锚点不参与改写。 */
final class TranslationText {
    static final int MAX=12000, PART=700, COUNT=48;
    final List<String> parts=new ArrayList<>();
    final String sample;
    final boolean limited;

    static boolean chinese(String tag){
        return "zh".equals(tag)||tag.startsWith("zh-")||"yue".equals(tag);
    }

    static boolean mostlyHan(String s){
        int han=0,letters=0;
        for(int i=0;i<s.length();){
            int c=s.codePointAt(i);
            i+=Character.charCount(c);
            if(!Character.isLetter(c))continue;
            Character.UnicodeScript script=Character.UnicodeScript.of(c);
            if(script==Character.UnicodeScript.HIRAGANA||script==Character.UnicodeScript.KATAKANA
                    ||script==Character.UnicodeScript.HANGUL)return false;
            if(script==Character.UnicodeScript.HAN)han++;
            letters++;
        }
        return letters>0&&han*3>=letters*2;
    }

    private static int end(String s,int limit){
        if(s.length()<=limit)return s.length();
        if(Character.isHighSurrogate(s.charAt(limit-1)))limit--;
        return limit;
    }

    TranslationText(String title,String body){
        String text=title.substring(0,end(title,PART))+"\n"+body.substring(0,end(body,MAX));
        boolean truncated=text.length()>MAX||title.length()>PART;
        text=text.substring(0,end(text,MAX));
        StringBuilder input=new StringBuilder();
        lines:for(String line:text.split("[\\r\\n]+")){
            line=line.trim();
            if(line.isEmpty()||mostlyHan(line)||line.matches("https?://\\S+"))continue;
            while(!line.isEmpty()){
                if(parts.size()==COUNT){truncated=true;break lines;}
                int at=end(line,PART);
                if(at<line.length()){
                    for(int i=at-1;i>PART/2;i--){
                        if(Character.isWhitespace(line.charAt(i))||"。！？".indexOf(line.charAt(i))>=0){
                            at=i+1;break;
                        }
                    }
                }
                String part=line.substring(0,at).trim();
                parts.add(part);
                if(input.length()<500)input.append(part).append(' ');
                line=line.substring(at).trim();
            }
        }
        limited=truncated;
        String value=input.toString().trim();
        sample=value.substring(0,end(value,500));
    }
}
