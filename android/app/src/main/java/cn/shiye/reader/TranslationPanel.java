package cn.shiye.reader;

import android.app.AlertDialog;
import android.view.View;
import android.widget.*;
import com.google.android.gms.tasks.Task;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.languageid.LanguageIdentification;
import com.google.mlkit.nl.languageid.LanguageIdentifier;
import com.google.mlkit.nl.translate.*;
import java.lang.ref.WeakReference;
import java.util.Locale;
import org.json.JSONObject;

/** 译文仅保留在本页。原文、链接和配图仍由 RichArticle 负责。 */
final class TranslationPanel extends LinearLayout {
    private static final String AUTO="translateToChinese";
    private static final String NOTICE="Google ML Kit 在本机识别语言并翻译成中文，原文不上传。"
        +"首次使用某种语言时仅通过 Wi-Fi 下载所需模型，每个约 30 MB，下载后可离线使用。"
        +"SDK 会向 Google 发送设备和应用信息、识别出的语言、翻译语种、使用情况及性能诊断指标，"
        +"并使用 Firebase 安装标识进行远程配置诊断。"
        +"机器翻译可能有误，请以原文为准。";
    private static final String ACTION="翻译成中文 · Translate with Google";
    private final Main m;
    private final int version;
    private final String session,title,raw;
    private final TextView button,status;
    private final LinearLayout output;
    private TranslationText text;
    private LanguageIdentifier identifier;
    private Translator translator;
    private String language;
    private int epoch,index;
    private boolean running;
    private final Runnable timeout=()->fail("等待超时，请检查 Wi-Fi 和模型下载条件后重试。");

    static void attach(Main m,LinearLayout body,JSONObject x,String raw){
        String title=x.optString("title");
        if(raw.startsWith("此订阅只提供标题")||title.equals(raw))raw="";
        if(new TranslationText(title,raw).sample.isEmpty())return;
        TranslationPanel panel=new TranslationPanel(m,title,raw);
        body.addView(panel);
        if(m.hub.prefs.getBoolean(AUTO,false))panel.post(()->{
            if(panel.current()&&m.hub.prefs.getBoolean(AUTO,false))panel.start(true);
        });
    }

    static void settings(Main m){options(m,null);}

    private static void options(Main m,TranslationPanel panel){
        String session=m.hub.generation();
        int version=m.version;
        CheckBox auto=new CheckBox(m);
        auto.setText("打开外文文章时自动翻译为中文");
        auto.setTextColor(Main.INK);
        auto.setChecked(m.hub.prefs.getBoolean(AUTO,false));
        LinearLayout form=m.box(false);m.pad(form,22,10);
        form.addView(m.text(NOTICE,15,Main.INK,false));m.gap(form,12);
        form.addView(auto);
        form.addView(m.text("仅用于当前登录。关闭后停止自动翻译，已下载的模型仍保留在设备上。",13,Main.MUTED,false));
        ScrollView scroll=new ScrollView(m);scroll.addView(form);
        AlertDialog.Builder builder=new AlertDialog.Builder(m).setTitle("端侧翻译").setView(scroll)
            .setNegativeButton("取消",null);
        Runnable save=()->{
            synchronized(Hub.class){
                if(!session.isEmpty()&&session.equals(m.hub.generation())&&version==m.version)
                    m.hub.prefs.edit().putBoolean(AUTO,auto.isChecked()).apply();
            }
        };
        if(panel==null)builder.setPositiveButton("保存",(d,i)->save.run());
        else builder.setPositiveButton("Translate with Google",(d,i)->{
            save.run();
            if(panel.current())panel.start(false);
        });
        AlertDialog dialog=builder.create();
        dialog.setOnDismissListener(d->{if(m.sessionDialog==dialog)m.sessionDialog=null;});
        m.sessionDialog=dialog;dialog.show();
    }

    private TranslationPanel(Main main,String heading,String body){
        super(main);m=main;session=m.hub.generation();version=m.version;
        title=heading;raw=body;
        setOrientation(VERTICAL);
        button=m.action(ACTION,this::toggle);
        button.setBackground(m.round(Main.MINT,12));
        addView(button);
        status=m.text("",13,Main.MUTED,false);m.pad(status,4,8);
        status.setVisibility(GONE);addView(status);
        output=m.box(false);addView(output);m.gap(this,12);
    }

    private boolean current(){
        return isAttachedToWindow()&&!m.isDestroyed()&&!m.isFinishing()&&version==m.version
            &&!session.isEmpty()&&session.equals(m.hub.generation());
    }

    private void toggle(){
        if(!current())return;
        if(running){fail("已停止翻译，原文保留在下方。");return;}
        if(index>0){
            boolean hide=output.getVisibility()==VISIBLE;
            output.setVisibility(hide?GONE:VISIBLE);
            button.setText(hide?"展开双语对照":"收起双语对照");
        }else options(m,this);
    }

