package cn.shiye.reader;

import android.view.*;
import android.widget.*;
import org.json.*;

/** 合成页面与回环 Hub 联调。测试不访问外部平台。 */
final class SourceFormCheck {
    private static void settle(android.app.Instrumentation runner) throws Exception {
        runner.waitForIdleSync();
        Hub.IO.submit(()->{}).get(30,java.util.concurrent.TimeUnit.SECONDS);
        runner.waitForIdleSync();
    }
    private static void capture(android.app.Instrumentation runner,String name) throws Exception {
        runner.waitForIdleSync();
        Thread.sleep(350);
        android.graphics.Bitmap shot=runner.getUiAutomation().takeScreenshot();
        try(java.io.FileOutputStream out=runner.getTargetContext().openFileOutput(name+".png",0)){
            shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
        }finally{shot.recycle();}
    }
    static String integration(android.app.Instrumentation runner,String cert,String sample,boolean pending) throws Exception {
        Hub h=new Hub(runner.getTargetContext());
        if(h.paired()||h.saved.any()||cert==null||sample==null||sample.length()<16)throw new AssertionError("empty lab");
        h.finishPair(h.prepareLogin("https://127.0.0.1:19243","alice",sample,cert,h.generation()));
        h.disableRoutes();
        Main m=(Main)runner.startActivitySync(new android.content.Intent(runner.getTargetContext(),Main.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            runner.runOnMainSync(()->{m.tab=2;m.sources();});
            settle(runner);
            if(pending)return verifyPending(runner,m,h);
            String[][] links={{"https://weibo.com/u/123456","读书笔记"},{"https://x.com/example","林间来信"},
                {"https://space.bilibili.com/2345","光影手记"},{"https://youtube.com/@sample?si=fixture","旅行日记"},
                {"https://t.me/books_sample","周末书单"}};
            for(String[] row:links){
                runner.runOnMainSync(()->find(m.screen,"＋ 添加订阅").performClick());
                runner.waitForIdleSync();
                View root=m.sessionDialog.getWindow().getDecorView();
                EditText address=root.findViewWithTag("sourceAddress"),name=root.findViewWithTag("sourceName");
                runner.runOnMainSync(()->address.setText(row[0]));
                Thread.sleep(600);settle(runner);
                if(row==links[2]){
                    runner.runOnMainSync(()->{
                        find(root,"全部").performClick();
                        find(root,"B 站 · 2345 · 未取得显示名，可自行修改或点此重试").performClick();
                    });
                    Thread.sleep(600);settle(runner);
                    if(!((RadioButton)find(root,"全部")).isChecked())throw new AssertionError("lost scope");
                }
                runner.runOnMainSync(name::requestFocus);
                if(!row[1].contentEquals(name.getText()))throw new AssertionError("preview");
                if(row==links[0]){
                    capture(runner,"link");
                    runner.runOnMainSync(()->find(root,"Agent 投递").performClick());
                    capture(runner,"agent");
                    runner.runOnMainSync(()->find(root,"链接订阅").performClick());
                }
                if(row==links[1]){
                    runner.runOnMainSync(()->{
                        address.setText("https://x.com/example?from=share");
                        name.setText("林间来信（自定义）");
                    });
                    Thread.sleep(600);settle(runner);
                    if(!"林间来信（自定义）".contentEquals(name.getText()))throw new AssertionError("overwritten name");
                }
                runner.runOnMainSync(()->m.sessionDialog.getButton(-1).performClick());
                settle(runner);settle(runner);
                if(m.sessionDialog!=null&&m.sessionDialog.isShowing())throw new AssertionError("submit");
            }
            String sources=h.get("sources").getJSONArray("sources").toString();
            for(String[] row:links)if(!sources.contains(row[1]))throw new AssertionError("name");
            for(String title:new String[]{"光影手记 · 视频","光影手记 · 动态","林间来信（自定义）"})
                if(!sources.contains(title))throw new AssertionError("saved title or scope");
            Thread.sleep(3600);
            capture(runner,"sources");
            if(find(m.screen,"＋ 新建分组")!=null)throw new AssertionError("group outside tab");
            runner.runOnMainSync(()->find(m.screen,"我的分组").performClick());
            capture(runner,"groups");
            if(find(m.screen,"＋ 新建分组")==null)throw new AssertionError("group action");
            return "PASS subscriptions";
        }finally{runner.runOnMainSync(m::finish);}
    }
    private static String verifyPending(android.app.Instrumentation runner,Main m,Hub h) throws Exception {
        JSONObject issue=new JSONObject().put("error","feed_unavailable").put("reason","guest_unavailable");
        if(Hub.specificProblem(422,issue).supportsPending)throw new AssertionError("old Hub");
        Hub.Problem remote=Hub.specificProblem(422,issue.put("supports_pending",true)).asRemote();
        if(!remote.remote||!remote.supportsPending||!SourceStatus.failure("x",remote).contains("访客"))
            throw new AssertionError("lost remote failure details");
        JSONObject legacy=new JSONObject().put("id",42);
        if(!SourceForm.receipt(legacy,true).has("error")||!SourceForm.receipt(legacy,false).has("saved"))
            throw new AssertionError("unconfirmed pending response");
        if(!SourceForm.receipt(new JSONObject().put("pending",true),true).has("error"))
            throw new AssertionError("missing id");
        for(String code:new String[]{"timeout","auth_required","invalid_feed","rate_limited","empty_feed",
                "quota_exceeded","guest_unavailable","unavailable"}){
            JSONObject row=new JSONObject().put("enabled",true).put("status",code);
            if(!SourceGroups.failed(row)||SourceStatus.waiting(row))throw new AssertionError("status "+code);
        }
        for(boolean bili:new boolean[]{true,false}){
            runner.runOnMainSync(()->find(m.screen,"＋ 添加订阅").performClick());
            runner.waitForIdleSync();
            View root=m.sessionDialog.getWindow().getDecorView();
            EditText address=root.findViewWithTag("sourceAddress"),name=root.findViewWithTag("sourceName");
            String link=bili?"https://space.bilibili.com/3456":"https://x.com/trylater";
            String custom=bili?"测试影像":"测试访客";
            runner.runOnMainSync(()->{
                address.setText(link);name.setText(custom);
                if(bili)find(root,"全部").performClick();
            });
            Thread.sleep(650);settle(runner);
            for(int n=0;n<2;n++){
                runner.runOnMainSync(()->m.sessionDialog.getButton(-1).performClick());
                settle(runner);
                TextView offer=find(root,"保存为待验证");
                if(!m.sessionDialog.isShowing()||!link.contentEquals(address.getText())||
                        !custom.contentEquals(name.getText())||offer==null||!offer.isShown())
                    throw new AssertionError("failed draft or offer");
                if(bili&&find(root,"重试失败项")==null)throw new AssertionError("partial success");
                String before=h.get("sources").getJSONArray("sources").toString();
                if(bili?!before.contains(custom+" · 视频")||before.contains(custom+" · 动态"):before.contains(custom))
                    throw new AssertionError("premature pending write");
            }
            capture(runner,bili?"partial":"visitor");
            runner.runOnMainSync(()->find(root,"保存为待验证").performClick());
            settle(runner);settle(runner);
            JSONArray sources=h.get("sources").getJSONArray("sources");
            int waiting=0,added=0;
            for(int i=0;i<sources.length();i++){
                JSONObject row=sources.getJSONObject(i);
                if(!row.optString("name").startsWith(custom))continue;
                if(SourceStatus.waiting(row)&&!SourceGroups.failed(row)&&row.optLong("next_retry")>0)waiting++;
                if("ok".equals(row.optString("status")))added++;
            }
            if(waiting!=1||added!=(bili?1:0))throw new AssertionError("pending receipt");
        }
        capture(runner,"pending");
        return "PASS pending";
    }
    static TextView find(View view,String label){
        if(view instanceof TextView t&&t.getText().toString().equals(label))return t;
        if(view instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++){
            TextView match=find(g.getChildAt(i),label);
            if(match!=null)return match;
        }
        return null;
    }
    static void verify(Main page){
        View root=page.sessionDialog.getWindow().getDecorView();
        EditText address=root.findViewWithTag("sourceAddress");
        EditText name=root.findViewWithTag("sourceName");
        address.setText("分享 https\\://weibo.com/u/12345\\");
        if(!"微博 · 12345".contentEquals(name.getText()))throw new AssertionError("missing actual name");
        name.requestFocus();
        if(!"微博 · 12345".contentEquals(name.getText()))throw new AssertionError("lost on focus");
        name.setText("自定义");
        find(root,"Agent 投递").performClick();
        if(address.isShown()||!find(root,"接入 Agent 投递").isShown())throw new AssertionError("agent tab");
        find(root,"链接订阅").performClick();
        if(!address.isShown()||!"自定义".contentEquals(name.getText()))throw new AssertionError("lost draft");
        address.setText("");
        address.setText("【个人空间】 https://b23.tv/examplehttps://youtube.com/@example?si=sample");
        if(!name.getText().toString().isEmpty())throw new AssertionError("ambiguous input");
        find(root,"https://youtube.com/@example").performClick();
        if(!"YouTube · @example".contentEquals(name.getText()))throw new AssertionError("channel selection");
        address.setText("");
    }
}
