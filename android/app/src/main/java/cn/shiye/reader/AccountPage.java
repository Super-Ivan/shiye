package cn.shiye.reader;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import org.json.JSONObject;

import static cn.shiye.reader.ReaderActivity.*;

/** 本人操作只绑定打开页面时的会话。 */
abstract class AccountPage {
    final Main m;
    final Hub hub;
    final String session;
    final LinearLayout body;
    final TextView notice;
    final int version;
    boolean busy;

    AccountPage(Main screen,String page,String title){
        m=screen;hub=m.hub;session=hub.generation();
        m.begin(page);version=m.version;
        m.header(title,true);m.line(m.screen);
        ScrollView scroll=new ScrollView(m);
        body=m.box(false);m.pad(body,16,12);scroll.addView(body);
        m.add(m.screen,scroll,MATCH,0,1);
        notice=m.text("",14,GREEN,false);m.pad(notice,2,10);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        message("正在读取…",false);
    }

    boolean active(){
        return !m.isFinishing()&&!m.isDestroyed()&&version==m.version&&session.equals(hub.generation());
    }
    LinearLayout card(String title){
        LinearLayout panel=m.box(false);
        panel.setBackground(m.round(0xffffffff,16));m.pad(panel,16,16);body.addView(panel);
        if(!title.isEmpty())panel.addView(m.text(title,17,INK,true));
        return panel;
    }
    void details(LinearLayout panel,String text){
        m.gap(panel,7);panel.addView(m.text(text,14,MUTED,false));
    }
    void message(String note,boolean error){
        notice.setText(note);notice.setTextColor(error?RED:GREEN);
        notice.setVisibility(note.isEmpty()?View.GONE:View.VISIBLE);
    }
    void unavailable(Exception error,Runnable retry){
        busy=false;message(Hub.message(error),true);
        body.addView(m.action("重新加载",()->{if(active()&&!busy)retry.run();}));
    }
    EditText password(LinearLayout form){
        EditText field=m.edit("当前密码");
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);form.addView(field);
        return field;
    }
    EditText input(LinearLayout form,String hint){
        EditText field=m.edit(hint);field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        form.addView(field);return field;
    }
    AlertDialog dialog(String title,LinearLayout form,String submit,boolean destructive,Runnable clear){
        m.pad(form,20,12);ScrollView scroll=new ScrollView(m);scroll.addView(form);
        AlertDialog dialog=new AlertDialog.Builder(m).setTitle(title).setView(scroll)
                .setPositiveButton(submit,null).setNegativeButton("取消",null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d->{
            clear.run();
            if(m.sessionDialog==dialog)m.sessionDialog=null;
        });
        m.sessionDialog=dialog;dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(destructive?RED:GREEN);
        return dialog;
    }
    JSONObject request(String path,JSONObject data) throws Exception {
        return hub.call("self/"+path,data==null?"GET":"POST",data,session);
    }
}
