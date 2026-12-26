package cn.shiye.reader;

import android.app.AlertDialog;
import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.*;
import android.widget.*;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** 接续 PersonalCheck 的空白实验账号，只操作刚撤销的 Sample，不复制密钥。 */
final class GrantUiCheck {
    private GrantUiCheck(){}

    static void check(Instrumentation runner,Main m,Hub h,String sample) throws Exception {
        if(!"cn.shiye.reader.lab".equals(m.getPackageName())||sample==null||sample.length()<16||m.hub!=h)
            throw new AssertionError("lab account required");
        String session=h.generation();
        JSONObject first=h.call("self/grants","GET",null,session);
        if(!first.optBoolean("management"))return;
        if(first.getJSONArray("site_channels").length()!=0)throw new AssertionError("empty lab required");
        String id=verify(first,"revoked").getString("id");
        ui(runner,()->AgentPage.show(m));
        ui(runner,()->{
            if(SourceFormCheck.find(m.screen,"重新授权")!=null)throw new AssertionError("revoked not collapsed");
            press(m.screen,"展开已撤销（1）");
        });
        capture(runner,m,"revoked");
        submit(runner,m,sample,"重新授权");
        ui(runner,()->{
            AlertDialog offer=m.sessionDialog;
            if(offer==null||!offer.isShowing()||
                    (offer.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)==0||
                    SourceFormCheck.find(offer.getWindow().getDecorView(),"复制给 Agent")==null)
                throw new AssertionError("missing secure configuration");
            offer.dismiss();
        });
        JSONObject active=verify(h.call("self/grants","GET",null,session),"active");
        if(!id.equals(active.getString("id"))||!active.getBoolean("widget")||active.getInt("remind_hours")!=48)
            throw new AssertionError("reauthorized defaults");
        submit(runner,m,sample,"超期提醒");
        capture(runner,m,"settings");
        submit(runner,m,sample,"暂停");
        JSONObject paused=verify(h.call("self/grants","GET",null,session),"paused");
        if(paused.getInt("remind_hours")!=24||paused.getBoolean("active"))throw new AssertionError("pause");
        submit(runner,m,sample,"恢复");
        verify(h.call("self/grants","GET",null,session),"active");
        ui(runner,()->{
            press(m.screen,"更多");
            press(m.screen,"撤销授权");
            m.sessionDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        verify(h.call("self/grants","GET",null,session),"revoked");
        ui(runner,()->{m.tab=0;m.home();});
    }

    static void mixed(Instrumentation runner,Main m,Hub h)throws Exception{
        JSONObject view=h.get("self/grants");
        if(!view.getBoolean("delivery_controls")||view.getJSONArray("site_channels").length()!=2||
                view.getJSONArray("grants").length()!=2)throw new AssertionError("missing channels");
        ui(runner,()->AgentPage.show(m));
        ui(runner,()->{
            for(String title:new String[]{"Hermes · 选题","Hermes · AI 项目发现","TeleAgent · 每日选题","TeleAgent · AI 项目发现"})
                if(SourceFormCheck.find(m.screen,title)==null)throw new AssertionError("unified list "+title);
        });
        capture(runner,m,"mixed");
        ui(runner,()->{
            View site=(View)SourceFormCheck.find(m.screen,"Hermes · 选题").getParent();
            press(site,"更多");
            if(SourceFormCheck.find(site,"撤销授权")!=null||SourceFormCheck.find(site,"更换密钥")!=null)
                throw new AssertionError("site credentials");
        });
        capture(runner,m,"site");
        ui(runner,()->{
            View site=(View)SourceFormCheck.find(m.screen,"Hermes · 选题").getParent();
            press(site,"关闭桌面展示");
            m.sessionDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        org.json.JSONArray sites=h.get("self/grants").getJSONArray("site_channels");
        for(int i=0;i<sites.length();i++){
            JSONObject r=sites.getJSONObject(i);
            if(r.getBoolean("widget")==r.getString("name").equals("Hermes · 选题"))throw new AssertionError("wrong site preference");
        }
        ui(runner,()->{
            View site=(View)SourceFormCheck.find(m.screen,"Hermes · 选题").getParent();
            press(site,"更多");
            press(site,"编辑来源");
        });
        ui(runner,()->{
            if(m.sessionDialog==null||!m.sessionDialog.isShowing())throw new AssertionError("source editor");
            m.sessionDialog.dismiss();
        });
    }

    private static JSONObject verify(JSONObject data,String state) throws Exception {
        if(data.getJSONArray("grants").length()!=1)throw new AssertionError("single grant required");
        JSONObject row=data.getJSONArray("grants").getJSONObject(0);
        if(!"Sample".equals(row.getString("name"))||!state.equals(row.getString("state"))||
                row.has("key")||row.getInt("article_count")!=0||row.getLong("last_delivery")!=0)
            throw new AssertionError("grant state "+state);
        return row;
    }
    private static void submit(Instrumentation runner,Main m,String sample,String label) throws Exception {
        ui(runner,()->{
            if(!"重新授权".equals(label))press(m.screen,"更多");
            press(m.screen,label);
            AlertDialog dialog=m.sessionDialog;
            View root=dialog.getWindow().getDecorView();
            if("超期提醒".equals(label)){
                RadioButton choice=(RadioButton)SourceFormCheck.find(root,"24 小时");
                choice.performClick();
                if(!choice.isChecked())throw new AssertionError("reminder selection");
            }
            Button ok=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            ok.performClick();
            EditText field=password(root);
            if(!dialog.isShowing()||field==null||field.getError()==null||field.isSaveEnabled())
                throw new AssertionError("password required");
            field.setText(sample);ok.performClick();
            if(field.length()!=0)throw new AssertionError("password retained");
        });
    }
    private static EditText password(View view){
        if(view instanceof EditText field&&"当前密码".equals(field.getHint()))return field;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            EditText field=password(group.getChildAt(i));
            if(field!=null)return field;
        }
        return null;
    }
    private static void press(View root,String label){
        TextView button=SourceFormCheck.find(root,label);
        if(button==null||!button.isShown()||!button.isEnabled()||!button.performClick())
            throw new AssertionError("missing control "+label);
    }
    private static void ui(Instrumentation runner,Runnable action) throws Exception {
        Throwable[] error=new Throwable[1];
        runner.runOnMainSync(()->{try{action.run();}catch(Throwable t){error[0]=t;}});
        if(error[0]!=null)throw new AssertionError("grant ui",error[0]);
        Hub.IO.submit(()->{}).get(40,TimeUnit.SECONDS);
        runner.waitForIdleSync();
    }
    private static void capture(Instrumentation runner,Main m,String name) throws Exception {
        Bitmap[] image=new Bitmap[1];
        ui(runner,()->{
            if(m.sessionDialog!=null||!"agent".equals(m.page))throw new AssertionError("unsafe capture");
            image[0]=Bitmap.createBitmap(m.screen.getWidth(),m.screen.getHeight(),Bitmap.Config.ARGB_8888);
            m.screen.draw(new Canvas(image[0]));
        });
        try(FileOutputStream out=m.openFileOutput("grant-"+name+".png",Main.MODE_PRIVATE)){
            if(!image[0].compress(Bitmap.CompressFormat.PNG,100,out))throw new AssertionError("capture");
        }finally{image[0].recycle();}
    }
}
