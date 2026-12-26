package cn.shiye.reader;

import android.app.AlertDialog;
import android.app.Instrumentation;
import android.view.*;
import android.widget.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.json.JSONObject;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipInputStream;

/** 仅在 ReaderCheck 刚创建的空白临时账号上运行。不复制密钥或操作系统文件选择器。 */
final class PersonalCheck {
    private PersonalCheck(){}

    static void check(Instrumentation runner,Main m,Hub h,String sample) throws Exception {
        if(sample==null||sample.length()<16||!m.getPackageName().equals("cn.shiye.reader.lab"))
            throw new AssertionError("test fixture required");
        String session=h.generation();
        ui(runner,m::connections);
        ui(runner,()->{
            View control=require(m.screen,"个人数据与配额");
            while(!control.isClickable()&&control.getParent() instanceof View)control=(View)control.getParent();
            if(!control.performClick())throw new AssertionError("data card");
        });
        ui(runner,()->{
            require(m.screen,"个人数据与配额");
            require(m.screen,"导出我的数据");
            require(m.screen,"注销账号").performClick();
            AlertDialog dialog=m.sessionDialog;
            EditText secret=(EditText)require(dialog.getWindow().getDecorView(),"当前密码");
            if(secret.isSaveEnabled()||secret.getImportantForAutofill()!=View.IMPORTANT_FOR_AUTOFILL_NO)
                throw new AssertionError("secret field");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            if(!dialog.isShowing())throw new AssertionError("closing without name");
            dialog.dismiss();
        });
        verifyExport(h,session,sample);
        ui(runner,m::sources);
        ui(runner,()->require(m.screen,"＋ 添加订阅").performClick());
        ui(runner,()->{
            require(m.sessionDialog.getWindow().getDecorView(),"Agent 投递").performClick();
            m.sessionDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        ui(runner,()->{
            require(m.screen,"创建授权").performClick();
            AlertDialog dialog=m.sessionDialog;
            View root=dialog.getWindow().getDecorView();
            ((EditText)require(root,"栏目名称，例如每日科技简报")).setText("Sample");
            ((EditText)require(root,"当前密码")).setText(sample);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        ui(runner,()->{
            if(m.sessionDialog==null||!m.sessionDialog.isShowing())
                throw new AssertionError("missing grant");
            require(m.sessionDialog.getWindow().getDecorView(),"复制给 Agent");
            if((m.sessionDialog.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)==0)
                throw new AssertionError("grant privacy");
            m.sessionDialog.dismiss();
        });
        JSONObject row=only(h,session);
        if(!row.getBoolean("active")||!row.getBoolean("widget"))throw new AssertionError("new grant scope");
        verify(runner,m,sample,"更换密钥");
        ui(runner,()->{
            if(m.sessionDialog==null||!m.sessionDialog.isShowing())throw new AssertionError("missing rotation");
            m.sessionDialog.dismiss();
        });
        if(!row.getString("id").equals(only(h,session).getString("id")))throw new AssertionError("grant identity");
        verify(runner,m,sample,"关闭桌面展示");
        if(only(h,session).getBoolean("widget"))throw new AssertionError("hide widget");
        verify(runner,m,sample,"允许桌面展示");
        if(!only(h,session).getBoolean("widget"))throw new AssertionError("grant widget");
        verify(runner,m,sample,"撤销授权");
        JSONObject revoked=only(h,session);
        if(revoked.getBoolean("active")||revoked.getBoolean("widget"))throw new AssertionError("revocation");
        if(h.prefs.getAll().toString().contains(sample))throw new AssertionError("stored password");
        ui(runner,()->{m.tab=0;m.home();});
    }

    private static void verifyExport(Hub hub,String session,String sample) throws Exception {
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        hub.exportData(session,sample,output);
        byte[] archive=output.toByteArray();
        if(archive.length<22||archive[archive.length-22]!='P'||archive[archive.length-21]!='K'||
                archive[archive.length-20]!=5||archive[archive.length-19]!=6||
                archive[archive.length-12]!=3)throw new AssertionError("incomplete ZIP");
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(archive))){
            if(!"subscriptions.json".equals(zip.getNextEntry().getName()))
                throw new AssertionError("missing subscriptions");
            ByteArrayOutputStream body=new ByteArrayOutputStream();
            byte[] buf=new byte[512];
            for(int count;(count=zip.read(buf))!=-1;)body.write(buf,0,count);
            if(!hub.account().equals(new JSONObject(body.toString("UTF-8")).getString("user")))
                throw new AssertionError("wrong account");
            if(!"subscriptions.opml".equals(zip.getNextEntry().getName())||
                    !"articles.jsonl".equals(zip.getNextEntry().getName()))throw new AssertionError("missing data");
        }
    }
    private static JSONObject only(Hub hub,String session) throws Exception {
        var rows=hub.call("self/grants","GET",null,session).getJSONArray("grants");
        if(rows.length()!=1||rows.getJSONObject(0).has("key"))throw new AssertionError("grant list");
        return rows.getJSONObject(0);
    }
    private static void verify(Instrumentation runner,Main m,String sample,String action) throws Exception {
        ui(runner,()->{
            require(m.screen,"更多").performClick();
            require(m.screen,action).performClick();
            AlertDialog dialog=m.sessionDialog;
            if("更换密钥".equals(action))((EditText)require(dialog.getWindow().getDecorView(),"当前密码")).setText(sample);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
    }
    // 仅在空白模拟器使用回环服务器和临时账号。
    static String exit(Instrumentation runner,String cert,String sample,String scenario) throws Exception {
        Hub h=new Hub(runner.getTargetContext());
        if(h.paired()||h.saved.any()||cert==null||sample==null||sample.length()<16)
            throw new AssertionError("empty lab required");
        String base="https://127.0.0.1:19243";
        h.finishPair(h.prepareLogin(base,"bob",sample,cert,h.generation()));
        h.finishPair(h.prepareLogin(base,"alice",sample,cert,h.generation()));
        h.disableRoutes();
        Main m=(Main)runner.startActivitySync(new android.content.Intent(runner.getTargetContext(),Main.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        boolean close=scenario.startsWith("close");
        ui(runner,()->{if(close)PersonalPage.show(m);else m.connections();});
        boolean switchUser=scenario.endsWith("Switch"),again=scenario.endsWith("Again");
        boolean uncertain=scenario.endsWith("Denied")||scenario.endsWith("Timeout");
        JSONObject pending=switchUser||again?h.prepareLogin(base,switchUser?"bob":"alice",sample,cert,h.generation()):null;
        String id="0123456789abcdef0123456789abcdef";
        h.save("article."+id,new JSONObject().put("body","Fixture"));
        h.save("shelf.picks",new JSONObject().put("title","Fixture"));
        ReadingPosition.remember(h,id,1,23);
        java.io.File file=new java.io.File(h.ctx.getCacheDir(),"rss-images/fixture");
        file.getParentFile().mkdirs();
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){out.write(1);}
        runner.runOnMainSync(()->{
            if(close){
                require(m.screen,"注销账号").performClick();
                View root=m.sessionDialog.getWindow().getDecorView();
                ((EditText)require(root,"输入账号 alice 确认注销")).setText("alice");
                ((EditText)require(root,"当前密码")).setText(sample);
            }else m.logout();
            m.sessionDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        });
        runner.waitForIdleSync();
        // 临时服务器在处理写入后延迟回执。
        if(pending!=null){
            Thread.sleep(320);
            h.finishPair(pending);
            h.save("article."+id,new JSONObject().put("body","NewSession"));
        }
        if(scenario.endsWith("Rebuild"))ui(runner,m::connections);
        if(scenario.endsWith("Back"))ui(runner,m::onBackPressed);
        if(scenario.endsWith("Finish"))ui(runner,m::finish);
        ui(runner,()->{});
        for(int i=0;i<25&&file.exists()&&!h.paired();i++)Thread.sleep(40);
        boolean device=h.paired(),body=h.prefs.contains("article."+id),position=h.prefs.contains(ReadingPosition.key(id)),
                widget=h.prefs.contains("shelf.picks"),image=file.exists();
        int saved=h.saved.choices().getJSONArray("rows").length();
        boolean pass=!device&&!body&&!position&&!widget&&!image&&saved==1;
        if(uncertain)pass=device&&body&&position&&widget&&image&&saved==1;
        if(pending!=null)pass=device&&h.generation().equals(pending.getString("iv"))&&
                (switchUser?"bob":"alice").equals(h.account())&&"NewSession".equals(h.cached("article."+id).optString("body"))&&
                saved==(switchUser?0:1);
        runner.runOnMainSync(()->{if(!m.isDestroyed())m.finish();});
        return (pass?"PASS ":"FAIL ")+scenario+" device="+device+" body="+body+" position="+position+
                " widget="+widget+" image="+image+" saved="+saved;
    }

    private static void ui(Instrumentation runner,Runnable job) throws Exception {
        AtomicReference<Throwable> failure=new AtomicReference<>();
        runner.runOnMainSync(()->{
            try{job.run();}catch(Throwable e){failure.set(e);}
        });
        if(failure.get()!=null)throw new AssertionError("personal data check",failure.get());
        Hub.IO.submit(()->{}).get(40,TimeUnit.SECONDS);
        runner.waitForIdleSync();
    }
    private static View require(View root,String label){
        View view=find(root,label);
        if(view==null||!view.isShown())throw new AssertionError("missing personal control");
        return view;
    }
    private static View find(View root,String label){
        if(root instanceof TextView text&&
                (label.equals(text.getText().toString())||label.equals(text.getHint()==null?null:text.getHint().toString())))return root;
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            View match=find(group.getChildAt(i),label);
            if(match!=null)return match;
        }
        return null;
    }
}
