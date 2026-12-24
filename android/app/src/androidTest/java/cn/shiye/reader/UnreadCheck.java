package cn.shiye.reader;

import android.app.*;
import android.content.Intent;
import android.graphics.Bitmap;
import android.view.*;
import android.widget.*;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;
import org.json.*;

/** 空白模拟器与合成 Hub。61 篇，含一个三篇的分组和一篇收藏。 */
final class UnreadCheck {
    private final Instrumentation test;
    private final Main page;
    private UnreadCheck(Instrumentation test,Main page){this.test=test;this.page=page;}
    private void ui(Runnable action)throws Exception{
        Throwable[] error={null};
        test.runOnMainSync(()->{try{action.run();}catch(Throwable t){error[0]=t;}});
        if(error[0]!=null)throw new AssertionError("desk ui",error[0]);
        for(int i=0;i<3;i++){
            test.waitForIdleSync();Hub.IO.submit(()->{}).get(20,TimeUnit.SECONDS);
        }
        test.waitForIdleSync();
    }
    private void click(String tag)throws Exception{
        ui(()->{
            View target=page.screen.findViewWithTag(tag);
            if(target==null||!target.isShown()||!target.isEnabled()||!target.performClick())
                throw new AssertionError(tag);
        });
    }
    private void shot(String name)throws Exception{
        Thread.sleep(350);
        Bitmap image=test.getUiAutomation().takeScreenshot();
        try(FileOutputStream out=test.getTargetContext().openFileOutput(name+".png",0)){
            image.compress(Bitmap.CompressFormat.PNG,100,out);
        }finally{image.recycle();}
    }
    private void choose(String tag,String name)throws Exception{
        click(tag);
        ui(()->{
            ListView v=page.sessionDialog.getListView();
            for(int i=0;i<v.getCount();i++){
                if(v.getItemAtPosition(i).toString().startsWith(name)){
                    v.performItemClick(v.getChildAt(i-v.getFirstVisiblePosition()),i,v.getItemIdAtPosition(i));return;
                }
            }
            throw new AssertionError("option");
        });
    }
    private ListView list(){return page.screen.findViewWithTag("unreadList");}
    private void check(int size)throws Exception{
        ui(()->{
            if(list().getCount()!=size+1)throw new AssertionError("rows");
        });
    }
    private void scenario(Hub hub)throws Exception{
        ui(()->{page.tab=0;page.section=page.sections.visible.indexOf("unread");page.showFeed(false);});
        shot("overview");
        click("unreadDesk");check(30);
        shot("reader");
        click("unreadAll");
        ui(()->list().setSelection(29));Thread.sleep(250);ui(()->{});check(60);
        ui(()->list().setSelection(32));click("unreadAll");
        ui(()->list().setSelection(59));Thread.sleep(250);ui(()->{});check(61);
        click("unreadAll");
        ui(()->{
            TextView mark=page.screen.findViewWithTag("unreadMark");
            if(!mark.getText().toString().contains("60"))throw new AssertionError("limit");
        });
        click("unreadClear");
        choose("unreadGroup","效率工具");check(3);
        String initial=((JSONObject)list().getItemAtPosition(0)).getString("id");
        click("unreadCheck:"+initial);
        click("unreadItem:"+initial);
        click("unreadAll");Thread.sleep(2200);
        click("unreadRefresh");
        choose("unreadGroup","效率工具");
        choose("unreadSource","少数派");
        ui(()->{
            if(page.sessionDialog==null||!page.sessionDialog.isShowing())throw new AssertionError("confirm selection reset");
            page.sessionDialog.getButton(-2).performClick();
        });
        ui(()->{
            TextView mark=page.screen.findViewWithTag("unreadMark");
            if(!mark.isShown()||!mark.getText().toString().contains("3"))throw new AssertionError("preserve selection");
        });
        shot("selected");
        click("unreadMark");
        ui(()->page.sessionDialog.getButton(-2).performClick());check(3);
        click("unreadMark");
        ui(()->page.sessionDialog.getButton(-1).performClick());check(0);
        shot("undo");
        if(hub.get("items?filter=unread").optInt("unread_total")!=58)throw new AssertionError("read count");
        // 返回阅读页再打开，仍按同一设备的最近操作恢复撤销。
        ui(page::onBackPressed);
        click("unreadDesk");
        click("unreadUndo");check(30);
        choose("unreadGroup","效率工具");check(3);
        if(hub.get("items?filter=unread").optInt("unread_total")!=61)throw new AssertionError("undo count");
        choose("unreadSource","少数派");check(3);
        String id=((JSONObject)list().getItemAtPosition(0)).getString("id");
        click("unreadItem:"+id);
        if(!"detail".equals(page.page))throw new AssertionError("detail");
        ui(page::onBackPressed);check(2);
        ui(page::onBackPressed);
        if(!"feed".equals(page.page)||!"unread".equals(page.filter()))throw new AssertionError("return");
    }
    static String run(Instrumentation test,String cert,String password)throws Exception{
        Hub hub=new Hub(test.getTargetContext());
        if(hub.paired()||hub.saved.any()||cert==null||password==null)throw new AssertionError("empty lab");
        hub.finishPair(hub.prepareLogin("https://127.0.0.1:19243","alice",password,cert,hub.generation()));
        hub.disableRoutes();
        Main m=(Main)test.startActivitySync(new Intent(test.getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            new UnreadCheck(test,m).scenario(hub);
            return "PASS unread filters, multi-page selection and limit, cancel, mark, undo, read, return";
        }finally{test.runOnMainSync(m::finish);}
    }
}
