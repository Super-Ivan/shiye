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
    // Handler 空闲不表示安全窗口的退出动画、列表布局及异步读取都已结束。
    private static void waitHot(android.app.Instrumentation runner,Main m,long board,int count) throws Exception {
        long end=android.os.SystemClock.uptimeMillis()+8000;
        boolean[] visible={false};
        while(android.os.SystemClock.uptimeMillis()<end){
            runner.runOnMainSync(()->visible[0]=m.hasWindowFocus()&&m.sessionDialog==null&&m.pager!=null
                    &&m.pager.current.adapter==m.cards&&m.cards.hot!=null&&m.cards.hot.board==board
                    &&!m.loading&&!m.offline&&m.items.size()==count&&!m.list.isLayoutRequested()
                    &&m.list.getChildCount()>0&&m.list.getFirstVisiblePosition()==0);
            if(visible[0])return;
            Thread.sleep(80);
        }
        if(m.cards.hot==null||m.cards.hot.board!=board)throw new AssertionError("board changed");
        if(m.offline)throw new AssertionError("hot offline");
        if(m.items.size()!=count)throw new AssertionError("hot count");
        throw new AssertionError("hot window");
    }
    // 两个虚构账号、独立回环 Hub。榜单样本不访问外部平台。
    static String edition(android.app.Instrumentation runner,String cert,String sample) throws Exception {
        Hub h=new Hub(runner.getTargetContext());
        if(h.paired()||h.saved.any()||cert==null||sample==null||sample.length()<16)throw new AssertionError("empty lab");
        h.finishPair(h.prepareLogin("https://127.0.0.1:19243","alice",sample,cert,h.generation()));
        h.disableRoutes();
        Main m=(Main)runner.startActivitySync(new android.content.Intent(runner.getTargetContext(),Main.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        try{
            runner.runOnMainSync(()->{m.tab=2;m.sources();});
            settle(runner);settle(runner);
            capture(runner,"tools");
            runner.runOnMainSync(()->{
                View batch=(View)find(m.screen,"批量导入").getParent();
                View add=find(m.screen,"＋ 添加订阅");
                if(batch.getRight()>=add.getLeft())throw new AssertionError("batch on left, add on right");
                batch.performClick();
            });
            capture(runner,"import");
            runner.runOnMainSync(()->{
                ListView menu=m.sessionDialog.getListView();
                menu.performItemClick(menu.getChildAt(0),0,menu.getItemIdAtPosition(0));
            });
            settle(runner);
            runner.runOnMainSync(()->{
                if(!m.sessionDialog.isShowing()||find(m.sessionDialog.getWindow().getDecorView(),"用分享码导入")==null)
                    throw new AssertionError("import by code");
                m.sessionDialog.dismiss();
                find(m.screen,"我的分组").performClick();
            });
            settle(runner);
            capture(runner,"group-share");
            runner.runOnMainSync(()->find(m.screen,"分享").performClick());
            settle(runner);settle(runner);
            runner.runOnMainSync(()->{
                if(!"生成分享码".contentEquals(m.sessionDialog.getButton(-1).getText()))
                    throw new AssertionError("direct share preview");
                m.sessionDialog.dismiss();
                find(m.screen,"按来源").performClick();
            });
            settle(runner);
            runner.runOnMainSync(()->find(m.screen,"＋ 添加订阅").performClick());
            capture(runner,"add");
            runner.runOnMainSync(()->{
                View root=m.sessionDialog.getWindow().getDecorView();
                Spinner platforms=root.findViewWithTag("sourcePlatform");
                int last=platforms.getCount()-1;
                if(!"平台热榜".equals(platforms.getItemAtPosition(last))||find(root,"用分享码导入")!=null)
                    throw new AssertionError("platform menu");
                platforms.setSelection(last);
            });
            settle(runner);settle(runner);
            capture(runner,"boards");
            runner.runOnMainSync(()->{
                android.app.AlertDialog d=(android.app.AlertDialog)m.sessionDialog;
                ListView boards=d.getListView();
                if(boards.getCount()!=7||boards.getCheckedItemCount()!=4)throw new AssertionError("board count");
                int cool=-1;
                for(int i=0;i<boards.getCount();i++)if("酷安热榜".equals(boards.getItemAtPosition(i)))cool=i;
                if(cool<0||boards.isItemChecked(cool))throw new AssertionError("Coolapk board default");
                d.getButton(-1).performClick();
            });
            settle(runner);settle(runner);
            runner.runOnMainSync(()->{
                if(find(m.screen,"分享订阅")!=null)throw new AssertionError("extra share row");
                m.screen.findViewWithTag("sourceMore").performClick();
            });
            settle(runner);
            runner.runOnMainSync(()->{
                ListView actions=m.sessionDialog.getListView();
                if(!"分享订阅".equals(actions.getItemAtPosition(0)))throw new AssertionError("share menu");
                actions.performItemClick(actions.getChildAt(0),0,actions.getItemIdAtPosition(0));
            });
            settle(runner);
            runner.runOnMainSync(()->{
                android.app.AlertDialog d=(android.app.AlertDialog)m.sessionDialog;
                ListView choices=d.getListView();
                choices.performItemClick(choices.getChildAt(0),0,choices.getItemIdAtPosition(0));
                d.getButton(-1).performClick();
            });
            settle(runner);settle(runner);
            runner.runOnMainSync(()->{
                android.app.AlertDialog d=(android.app.AlertDialog)m.sessionDialog;
                if(!"生成分享码".contentEquals(d.getButton(-1).getText()))throw new AssertionError("share");
                d.dismiss();m.tab=0;m.sections=null;m.section=3;m.showFeed(false);
            });
            settle(runner);settle(runner);
            waitHot(runner,m,0,20);
            Thread.sleep(2400); // 等待「热榜选择已保存」提示消失。
            capture(runner,"hot");
            if(m.items.size()!=20||!m.cursor.isEmpty()||m.cards.hot.tabs.getChildCount()!=5)
                throw new AssertionError("hot overview");
            long first=m.items.get(0).getLong("source");
            long second=m.items.get(5).getLong("source");
            String cacheKey=ReadingSections.route("hot");
            long savedAt=h.prefs.getLong(cacheKey+".at",0);
            java.util.Set<Long> seen=new java.util.HashSet<>();
            for(int i=0;i<20;i++){
                JSONObject row=m.items.get(i);
                long board=row.getLong("source");
                if(row.getInt("rank")!=1+i%5||board!=m.items.get(i-i%5).getLong("source")
                        ||i%5==0&&!seen.add(board))throw new AssertionError("hot grouping");
            }
            runner.runOnMainSync(()->{
                LinearLayout entry=(LinearLayout)m.list.getChildAt(0);
                if(!entry.getChildAt(entry.getChildCount()-1).performLongClick())throw new AssertionError("hot menu");
                ListView actions=m.sessionDialog.getListView();
                if(actions.getCount()!=3||!"复制链接".equals(actions.getItemAtPosition(1))
                        ||!"分享".equals(actions.getItemAtPosition(2)))throw new AssertionError("hot actions");
                m.sessionDialog.dismiss();
            });
            waitHot(runner,m,0,20);
            runner.runOnMainSync(()->{
                LinearLayout entry=(LinearLayout)m.list.getChildAt(0);
                int before=m.version;
                entry.getChildAt(1).performClick();
                if(m.cards.hot.board!=first||m.version!=before+1)throw new AssertionError("more");
                m.cards.hot.tabs.getChildAt(2).performClick();
                if(m.cards.hot.board!=second||m.version!=before+2)throw new AssertionError("second");
                m.cards.hot.tabs.getChildAt(1).performClick();
                if(m.cards.hot.board!=first||m.version!=before+3)throw new AssertionError("first");
            });
            settle(runner);settle(runner);
            waitHot(runner,m,first,30);
            capture(runner,"hot-board");
            if(m.items.size()!=30||m.items.get(0).optInt("rank")!=1||m.cards.hot.board!=first)
                throw new AssertionError("hot list");
            runner.runOnMainSync(()->m.list.setSelection(26));
            runner.waitForIdleSync();
            int[] pos=new int[2];m.list.getLocationOnScreen(pos);
            runner.getUiAutomation().executeShellCommand("input swipe "+(pos[0]+160)+" "+(pos[1]+460)+" "+(pos[0]+160)+" "+(pos[1]+120)+" 300").close();
            Thread.sleep(1200);settle(runner);
            if(m.items.size()!=42||!m.cursor.isEmpty())throw new AssertionError("auto paging");
            if(h.prefs.getLong(cacheKey+".at",0)!=savedAt)throw new AssertionError("overview overwritten");
            for(int i=0;i<m.items.size();i++)if(m.items.get(i).getLong("source")!=first
                    ||m.items.get(i).getInt("rank")!=i+1)throw new AssertionError("mixed hot board");
            runner.runOnMainSync(m::onBackPressed);
            settle(runner);settle(runner);
            waitHot(runner,m,0,20);
            if(m.items.size()!=20||m.cards.hot.board!=0||!m.cursor.isEmpty())throw new AssertionError("hot back");
            return "PASS hot paging, boards and share";
        }finally{runner.runOnMainSync(m::finish);}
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
            String[][] links={{"https://weibo.com/u/123456","微博 · 读书笔记"},{"https://x.com/example","X · 林间来信"},
                {"https://space.bilibili.com/2345/dynamic","B站 · 光影手记"},{"https://youtube.com/@sample?si=fixture","YouTube · 旅行日记"},
                {"https://t.me/books_sample","Telegram · 周末书单"},
                {"来自酷安 https://www.coolapk.com/u/123456?from=share","酷安 · 示例用户"},
                {"https://www.coolapk.com/t/Android%20玩机","酷安 · Android 玩机"}};
            for(String[] row:links){
                runner.runOnMainSync(()->find(m.screen,"＋ 添加订阅").performClick());
                runner.waitForIdleSync();
                View root=m.sessionDialog.getWindow().getDecorView();
                EditText address=root.findViewWithTag("sourceAddress"),name=root.findViewWithTag("sourceName");
                runner.runOnMainSync(()->address.setText(row[0]));
                Thread.sleep(600);settle(runner);
                if(row==links[2]){
                    runner.runOnMainSync(()->{
                        if(find(root,"全部")!=null||find(root,"动态")!=null||
                            !find(root,"B 站仅订阅该 UP 主的公开视频。").isShown())throw new AssertionError("video only");
                        View retry=find(root,"B 站 · 2345 · 未取得显示名，可自行修改或点此重试");
                        if(retry!=null)retry.performClick();
                    });
                    Thread.sleep(600);settle(runner);
                    capture(runner,"bili");
                }
                runner.runOnMainSync(name::requestFocus);
                if(!row[1].contentEquals(name.getText()))throw new AssertionError("preview");
                if(row==links[6])capture(runner,"coolapk-topic");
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
                        CheckBox replies=(CheckBox)find(root,"包含回复"),reposts=(CheckBox)find(root,"包含转发");
                        if(!replies.isShown()||replies.isChecked()||reposts.isChecked())throw new AssertionError("X defaults");
                        replies.performClick();
                    });
                    Thread.sleep(600);settle(runner);
                    capture(runner,"x-filters");
                    if(!"林间来信（自定义）".contentEquals(name.getText()))throw new AssertionError("overwritten name");
                }
                runner.runOnMainSync(()->m.sessionDialog.getButton(-1).performClick());
                settle(runner);settle(runner);
                if(m.sessionDialog!=null&&m.sessionDialog.isShowing())throw new AssertionError("submit");
            }
            String sources=h.get("sources").getJSONArray("sources").toString();
            for(String[] row:links)if(row!=links[1]&&!sources.contains(row[1]))throw new AssertionError("name");
            if(!sources.contains("林间来信（自定义）"))throw new AssertionError("custom title");
            verifySaved(runner,m,h);
            Thread.sleep(3600);
            capture(runner,"sources");
            if(find(m.screen,"＋ 新建分组")!=null)throw new AssertionError("group outside tab");
            runner.runOnMainSync(()->find(m.screen,"我的分组").performClick());
            capture(runner,"groups");
            if(find(m.screen,"＋ 新建分组")==null)throw new AssertionError("group action");
            if(android.os.Build.VERSION.SDK_INT>=29){
                JSONObject remove=byName(h,"Telegram · 周末书单");
                runner.runOnMainSync(()->{
                    android.app.AlertDialog edit=SourceEditor.edit(m,remove);
                    find(edit.getWindow().getDecorView(),"删除订阅").performClick();
                });
                settle(runner);
                capture(runner,"delete");
                runner.runOnMainSync(()->{
                    for(View v:android.view.inspector.WindowInspector.getGlobalWindowViews()){
                        View confirm=find(v,"删除");
                        if(confirm!=null&&confirm.isShown()){confirm.performClick();return;}
                    }
                    throw new AssertionError("missing confirmation");
                });
                settle(runner);settle(runner);
                if(h.get("sources").getJSONArray("sources").toString().contains("Telegram · 周末书单"))
                    throw new AssertionError("deleted subscription still listed");
            }
            tabs(runner,m,h);
            return "PASS subscriptions and tabs";
        }finally{runner.runOnMainSync(m::finish);}
    }
    private static JSONObject byName(Hub h,String name) throws Exception {
        JSONArray rows=h.get("sources").getJSONArray("sources");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            if(name.equals(row.optString("name")))return row;
        }
        throw new AssertionError("missing fixture");
    }
    private static void verifySaved(android.app.Instrumentation runner,Main m,Hub h) throws Exception {
        JSONObject user=byName(h,"酷安 · 示例用户"),topic=byName(h,"酷安 · Android 玩机");
        if(!"酷安用户".equals(SourceGroups.type(user))||!"123456".equals(user.getString("value"))||
                !"酷安话题".equals(SourceGroups.type(topic))||!"Android 玩机".equals(topic.getString("value")))
            throw new AssertionError("Coolapk source identity");
        runner.runOnMainSync(()->{
            android.app.AlertDialog edit=SourceEditor.edit(m,topic);
            View root=edit.getWindow().getDecorView();
            if(find(root,"Android 玩机")==null)throw new AssertionError("Coolapk topic editor");
            edit.dismiss();
        });
        if(!"bili_video".equals(byName(h,"B站 · 光影手记").getString("kind")))throw new AssertionError("Bili conversion");
        JSONObject row=byName(h,"林间来信（自定义）");
        if(!row.getBoolean("include_replies")||row.getBoolean("include_reposts"))throw new AssertionError("X add");
        runner.runOnMainSync(()->{
            android.app.AlertDialog edit=SourceEditor.edit(m,row);
            View root=edit.getWindow().getDecorView();
            CheckBox replies=(CheckBox)find(root,"包含回复"),reposts=(CheckBox)find(root,"包含转发");
            if(!replies.isChecked()||reposts.isChecked())throw new AssertionError("X edit state");
            replies.performClick();reposts.performClick();edit.getButton(-1).performClick();
        });
        settle(runner);settle(runner);
        JSONObject updated=byName(h,"林间来信（自定义）");
        if(updated.getBoolean("include_replies")||!updated.getBoolean("include_reposts"))throw new AssertionError("X edit");
    }
    private static String verifyPending(android.app.Instrumentation runner,Main m,Hub h) throws Exception {
        JSONObject issue=new JSONObject().put("error","feed_unavailable").put("reason","guest_unavailable");
        if(Hub.specificProblem(422,issue).supportsPending)throw new AssertionError("old Hub");
        Hub.Problem remote=Hub.specificProblem(422,issue.put("supports_pending",true)).asRemote();
        if(!remote.remote||!remote.supportsPending||!SourceStatus.failure("x",remote).contains("X 公开访问"))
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
                if(!bili)find(root,"包含转发").performClick();
            });
            Thread.sleep(650);settle(runner);
            for(int n=0;n<2;n++){
                runner.runOnMainSync(()->m.sessionDialog.getButton(-1).performClick());
                settle(runner);
                TextView offer=find(root,"保存为待验证");
                if(!m.sessionDialog.isShowing()||!link.contentEquals(address.getText())||
                        !custom.contentEquals(name.getText())||offer==null||!offer.isShown())
                    throw new AssertionError("failed draft or offer");
                String before=h.get("sources").getJSONArray("sources").toString();
                if(before.contains(custom))throw new AssertionError("premature pending write");
            }
            capture(runner,bili?"video-pending":"visitor");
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
            if(waiting!=1||added!=0)throw new AssertionError("pending receipt");
            if(!bili&&!byName(h,custom).getBoolean("include_reposts"))throw new AssertionError("pending filters");
        }
        capture(runner,"pending");
        return "PASS pending";
    }
    private static View tab(Main m,int index){
        return ((ViewGroup)m.screen.getChildAt(m.screen.getChildCount()-1)).getChildAt(index);
    }
    private static int[] header(Main m){
        ViewGroup bar=(ViewGroup)m.screen.getChildAt(0);
        int[] values=new int[8];
        for(int i=0;i<2;i++){
            View v=bar.getChildAt(i+2);
            if(!(v instanceof ImageView)||v.getWidth()!=m.dp(48)||v.getHeight()!=m.dp(48))
                throw new AssertionError("header size");
            values[i*4]=v.getLeft();values[i*4+1]=v.getTop();
            values[i*4+2]=v.getPaddingLeft();values[i*4+3]=v.getPaddingTop();
        }
        return values;
    }
    private static void tabs(android.app.Instrumentation runner,Main m,Hub h)throws Exception{
        int[] expected=header(m);
        runner.runOnMainSync(()->tab(m,0).performClick());
        settle(runner);settle(runner);capture(runner,"reading");
        if(!java.util.Arrays.equals(header(m),expected))throw new AssertionError("reading icons");
        runner.runOnMainSync(()->tab(m,1).performClick());
        settle(runner);capture(runner,"favorites");
        if(!java.util.Arrays.equals(header(m),expected))throw new AssertionError("favorite icons");
        boolean[] warm=new boolean[2];
        runner.runOnMainSync(()->{
            tab(m,0).performClick();
            warm[0]=!m.loading&&m.tab==0&&!m.items.isEmpty();
            tab(m,1).performClick();
            warm[1]=!m.loading&&m.tab==1;
        });
        if(!warm[0]||!warm[1])throw new AssertionError("hot tabs");
        TabPages recent=new TabPages();
        String key="items?filter=starred";
        JSONObject sample=new JSONObject().put("items",new org.json.JSONArray().put(new JSONObject()
                .put("id","fixture").put("read",false)));
        recent.save(h,1,key,h.network(),false,sample);
        if(recent.lookup(h,1,key)==null)throw new AssertionError("cache");
        recent.reconcile(new JSONObject().put("fixture",new JSONObject().put("read",true)));
        if(recent.lookup(h,1,key)!=null)throw new AssertionError("stale item");
        recent.save(h,1,key,h.network()+1,false,sample);
        if(recent.lookup(h,1,key)!=null)throw new AssertionError("network changed");
    }
    static TextView find(View view,String label){
        if(view instanceof TextView t&&t.getText().toString().equals(label))return t;
        if(view instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++){
            TextView match=find(g.getChildAt(i),label);
            if(match!=null)return match;
        }
        return null;
    }
    private static void partialStatus(Main page) throws JSONException {
        JSONObject row=new JSONObject().put("name","样例").put("enabled",true).put("kind","x")
                .put("include_replies",true).put("include_reposts",true).put("status","ok");
        String notice="本次可能缺少回复或转发";
        LinearLayout body=page.box(false);
        for(Object flag:new Object[]{null,false,"true",true}){
            body.removeAllViews();
            page.sourceRow(body,row.put("x_partial",flag));
            if((find(body,notice)!=null)!=Boolean.TRUE.equals(flag)||SourceGroups.failed(row))
                throw new AssertionError("optional X status");
        }
        body.removeAllViews();
        page.sourceRow(body,row.put("status","timeout").put("include_reposts",false));
        if(find(body,"本次可能缺少回复")==null||find(body,"来源响应超时 · "+page.retryTime(row))==null||
                !SourceGroups.failed(row))throw new AssertionError("X failure hidden");
        body.removeAllViews();
        page.sourceRow(body,row.put("status","pending").put("include_replies",false).put("include_reposts",true));
        if(find(body,"本次可能缺少转发")==null||find(body,page.validationHint(row))==null)
            throw new AssertionError("X pending hidden");
        body.removeAllViews();
        page.sourceRow(body,row.put("kind","weibo"));
        if(find(body,"本次可能缺少转发")!=null)throw new AssertionError("non X status");
    }
    static void verify(Main page){
        SourceLink topic=SourceInput.parse("https://coolapk.com/t/玩机");
        JSONArray samples=new JSONArray().put("一\n二").put("三").put("四").put("五");
        if(!"酷安 · 玩机\n· 一 二\n· 三\n· 四".equals(SourceForm.previewText(topic,samples)))
            throw new AssertionError("Coolapk samples");
        if(java.util.Arrays.asList(SourceEditor.availableTypes(false)).contains("B 站动态")||
            !java.util.Arrays.asList(SourceEditor.availableTypes(true)).contains("B 站动态"))
            throw new AssertionError("legacy Bili entry");
        try{
            partialStatus(page);
            XFilters old=new XFilters(page,null);
            old.supported=false;old.showFor("x");
            JSONObject data=new JSONObject();
            old.options("x").write(data);
            if(data.length()!=0||old.replies.getVisibility()!=View.GONE)throw new AssertionError("legacy X contract");
            old.supported=true;
            old.options("bili_video").write(data);
            if(data.length()!=0)throw new AssertionError("non X contract");
            old.options("x").write(data);
            if(data.getBoolean("include_replies")||data.getBoolean("include_reposts"))
                throw new AssertionError("X default payload");
        }catch(JSONException e){throw new AssertionError(e);}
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
