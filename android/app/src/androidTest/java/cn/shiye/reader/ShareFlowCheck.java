package cn.shiye.reader;

import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.FileOutputStream;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** 两个临时账号和三个虚构来源。日志和截图不包含分享码。 */
final class ShareFlowCheck {
    private static void settle(Instrumentation test)throws Exception{
        test.waitForIdleSync();
        Hub.IO.submit(()->{}).get(25,TimeUnit.SECONDS);
        test.waitForIdleSync();
    }
    private static Main open(Instrumentation test){
        return (Main)test.startActivitySync(new Intent(test.getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    private static <T extends View>T find(View v,Class<T> type){
        if(type.isInstance(v))return type.cast(v);
        if(v instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            T found=find(group.getChildAt(i),type);
            if(found!=null)return found;
        }
        return null;
    }
    private static void capture(Instrumentation test,String name)throws Exception{
        test.waitForIdleSync();SystemClock.sleep(350);
        Bitmap shot=test.getUiAutomation().takeScreenshot();
        try(FileOutputStream out=test.getTargetContext().openFileOutput(name+".png",0)){
            shot.compress(Bitmap.CompressFormat.PNG,100,out);
        }finally{shot.recycle();}
    }
    private static void submit(Instrumentation test,Main m,String label)throws Exception{
        settle(test);settle(test);
        test.runOnMainSync(()->{
            AlertDialog d=m.sessionDialog;
            if(d==null||!label.contentEquals(d.getButton(-1).getText()))throw new AssertionError("unexpected dialog "+label);
            d.getButton(-1).performClick();
        });
        settle(test);
    }
    static String run(Instrumentation test,String cert,String password)throws Exception{
        Hub h=new Hub(test.getTargetContext());
        if(h.paired()||h.saved.any()||cert==null||password==null||password.length()<16)
            throw new AssertionError("empty lab");
        String target="https://127.0.0.1:19243";
        Main login=open(test);
        try{
            settle(test);
            if(!BuildConfig.SHIYE_DIRECT.isEmpty()){
                if(!BuildConfig.SHIYE_DIRECT.contentEquals(login.serverAddress.getText()))throw new AssertionError("login default");
                test.runOnMainSync(()->SourceFormCheck.find(login.screen,"注册账号").performClick());
                settle(test);
                if(!BuildConfig.SHIYE_DIRECT.contentEquals(login.serverAddress.getText()))throw new AssertionError("register default");
                capture(test,"register");
                test.runOnMainSync(()->{
                    login.serverAddress.setText("https://other.example.org:8443");
                    SourceFormCheck.find(login.screen,"使用账号密码登录").performClick();
                });
                settle(test);
                if(!"https://other.example.org:8443".contentEquals(login.serverAddress.getText()))
                    throw new AssertionError("edited server overwritten");
            }
        }finally{test.runOnMainSync(login::finish);test.waitForIdleSync();}
        h.finishPair(h.prepareLogin(target,"alice",password,cert,h.generation()));h.disableRoutes();
        String[] code={""};
        Main alice=open(test);
        try{
            test.runOnMainSync(()->{alice.tab=2;alice.sources();});settle(test);settle(test);
            test.runOnMainSync(()->SourceShare.choose(alice));settle(test);
            test.runOnMainSync(()->{
                ListView list=alice.sessionDialog.getListView();
                list.performItemClick(list.getChildAt(0),0,list.getItemIdAtPosition(0));
            });
            submit(test,alice,"预览");submit(test,alice,"生成分享码");
            test.runOnMainSync(()->{
                TextView msg=alice.sessionDialog.findViewById(android.R.id.message);
                code[0]=msg.getText().toString().split("\n")[0];
                if(!code[0].matches("[A-Z2-9]{8}"))throw new AssertionError("not a short code");
                alice.sessionDialog.dismiss();
            });
        }finally{test.runOnMainSync(alice::finish);test.waitForIdleSync();}
        h.finishPair(h.prepareLogin(target,"bob",password,cert,h.generation()));h.disableRoutes();
        Main bob=open(test);
        try{
            test.runOnMainSync(()->{bob.tab=2;bob.sources();});settle(test);settle(test);
            test.runOnMainSync(()->SourceShare.receive(bob));settle(test);
            test.runOnMainSync(()->{
                String text=code[0].toLowerCase(Locale.ROOT);
                find(bob.sessionDialog.getWindow().getDecorView(),EditText.class)
                    .setText(" "+text.substring(0,4)+" "+text.substring(4)+" ");
            });
            submit(test,bob,"预览");submit(test,bob,"确认导入");
            long end=SystemClock.uptimeMillis()+22000;
            boolean[] progress={false,false};
            while(SystemClock.uptimeMillis()<end&&!progress[1]){
                test.runOnMainSync(()->{
                    TextView tip=bob.screen.findViewWithTag("validation");
                    if(tip==null)return;
                    String status=tip.getText().toString();
                    if(status.contains("待验证"))progress[0]=true;
                    if(status.contains("已通过 1")&&status.contains("异常 1")&&status.contains("暂无内容 1"))
                        progress[1]=true;
                });
                SystemClock.sleep(150);
            }
            capture(test,"progress");
            if(!progress[0]||!progress[1])throw new AssertionError("progress transition");
            return "PASS short code transfer, preview, immediate start and automatic status update";
        }finally{test.runOnMainSync(bob::finish);}
    }
}
