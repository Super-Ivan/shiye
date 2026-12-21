package cn.shiye.reader;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.util.Locale;

/** 仅在 :x 进程内创建 WebView。X 网页不会获得拾页的设备凭据。 */
public final class XPage extends ReaderActivity {
    static final String RETURN="cn.shiye.reader.RETURN_FROM_X";
    private static final String EXTRA="android.support.customtabs.extra.";
    private static final int[] TABS={R.id.x_tab_book,R.id.x_tab_save,R.id.x_tab_rss};
    static int returnTab(Intent intent){
        int view=intent.getIntExtra(EXTRA+"EXTRA_REMOTEVIEWS_CLICKED_ID",0);
        for(int i=0;i<TABS.length;i++)if(TABS[i]==view)return i;
        return intent.getIntExtra("tab",-1);
    }
    static void browserNavigation(Activity a,Bundle extras){
        RemoteViews nav=new RemoteViews(a.getPackageName(),R.layout.x_tabs);
        // 固定回调组件和 data，只使用点击的栏目编号。
        Intent target=new Intent(a,Main.class).setAction(RETURN).setData(Uri.parse("shiye://navigation/x"))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_NO_ANIMATION);
        int flags=PendingIntent.FLAG_UPDATE_CURRENT;
        if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
        extras.putParcelable(EXTRA+"EXTRA_REMOTEVIEWS",nav);
        extras.putIntArray(EXTRA+"EXTRA_REMOTEVIEWS_VIEW_IDS",TABS);
        extras.putParcelable(EXTRA+"EXTRA_REMOTEVIEWS_PENDINGINTENT",PendingIntent.getActivity(a,743,target,flags));
        extras.putInt(EXTRA+"SECONDARY_TOOLBAR_COLOR",Main.PAPER);
    }
    static final String HOME="https://x.com/home";
    private static final String[] MODES={"拾页内嵌浏览器","浏览器兼容模式","X 官方客户端"};
    private static boolean initialized;
    private WebView web;
    private FrameLayout frame;
    private TextView notice;
    private AlertDialog signIn;
    private ProgressBar progress;
    private View full;
    private WebChromeClient.CustomViewCallback callback;

    static SharedPreferences config(Context c){return c.getSharedPreferences("platforms",MODE_PRIVATE);}
    static void bindNavigation(Main m){
        // 即使 X 使用外部浏览器或客户端，也可从对应栏目管理，无需回登录页。
        View last=m.screen.getChildAt(m.screen.getChildCount()-1);
        if(!(last instanceof LinearLayout tabs)||tabs.getChildCount()!=4)return;
        View x=tabs.getChildAt(3);
        x.setOnLongClickListener(v->{settings(m);return true;});
        x.setTooltipText("长按设置 X 打开方式");
    }
    static void settings(Activity a){
        boolean embedded=a instanceof XPage;
        String[] choices={MODES[0]+(Build.VERSION.SDK_INT<28?"（需 Android 9）":""),MODES[1],MODES[2],"隐藏 X 入口"};
        int current=embedded?0:config(a).getInt("xMode",Build.VERSION.SDK_INT<28?1:0);
        new AlertDialog.Builder(a).setTitle("X 打开方式")
            .setSingleChoiceItems(choices,current,(dialog,index)->{
                if(index==0&&Build.VERSION.SDK_INT<28){message(a,"这台手机请使用兼容模式");return;}
                dialog.dismiss();
                if(embedded){
                    ResultReceiver receiver=a.getIntent().getParcelableExtra("remember");
                    if(receiver==null){message(a,"请长按拾页底部的 X 推荐设置");return;}
                    receiver.send(index,null);
                    if(index!=0)a.finish();
                }else if(a instanceof Main m){
                    config(a).edit().putInt("xMode",index).apply();
                    if(m.hub.paired())m.home();else m.pair();
                }
            }).setNegativeButton("取消",null).show();
    }
    static void open(Activity a){
        int mode=config(a).getInt("xMode",Build.VERSION.SDK_INT<28?1:0);
        if(mode==2&&official(a,HOME))return;
        if(mode!=0||Build.VERSION.SDK_INT<28){compatible(a,HOME);return;}
        SharedPreferences prefs=config(a);
        java.lang.ref.WeakReference<Activity> owner=new java.lang.ref.WeakReference<>(a);
        // 仅由主进程保存偏好，不跨进程共享或复制 Cookie。
        ResultReceiver remember=new ResultReceiver(new Handler(Looper.getMainLooper())){
            @Override protected void onReceiveResult(int code,Bundle data){
                if(code<0||code>3)return;
                prefs.edit().putInt("xMode",code).apply();
                if(code==3&&owner.get() instanceof Main m&&!m.isFinishing()&&!m.isDestroyed()&&m.hub.paired())
                    m.home();
            }
        };
        a.startActivity(new Intent(a,XPage.class).putExtra("remember",remember)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }
    static void message(Context c,String text){Toast.makeText(c,text,Toast.LENGTH_SHORT).show();}
    static boolean official(Activity a,String url){
        try{
            a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).setPackage("com.twitter.android"));
            return true;
        }catch(ActivityNotFoundException|SecurityException e){message(a,"未能打开 X 客户端，尝试浏览器");return false;}
    }
    static boolean compatible(Activity a,String url){
        PackageManager pm=a.getPackageManager();
        Intent view=new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo def=pm.resolveActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://example.org/")),PackageManager.MATCH_DEFAULT_ONLY);
        String preferred=def==null?null:def.activityInfo.packageName;
        String provider=null;
        for(ResolveInfo info:pm.queryIntentServices(new Intent("android.support.customtabs.action.CustomTabsService"),0)){
            String pkg=info.serviceInfo.packageName;
            if(pm.resolveActivity(new Intent(view).setPackage(pkg),PackageManager.MATCH_DEFAULT_ONLY)==null)continue;
            if(provider==null||pkg.equals(preferred)||"com.android.chrome".equals(pkg))provider=pkg;
            if(pkg.equals(preferred))break;
        }
        if(provider!=null){
            Bundle extras=new Bundle();
            extras.putBinder("android.support.customtabs.extra.SESSION",null);
            extras.putInt("android.support.customtabs.extra.TOOLBAR_COLOR",Main.PAPER);
            browserNavigation(a,extras);
            try{a.startActivity(new Intent(view).setPackage(provider).putExtras(extras));return true;}
            catch(ActivityNotFoundException|SecurityException ignored){}
        }
        try{a.startActivity(Intent.createChooser(view,"打开网页"));return true;}
        catch(ActivityNotFoundException e){message(a,"没有可用的浏览器");return false;}
    }
    static boolean trusted(String raw){
        try{
            java.net.URI u=new java.net.URI(raw).parseServerAuthority();
            String h=u.getHost().toLowerCase(Locale.ROOT);
            return "https".equalsIgnoreCase(u.getScheme())&&u.getRawUserInfo()==null&&(u.getPort()==443||u.getPort()==-1)
                &&(h.equals("x.com")||h.endsWith(".x.com")||h.equals("twitter.com")||h.endsWith(".twitter.com"));
        }catch(Exception e){return false;}
    }
    static boolean identity(Uri uri){
        String host=uri.getHost();
        return "accounts.google.com".equalsIgnoreCase(host)||"appleid.apple.com".equalsIgnoreCase(host)
            ||"account.apple.com".equalsIgnoreCase(host);
    }
    private void browserLogin(){
        if(isFinishing()||isDestroyed()||signIn!=null&&signIn.isShowing())return;
        LinearLayout panel=box(false);pad(panel,22,12);
        panel.addView(text("请在浏览器打开的 X 首页点「登录」，再选「使用 Google 继续」或 Apple。登录后留在浏览器查看推荐，内嵌页不会同步登录状态。",15,INK,false));
        gap(panel,12);
        CheckBox remember=new CheckBox(this);
        remember.setText("以后点 X 推荐直接用浏览器");
        remember.setChecked(true);
        panel.addView(remember);
        panel.addView(text("长按拾页底部的「X 推荐」可切回内嵌模式。",13,MUTED,false));
        signIn=new AlertDialog.Builder(this).setTitle("在浏览器中登录 X").setView(panel)
            .setNegativeButton("取消",null).setPositiveButton("打开 X 首页",(d,n)->{
                // 不转发 WebView 发起的第三方授权地址或任何参数。由同一浏览器从首页开始完整流程。
                if(!compatible(this,HOME))return;
                ResultReceiver receiver=getIntent().getParcelableExtra("remember");
                if(remember.isChecked()&&receiver!=null)receiver.send(1,null);
                finish();
            }).show();
    }
    String current(){
        String raw=web==null?null:web.getUrl();
        if(!trusted(raw))return HOME;
        Uri u=Uri.parse(raw);
        return u.buildUpon().clearQuery().fragment(null).build().toString();
    }
    void more(){
        String[] actions={"复制当前链接","分享链接","使用 Google / Apple 登录","在 X 客户端打开","清除内嵌 X 登录状态","回到 X 首页","网页后退","X 打开方式"};
        new AlertDialog.Builder(this).setTitle(Uri.parse(current()).getHost()).setItems(actions,(d,n)->{
            switch(n){
                case 0 -> {getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("X",current()));message(this,"已复制链接");}
                case 1 -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,current()),"分享链接"));
                case 2 -> browserLogin();
                case 3 -> {if(!official(this,current()))compatible(this,current());}
                case 4 -> clearLogin();
                case 5 -> goHome();
                case 6 -> onBackPressed();
                case 7 -> settings(this);
            }
        }).show();
    }
    void clearLogin(){
        if(!initialized){message(this,"独立网页环境尚未启动");return;}
        new AlertDialog.Builder(this).setTitle("清除内嵌 X 的登录状态？")
            .setMessage("将关闭此页面并清除独立网页的 Cookie 和网站存储。系统浏览器、X 客户端及拾页账号不受影响。")
            .setNegativeButton("取消",null).setPositiveButton("清除",(d,n)->{
                if(web!=null){web.stopLoading();web.clearCache(true);web.clearHistory();dispose();}
                WebStorage.getInstance().deleteAllData();
                CookieManager cm=CookieManager.getInstance();
                cm.removeAllCookies(done->{cm.flush();message(this,"已清除内嵌登录状态");finish();});
            }).show();
    }
    void status(String s){notice.setText(s);notice.setVisibility(s.isEmpty()?View.GONE:View.VISIBLE);}
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        screen=box(false);screen.setBackgroundColor(PAPER);
        LinearLayout root=screen;
        LinearLayout bar=header("X 推荐",false);
        button(bar,R.drawable.ic_reload,"刷新",()->{if(web!=null)web.reload();else recreate();});
        button(bar,R.drawable.ic_more,"更多",this::more);
        FrameLayout rule=new FrameLayout(this);rule.setBackgroundColor(RULE);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);rule.addView(progress,-1,-1);
        root.addView(rule,-1,dp(2));
        notice=new TextView(this);notice.setTextColor(Main.GREEN);notice.setPadding(dp(16),dp(12),dp(16),dp(12));
        notice.setOnClickListener(v->browserLogin());root.addView(notice);
        frame=new FrameLayout(this);root.addView(frame,new LinearLayout.LayoutParams(-1,0,1));
        navigation(3,true,n->{if(n==3)goHome();else switchTab(n);});
        setContentView(root);
        try{
            if(Build.VERSION.SDK_INT<28){finish();return;}
            if(!initialized){WebView.setDataDirectorySuffix("x_reader");initialized=true;}
            web=new WebView(this);frame.addView(web);
            WebSettings s=web.getSettings();s.setAllowFileAccess(false);s.setAllowContentAccess(false);
            s.setDomStorageEnabled(true);s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            s.setJavaScriptEnabled(true);s.setJavaScriptCanOpenWindowsAutomatically(false);
            CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
            web.setWebChromeClient(new WebChromeClient(){
                @Override public void onProgressChanged(WebView v,int n){progress.setProgress(n);progress.setVisibility(n>=100?View.INVISIBLE:View.VISIBLE);}
                @Override public void onShowCustomView(View v,CustomViewCallback cb){
                    if(full!=null){cb.onCustomViewHidden();return;}
                    full=v;callback=cb;getWindow().addContentView(v,new ViewGroup.LayoutParams(-1,-1));
                }
                @Override public void onHideCustomView(){exitFull();}
            });
            web.setWebViewClient(new WebViewClient(){
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest req){
                    // 手机手填的 LAN HTTP 例外不用于内嵌浏览器，包括表单和子资源。
                    return "http".equalsIgnoreCase(req.getUrl().getScheme())?
                            new WebResourceResponse("text/plain","UTF-8",new java.io.ByteArrayInputStream(new byte[0])):null;
                }
                @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                    String dest=req.getUrl().toString();
                    if(identity(req.getUrl())){
                        if(req.isForMainFrame())browserLogin();
                        return true;
                    }
                    if(trusted(dest))return false;
                    if(req.isForMainFrame()&&"https".equals(req.getUrl().getScheme())&&req.getUrl().getHost()!=null){
                        new AlertDialog.Builder(XPage.this).setTitle("打开外部网页？")
                            .setMessage(req.getUrl().getHost()+"\n如无法登录，请在兼容模式中登录 X。")
                            .setNegativeButton("取消",null).setPositiveButton("打开原文",(d,n)->Original.open(XPage.this,dest)).show();
                    }
                    return true;
                }
                @Override public void onPageStarted(WebView v,String url,android.graphics.Bitmap icon){
                    if(url!=null&&url.regionMatches(true,0,"http:",0,5)){v.stopLoading();return;}
                    if(identity(Uri.parse(url))){v.stopLoading();browserLogin();return;}
                    status("");
                }
                @Override public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError e){
                    if(req.isForMainFrame())failed();
                }
                @Override public void onReceivedHttpError(WebView v,WebResourceRequest req,WebResourceResponse res){
                    if(req.isForMainFrame())failed();
                }
                @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){exitFull();dispose();failed();return true;}
            });
            if(state==null||web.restoreState(state)==null)web.loadUrl(HOME);
        }catch(RuntimeException|LinkageError e){dispose();failed();}
    }
    void failed(){progress.setVisibility(View.GONE);status("X 网页暂时无法加载。请检查手机网络，或点这里使用兼容模式。");}
    void goHome(){if(web==null)recreate();else web.loadUrl(HOME);}
    void switchTab(int tab){
        startActivity(new Intent(this,Main.class).setAction(RETURN).putExtra("tab",tab)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);}
    void exitFull(){
        if(full==null)return;
        ((ViewGroup)full.getParent()).removeView(full);full=null;
        WebChromeClient.CustomViewCallback cb=callback;callback=null;cb.onCustomViewHidden();
    }
    @Override public void onBackPressed(){
        if(full!=null)exitFull();else if(web!=null&&web.canGoBack())web.goBack();else switchTab(-1);
    }
    @Override protected void onPause(){if(web!=null){web.onPause();CookieManager.getInstance().flush();}super.onPause();}
    @Override protected void onResume(){super.onResume();if(web!=null)web.onResume();}
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);if(web!=null)web.saveState(out);}
    void dispose(){if(web!=null){frame.removeView(web);web.destroy();web=null;}}
    @Override protected void onDestroy(){exitFull();dispose();super.onDestroy();}
}
