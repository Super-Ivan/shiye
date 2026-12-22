package cn.shiye.reader;

/** 纯 Java 回归，只使用虚构文本，不初始化 SDK。 */
public final class TranslationCheck {
    public static void main(String[] args){run();}
    public static void run(){
        if(!TranslationText.chinese("zh-Hant")||!TranslationText.chinese("zh")
                ||TranslationText.chinese("ja"))throw new AssertionError("language tag");
        if(!TranslationText.mostlyHan("今天下雨了。")||TranslationText.mostlyHan("こんにちは世界")
                ||TranslationText.mostlyHan("한국어 예시")||TranslationText.mostlyHan("English sentence."))
            throw new AssertionError("script");
        TranslationText local=new TranslationText("中文标题","今天我们一起阅读。\nhttps://example.org/");
        if(!local.sample.isEmpty())throw new AssertionError("unnecessary model request");
        TranslationText pair=new TranslationText("示例","Hello there!\r\n\nAnother paragraph.\n中文示例");
        if(pair.parts.size()!=2||!pair.parts.get(0).equals("Hello there!")
                ||!pair.parts.get(1).equals("Another paragraph.")||pair.limited)throw new AssertionError("paragraphs");
        StringBuilder repeated=new StringBuilder();
        for(int i=0;i<15000;i++)repeated.append('x');
        repeated.insert(699,"🍎");
        TranslationText longText=new TranslationText("",repeated.toString());
        if(!longText.limited||longText.sample.length()>500)throw new AssertionError("long text");
        for(String part:longText.parts){
            if(part.length()>TranslationText.PART||Character.isHighSurrogate(part.charAt(part.length()-1))
                    ||Character.isLowSurrogate(part.charAt(0)))throw new AssertionError("split surrogate");
        }
        repeated.setLength(0);
        for(int i=0;i<60;i++)repeated.append("One.\n");
        TranslationText many=new TranslationText("",repeated.toString());
        if(!many.limited||many.parts.size()!=TranslationText.COUNT)throw new AssertionError("paragraph cap");
    }
}
