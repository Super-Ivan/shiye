package cn.shiye.reader;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** 只在无账号调试包和带 ADB 反向映射的临时 Hub 运行。 */
final class LanHttpCheck {
    private static final String ADDRESS="http://127.0.0.1:18445";
    private static void settle(Instrumentation i)throws Exception {
        i.waitForIdleSync();
        Hub.IO.submit(()->{}).get(20,TimeUnit.SECONDS);
        i.waitForIdleSync();
    }
    private static void type(Instrumentation i,EditText input,String address)throws Exception {
        int[] xy=new int[2];
        i.runOnMainSync(()->{
            input.getLocationOnScreen(xy);
            xy[0]+=input.getWidth()/2;xy[1]+=input.getHeight()/2;
        });
        long start=SystemClock.uptimeMillis();
        for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
            MotionEvent event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,xy[0],xy[1],0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            i.sendPointerSync(event);event.recycle();
        }
        i.waitForIdleSync();
        if(!input.hasFocus()||!input.isEnabled())throw new AssertionError("manual focus");
        i.runOnMainSync(()->{
            input.selectAll();
            InputConnection conn=input.onCreateInputConnection(new EditorInfo());
            if(conn!=null)conn.commitText(address,1);
        });
        if(!address.contentEquals(input.getText()))throw new AssertionError("manual entry");
    }
    private static EditText field(View parent,String hint){
        if(parent instanceof EditText e&&hint.contentEquals(e.getHint()==null?"":e.getHint()))return e;
        if(parent instanceof ViewGroup g)for(int n=0;n<g.getChildCount();n++){
            EditText child=field(g.getChildAt(n),hint);
            if(child!=null)return child;
        }
        return null;
    }
    private static void capture(Instrumentation runner,String name)throws Exception{
        Thread.sleep(450);
        android.graphics.Bitmap image=runner.getUiAutomation().takeScreenshot();
        try(java.io.FileOutputStream out=runner.getTargetContext().openFileOutput(name+".png",0)){
            image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
        }finally{image.recycle();}
    }
    static String run(Instrumentation i,String sample)throws Exception {
        Hub h=new Hub(i.getTargetContext());
        if(h.paired()||h.saved.any()||sample==null||sample.length()<16)throw new AssertionError("empty lab");
        if(!ADDRESS.equals(Hub.enteredOrigin(ADDRESS+"/"))||
                !Hub.enteredOrigin("http://192.168.2.9").equals("http://192.168.2.9:18445")||
                !Hub.enteredOrigin("http://172.16.0.1:9000").equals("http://172.16.0.1:9000"))
            throw new AssertionError("LAN URL");
        for(String bad:new String[]{"http://example.org","http://8.8.8.8","http://10.0.0.1:18444",
                "http://127.0.0.1:18445/other","http://10.0.0.1:0","http://10.0.0.1:65536",
                "http://172.32.0.1","http://10.0.0.1:80@outside.invalid","http://10.0.0.1:80?x=1"}){
            try{Hub.enteredOrigin(bad);throw new AssertionError("unsafe URL");}catch(Hub.Problem expected){}
        }
        Main m=(Main)i.startActivitySync(new Intent(i.getTargetContext(),Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            settle(i);
            i.runOnMainSync(()->{
                m.setProfile("https://old.example.org","fixture-cert");
                field(m.screen,"密码").setText("fixture");
            });
            type(i,m.serverAddress,ADDRESS);
            if(!m.importedCertificate.isEmpty()||field(m.screen,"密码").length()!=0)throw new AssertionError("stale binding");
            i.runOnMainSync(()->{
                field(m.screen,"账号").setText("alice");
                field(m.screen,"密码").setText("invalid-fixture");
                SourceFormCheck.find(m.screen,"登录").performClick();
            });
            settle(i);
            if(h.paired()||!m.serverAddress.isEnabled())throw new AssertionError("unlock after error");
            type(i,m.serverAddress,"http://127.0.0.1");
            if(!m.serverAddress.isEnabled())throw new AssertionError("manual address");
            type(i,m.serverAddress,ADDRESS);
            i.runOnMainSync(()->{
                field(m.screen,"密码").setText(sample);
                SourceFormCheck.find(m.screen,"登录").performClick();
            });
            settle(i);settle(i);
            if(!h.paired()||h.routesEnabled()||!ADDRESS.equals(h.server())||!"alice".equals(h.account()))
                throw new AssertionError("http login");
            if(!LoginPage.draft("http://192.168.").equals("http://192.168.")||
                    !LoginPage.draft("http://user:pw@host").isEmpty()||!LoginPage.draft("reader.example/path?q=x").isEmpty())
                throw new AssertionError("unsafe or lost draft");
            String site=h.prefs.getString("lanSite","");
            h.prefs.edit().putString("lanSite",site.replaceFirst(".$",site.endsWith("0")?"1":"0")).apply();
            try{
                new Hub(i.getTargetContext()).get("session");
                throw new AssertionError("wrong site accepted");
            }catch(Hub.Problem mismatch){
                if(!mismatch.getMessage().contains("更换")||!h.paired())throw mismatch;
            }finally{h.prefs.edit().putString("lanSite",site).apply();}
            JSONObject feed=h.get("items?filter=following");
            if(!feed.has("items")||!"alice".equals(h.get("session").getString("account")))throw new AssertionError("reading");
            i.runOnMainSync(m::connections);settle(i);
            i.runOnMainSync(()->SourceFormCheck.find(m.screen,"连接详情  ▾").performClick());settle(i);
            capture(i,"lan-connection");
            i.runOnMainSync(()->AgentPage.show(m));settle(i);
            capture(i,"lan-agent");
            JSONObject grant=h.call("self/grants","POST",new JSONObject().put("agent","sample")
                    .put("name","测试日报").put("task","daily").put("password",sample));
            String text=AgentPage.instructions(grant);
            if(!text.contains(ADDRESS+"/api/v1/agent-kit.zip")||text.contains("github.com"))throw new AssertionError("kit");
            h.call("self/grants/"+grant.getString("id"),"POST",new JSONObject().put("action","revoke"));
            h.endSession(h.generation(),null);
            settle(i);
            if(h.paired())throw new AssertionError("logout");
            return "PASS LAN HTTP, input, failed retry, session, feed, personal grant and logout";
        }finally{i.runOnMainSync(m::finish);}
    }
}
