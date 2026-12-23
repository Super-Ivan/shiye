package cn.shiye.reader;

import android.app.Instrumentation;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.widget.TextView;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 仅供临时模拟器。外部夹具在标记出现后把蜂窝切到 Wi-Fi，公网占位域名不可达。 */
final class RoamingCheck {
    static String run(Instrumentation test,String cert,String password)throws Exception{
        Hub h=new Hub(test.getTargetContext());
        if(h.paired()||h.saved.any()||cert==null||password==null)throw new AssertionError("empty lab");
        ConnectivityManager cm=h.ctx.getSystemService(ConnectivityManager.class);
        long old=h.network();
        if(old==0||!cm.getNetworkCapabilities(cm.getActiveNetwork()).hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
            throw new AssertionError("cellular fixture");
        // 使用临时 Hub 生成合法的加密线路，模拟由公网登录并取得 LAN 提示的现有账号。
        h.finishPair(h.prepareLogin("https://127.0.0.1:19243","alice",password,cert,h.generation()));
        h.syncRoutes();
        if(!h.routesEnabled()||!h.addresses()[1].contains("read.invalid"))throw new AssertionError("fixture");
        h.prefs.edit().putInt("loginRoute",RoutePolicy.DIRECT).apply();
        try(java.io.FileOutputStream ready=h.ctx.openFileOutput("roam-ready",0)){ready.write(1);}
        long deadline=SystemClock.elapsedRealtime()+25000;
        while(SystemClock.elapsedRealtime()<deadline){
            NetworkCapabilities caps=cm.getNetworkCapabilities(cm.getActiveNetwork());
            if(h.network()!=old&&caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))break;
            Thread.sleep(200);
        }
        if(h.network()==old||!cm.getNetworkCapabilities(cm.getActiveNetwork()).hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
            throw new AssertionError("wifi fixture");
        boolean remote=h.remoteActive();
        boolean lan=false;
        try{lan=h.inspectRoute(Hub.AUTO,false).getInt("line")==RoutePolicy.LAN;}
        catch(java.io.IOException expected){/* 两个 .invalid 地址理应不可达。 */}
        if(!h.paired())throw new AssertionError("lost session");
        Main m=(Main)test.startActivitySync(new Intent(test.getTargetContext(),Main.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        CountDownLatch release=new CountDownLatch(1);
        boolean[] expanded={false,false};
        try{
            Hub.IO.submit(()->release.await(15,TimeUnit.SECONDS));
            test.runOnMainSync(()->{
                m.connections();
                TextView details=SourceFormCheck.find(m.screen,"连接详情  ▾");
                expanded[0]=details!=null&&details.isEnabled()&&details.performClick()
                        &&SourceFormCheck.find(m.screen,"更换服务器").isEnabled();
                m.connections();
                expanded[1]=SourceFormCheck.find(m.screen,"连接详情  ▴")!=null;
            });
        }finally{
            release.countDown();
            test.runOnMainSync(m::finish);
            test.waitForIdleSync();
        }
        String flags="remote="+remote+" LAN="+lan+" details="+expanded[0]+" kept="+expanded[1];
        if(!remote||lan||!expanded[0]||!expanded[1])return "FAIL "+flags;
        Hub.IO.submit(()->{}).get(25,TimeUnit.SECONDS);
        if(h.inspectRoute(RoutePolicy.LAN,true).getInt("line")!=RoutePolicy.LAN||h.remoteActive())
            throw new AssertionError("manual LAN");
        if(!h.get("items?filter=following").has("items"))throw new AssertionError("manual list");
        return "PASS cellular to Wi-Fi, "+flags+", manual LAN";
    }
}