    private void release(){
        epoch++;running=false;removeCallbacks(timeout);
        if(identifier!=null){identifier.close();identifier=null;}
        if(translator!=null){translator.close();translator=null;}
    }

    @Override protected void onDetachedFromWindow(){
        release();output.removeAllViews();text=null;
        super.onDetachedFromWindow();
    }

    private void fail(String reason){
        release();index=0;output.removeAllViews();
        status.setText(reason);button.setText(ACTION);
    }

    private interface Next<T>{void run(TranslationPanel panel,T value);}

    // 模型下载可能在离开页面后才完成。回调只持弱引用，且重新核对页面和登录。
    private <T> void await(Task<T> task,String error,Next<T> next){
        int request=epoch;
        WeakReference<TranslationPanel> ref=new WeakReference<>(this);
        removeCallbacks(timeout);postDelayed(timeout,90000);
        task.addOnCompleteListener(result->{
            TranslationPanel p=ref.get();
            if(p==null||request!=p.epoch)return;
            if(!p.current()){p.release();return;}
            if(!result.isSuccessful()){p.fail(error);return;}
            try{next.run(p,result.getResult());}
            catch(RuntimeException e){p.fail("本机翻译暂不可用，请阅读下方原文。");}
        });
    }

    private void start(boolean automatic){
        if(!current()||running)return;
        text=new TranslationText(title,raw);
        if(text.sample.isEmpty()){
            if(automatic)setVisibility(GONE);
            else{
                status.setVisibility(VISIBLE);
                status.setText("未找到可翻译的外文段落。");
            }
            return;
        }
        running=true;index=0;
        status.setVisibility(VISIBLE);status.setText("正在本机识别语言…");
        button.setText("停止翻译");
        try{
            identifier=LanguageIdentification.getClient();
            await(identifier.identifyLanguage(text.sample),"语言识别失败，请阅读下方原文。",TranslationPanel::identified);
        }catch(RuntimeException e){fail("本机语言识别暂不可用，请阅读下方原文。");}
    }

    private void identified(String tag){
        identifier.close();identifier=null;
        String source=TranslateLanguage.fromLanguageTag(tag);
        if(TranslationText.chinese(tag)||TranslateLanguage.CHINESE.equals(source)){
            fail("已识别为中文，无需翻译。");return;
        }
        if("und".equals(tag)||source==null){fail("无法确定语言或暂不支持该语种，请阅读下方原文。");return;}
        language=Locale.forLanguageTag(tag).getDisplayLanguage(Locale.CHINESE);
        translator=Translation.getClient(new TranslatorOptions.Builder()
            .setSourceLanguage(source).setTargetLanguage(TranslateLanguage.CHINESE).build());
        status.setText(language+" → 中文 · 准备模型，首次下载需要 Wi-Fi…");
        await(translator.downloadModelIfNeeded(new DownloadConditions.Builder().requireWifi().build()),
            "模型暂不可用。请连接 Wi-Fi 并检查可用存储空间后重试。",(p,ignored)->p.translateNext());
    }

    private void translateNext(){
        if(index==text.parts.size()){
            release();
            status.setText(language+" → 中文 · 机器翻译仅供参考。"+(text.limited?"长文仅翻译前 12000 字以内、最多 48 段。":""));
            boolean expanded=getParent() instanceof View body&&body.getParent() instanceof ScrollView scroll
                &&scroll.getScrollY()<=getTop();
            output.setVisibility(expanded?VISIBLE:GONE);
            button.setText(expanded?"收起双语对照":"展开双语对照");
            return;
        }
        status.setText("正在本机翻译 · "+(index+1)+" / "+text.parts.size());
        await(translator.translate(text.parts.get(index)),"翻译未完成，请重试或直接阅读下方原文。",TranslationPanel::translated);
    }

    private void translated(String value){
        if(value.trim().isEmpty()){fail("未取得译文，请阅读下方原文。");return;}
        output.setVisibility(GONE);
        TextView original=m.text(text.parts.get(index),16,Main.MUTED,false);
        original.setTextIsSelectable(true);output.addView(original);m.gap(output,6);
        TextView chinese=m.text(value,18,Main.INK,false);
        chinese.setTextIsSelectable(true);output.addView(chinese);m.gap(output,8);
        ImageView badge=new ImageView(m);
        badge.setImageResource(R.drawable.google_translate_attribution);
        badge.setContentDescription("Powered by Google Translate");
        badge.setAdjustViewBounds(true);
        m.add(output,badge,Main.WRAP,Main.WRAP,0);
        m.gap(output,14);m.line(output);m.gap(output,14);
        index++;translateNext();
    }
}
