package cn.shiye.reader;

import android.app.*;
import android.content.Intent;
import android.graphics.Bitmap;
import android.view.*;
import android.widget.*;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;
import org.json.*;

/** 仅在空白实验包与临时回环 Hub 上检查完整发现流程。 */
final class DiscoverCheck {
    private final Instrumentation runner;
    private final Main page;
    private DiscoverCheck(Instrumentation runner,Main page){this.runner=runner;this.page=page;}
    private void ui(Runnable action)throws Exception{
        Throwable[] error={null};
        runner.runOnMainSync(()->{try{action.run();}catch(Throwable e){error[0]=e;}});
        if(error[0]!=null)throw new AssertionError("discover ui",error[0]);
        runner.waitForIdleSync();
        Hub.IO.submit(()->{}).get(25,TimeUnit.SECONDS);
        runner.waitForIdleSync();
    }
    private void waitPreview()throws Exception{
        long end=android.os.SystemClock.elapsedRealtime()+12000;
        boolean[] done={false};
        while(android.os.SystemClock.elapsedRealtime()<end){
            runner.runOnMainSync(()->{
                if(page.sessionDialog==null)return;
                TextView view=modal().findViewWithTag("discoverPreview");
                done[0]=view!=null&&!view.getText().toString().startsWith("正在");
            });
            if(done[0])return;
            Thread.sleep(80);
        }
        throw new AssertionError("preview timeout");
    }
    private void shot(String name)throws Exception{
        Thread.sleep(420);
        Bitmap image=runner.getUiAutomation().takeScreenshot();
        try(FileOutputStream out=runner.getTargetContext().openFileOutput(name+".png",0)){
            image.compress(Bitmap.CompressFormat.PNG,100,out);
        }finally{image.recycle();}
    }
    private View modal(){return page.sessionDialog.getWindow().getDecorView();}
    private void pick(String tag,String name)throws Exception{
        ui(()->page.screen.findViewWithTag(tag).performClick());
        ui(()->{
            ListView list=page.sessionDialog.getListView();
            for(int i=0;i<list.getCount();i++){
                if(name.contentEquals(list.getItemAtPosition(i).toString())){
                    list.performItemClick(list.getChildAt(i-list.getFirstVisiblePosition()),i,list.getItemIdAtPosition(i));
                    return;
                }
            }
            throw new AssertionError("missing option");
        });
    }
    private void scenario(Hub hub)throws Exception{
        ui(()->{page.tab=2;page.sources();});
        ui(()->{});
        shot("sources");
        ui(()->page.screen.findViewWithTag("discoverTab").performClick());
        shot("discover");
        pick("discoverCategory","效率");pick("discoverPlatform","RSS");
        ui(()->((EditText)page.screen.findViewWithTag("discoverSearch")).setText("工作流"));
        ui(()->{
            if(page.screen.findViewWithTag("discoverEntry:nasa")!=null)throw new AssertionError("filter");
            page.screen.findViewWithTag("discoverEntry:sspai").performClick();
        });
        waitPreview();shot("preview");
        ui(()->{
            TextView preview=modal().findViewWithTag("discoverPreview");
            if(!preview.getText().toString().contains("桌面上的效率工具"))throw new AssertionError("samples");
            Spinner s=modal().findViewWithTag("discoverGroup");s.setSelection(s.getCount()-1);
        });
        ui(()->{
            EditText field=modal().findViewWithTag("discoverNewGroup");
            if(!field.isShown())throw new AssertionError("new group");
            field.setText("周末阅读");
            page.sessionDialog.getButton(-1).performClick();
        });
        shot("subscribed");
        ui(()->{
            View card=page.screen.findViewWithTag("discoverEntry:sspai");
            if(SourceFormCheck.find(card,"已订阅")==null)throw new AssertionError("added");
            card.performClick();
        });
        ui(()->{
            if(page.sessionDialog.getButton(-1).isShown())throw new AssertionError("duplicate");
            if(modal().findViewWithTag("discoverOpen")==null)throw new AssertionError("read shortcut");
            page.sessionDialog.dismiss();
        });
        ui(()->{
            ((EditText)page.screen.findViewWithTag("discoverSearch")).setText("no_matches_123");
            SourceFormCheck.find(page.screen,"清除筛选").performClick();
            page.screen.findViewWithTag("discoverEntry:nasa").performClick();
        });
        waitPreview();
        ui(()->{
            TextView failed=modal().findViewWithTag("discoverPreview");
            if(!failed.getText().toString().contains("暂时无法"))throw new AssertionError("unavailable");
            page.sessionDialog.dismiss();
        });
        ui(()->{
            page.screen.findViewWithTag("discoverEntry:matrix").performClick();
        });
        // 此来源在夹具中会延迟四秒。确认订阅不等预览，按已有分组保存。
        Thread.sleep(250);
        ui(()->{
            Spinner s=modal().findViewWithTag("discoverGroup");
            for(int i=1;i<s.getCount()-1;i++)if("周末阅读".equals(s.getItemAtPosition(i))){
                s.setSelection(i);return;
            }
            throw new AssertionError("new label not listed");
        });
        long sent=android.os.SystemClock.elapsedRealtime();
        ui(()->page.sessionDialog.getButton(-1).performClick());
        if(android.os.SystemClock.elapsedRealtime()-sent>=3250)throw new AssertionError("blocked by preview");
        ui(()->{
            SourceFormCheck.find(page.screen,"我的分组").performClick();
        });
        ui(()->{});
        if(!page.sourceLabels.contains("周末阅读"))throw new AssertionError("group not refreshed");
        JSONArray rows=hub.get("sources").getJSONArray("sources");
        int found=0;
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(("少数派".equals(row.optString("name"))||"小众软件".equals(row.optString("name")))&&
                    "周末阅读".equals(row.optString("label")))found++;
        }
        if(found!=2)throw new AssertionError("missing or duplicate subscription");
        Thread.sleep(1850);shot("groups");
        ui(()->page.screen.findViewWithTag("discoverTab").performClick());
        // 同账号另一窗口在目录已加载时完成订阅，此窗口不得持续显示可重复订阅。
        hub.call("discover","POST",new JSONObject().put("action","subscribe").put("id","nasa").put("label",""));
        ui(()->page.screen.findViewWithTag("discoverEntry:nasa").performClick());
        ui(()->page.sessionDialog.getButton(-1).performClick());
        ui(()->{});
        ui(()->{
            View row=page.screen.findViewWithTag("discoverEntry:nasa");
            if(SourceFormCheck.find(row,"已订阅")==null)throw new AssertionError("external change");
            page.screen.findViewWithTag("discoverEntry:sspai").performClick();
        });
        ui(()->modal().findViewWithTag("discoverOpen").performClick());
        if(!"feed".equals(page.page)||page.source<=0)throw new AssertionError("open subscription");
    }
    private void welcome()throws Exception{
        ui(()->{page.tab=0;page.section=page.sections.visible.indexOf("following");page.showFeed(false);});
        Thread.sleep(500);ui(()->{});shot("welcome");
        ui(()->page.screen.findViewWithTag("onboardingDiscover").performClick());
        ui(()->{});ui(()->page.screen.findViewWithTag("discoverEntry:sspai").performClick());
        waitPreview();
        ui(()->page.sessionDialog.getButton(-1).performClick());
        boolean[] ok={false};
        for(int i=0;i<30&&!ok[0];i++){
            Thread.sleep(250);
            ui(()->{
                TextView status=page.screen.findViewWithTag("discoverStatus:sspai");
                ok[0]=status!=null&&status.getText().toString().contains("阅读首篇");
            });
        }
        if(!ok[0])throw new AssertionError("first fetch");
        shot("inline");
        ui(()->page.screen.findViewWithTag("discoverStatus:sspai").performClick());
        ui(()->{});
        if(!"detail".equals(page.page))throw new AssertionError("first article");
        ui(page::onBackPressed);
        ui(()->{page.tab=1;page.reset();page.searching=true;page.query="no-such-bookmark";page.showFeed(false);});
        if(SourceFormCheck.find(page.screen,"没有匹配的收藏")==null)throw new AssertionError("search empty");
        ui(page::connections);shot("identity");
        if(page.screen.findViewWithTag("currentSite")==null)throw new AssertionError("site");
    }
    static String first(Instrumentation runner,String cert,String sample)throws Exception{
        return runLab(runner,cert,sample,true);
    }
    static String run(Instrumentation runner,String cert,String sample)throws Exception{
        return runLab(runner,cert,sample,false);
    }
    private static String runLab(Instrumentation runner,String cert,String sample,boolean first)throws Exception{
        Hub hub=new Hub(runner.getTargetContext());
        if(hub.paired()||hub.saved.any()||cert==null||sample==null)throw new AssertionError("empty lab");
        hub.finishPair(hub.prepareLogin("https://127.0.0.1:19243","alice",sample,cert,hub.generation()));
        hub.disableRoutes();
        Main m=(Main)runner.startActivitySync(new Intent(runner.getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            if(first){
                new DiscoverCheck(runner,m).welcome();
                return "PASS onboarding to first article, search empty and current site";
            }
            new DiscoverCheck(runner,m).scenario(hub);
            return "PASS discovery, filters, preview, group add, duplicate guard and unavailable";
        }finally{runner.runOnMainSync(m::finish);}
    }
}
