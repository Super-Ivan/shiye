package cn.shiye.reader;

import android.app.Activity;
import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.net.URI;

public class Original extends ReaderActivity {
    private WebView web;
    private TextView domain,error;
    private ProgressBar progress;
    private String current;
    static String weeklyEdition(String address){
        if(address==null)return "";
        java.util.regex.Matcher weekly=java.util.regex.Pattern.compile(
                "https://www\\.ruanyifeng\\.com/blog/[0-9]{4}/[0-9]{2}/weekly-issue-([1-9][0-9]{0,4})\\.html").matcher(address);
        return weekly.matches()?"https://github.com/ruanyf/weekly/blob/master/docs/issue-"+weekly.group(1)+".md":"";
    }
    WebView createBrowser(){return new WebView(this);}

    private static boolean valid(String raw){
        try{
            URI u=URI.create(raw).parseServerAuthority();
            return "https".equalsIgnoreCase(u.getScheme()) && u.getHost()!=null && u.getRawUserInfo()==null;
        }catch(Exception e){return false;}
    }
    static void open(Activity a,String url){
        open(a,url,"");
    }
    static void open(Activity a,String url,String http){
        if(valid(url))a.startActivity(new Intent(a,Original.class).putExtra("url",url).putExtra("http",http));
        else Toast.makeText(a,"无法打开此地址",Toast.LENGTH_SHORT).show();
    }
    int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    TextView label(String title){
        TextView v=new TextView(this);
        v.setText(title);v.setTextColor(Main.GREEN);v.setTextSize(15);
        v.setPadding(dp(10),dp(10),dp(10),dp(10));v.setGravity(Gravity.CENTER);
        v.setMinHeight(dp(48));return v;
    }
    void action(LinearLayout row,String title,Runnable f){
        TextView v=label(title);v.setOnClickListener(b->f.run());
        row.addView(v,new LinearLayout.LayoutParams(0,-2,1));
    }
    void showUrl(String url){
        if(!valid(url))return;
        current=url;domain.setText(Uri.parse(url).getAuthority());
    }
    void external(){
        Intent i=new Intent(Intent.ACTION_VIEW,Uri.parse(current)).addCategory(Intent.CATEGORY_BROWSABLE);
        try{startActivity(Intent.createChooser(i,"在浏览器打开"));}
        catch(ActivityNotFoundException e){Toast.makeText(this,"没有可用的浏览器",Toast.LENGTH_SHORT).show();}
    }
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(!bindSession(state))return;
        String url=state==null?null:state.getString("retryUrl");
        if(!valid(url))url=getIntent().getStringExtra("url");
        if(!valid(url)){finish();return;}
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Main.PAPER);
        LinearLayout bar=new LinearLayout(this);
        TextView close=label("关闭");close.setOnClickListener(v->finish());bar.addView(close);
        domain=label("");domain.setTextColor(Main.INK);domain.setSingleLine();domain.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        bar.addView(domain,new LinearLayout.LayoutParams(0,-2,1));showUrl(url);
        TextView reload=label("刷新");reload.setOnClickListener(v->{
            if(web==null)recreate();else web.reload();
        });bar.addView(reload);
        root.addView(bar);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        root.addView(progress,-1,dp(3));
        error=label("网页加载失败，可刷新或在浏览器打开");error.setVisibility(View.GONE);root.addView(error);
        FrameLayout area=new FrameLayout(this);
        root.addView(area,new LinearLayout.LayoutParams(-1,0,1));
        String edition=weeklyEdition(url);
        if(!edition.isEmpty()){
            TextView alternative=label("阅读作者 GitHub 版 ↗");
            alternative.setBackgroundColor(0xffe6f2ec);
            alternative.setOnClickListener(v->open(this,edition));
            root.addView(alternative,-1,-2);
        }
        LinearLayout actions=new LinearLayout(this);
        action(actions,"复制链接",()->{
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("原文",current));
            if(android.os.Build.VERSION.SDK_INT<33)Toast.makeText(this,"链接已复制",Toast.LENGTH_SHORT).show();
        });
        action(actions,"在浏览器打开",this::external);root.addView(actions);
        setContentView(root);
        try{
            web=createBrowser();
            area.addView(web);
            configure(state,url);
        }catch(RuntimeException|LinkageError ex){
            unavailable(area,"应用内浏览器无法启动。请检查系统 WebView 是否已启用，再点刷新。");
        }
    }
    private void unavailable(ViewGroup area,String message){
        dispose();
        error.setVisibility(View.GONE);progress.setVisibility(View.GONE);
        area.addView(label(message+"\n\n也可以复制链接，或选择在浏览器打开。"),-1,-1);
    }
    private void configure(Bundle state,String url){
        WebSettings opts=web.getSettings();
        opts.setAllowFileAccess(false);opts.setAllowContentAccess(false);
        opts.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        opts.setSupportMultipleWindows(false);opts.setJavaScriptCanOpenWindowsAutomatically(false);
        // 兼容动态原文。浏览器不注入原生接口、设备令牌或 Hub 请求头。
        opts.setJavaScriptEnabled(true);
        opts.setDomStorageEnabled(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebChromeClient(new WebChromeClient(){
            @Override public void onProgressChanged(WebView v,int n){
                progress.setProgress(n);progress.setVisibility(n==100?View.INVISIBLE:View.VISIBLE);
            }
        });
        web.setWebViewClient(createClient());
        if(state==null||web.restoreState(state)==null)web.loadUrl(url);
        else showUrl(web.getUrl());
    }
    WebViewClient createClient(){return new ReaderClient();}
    class ReaderClient extends WebViewClient {
            @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail detail){
                if(v==web&&v.getParent() instanceof ViewGroup)
                    unavailable((ViewGroup)v.getParent(),"网页已停止响应，点刷新重试。");
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest req){
                // 手机手填的 LAN HTTP 例外不用于内嵌浏览器，包括表单和子资源。
                return "http".equalsIgnoreCase(req.getUrl().getScheme())?
                        new WebResourceResponse("text/plain","UTF-8",new java.io.ByteArrayInputStream(new byte[0])):null;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                return !valid(req.getUrl().toString());
            }
            @Override public void onPageStarted(WebView v,String address,Bitmap icon){
                if(address!=null&&address.regionMatches(true,0,"http:",0,5)){v.stopLoading();return;}
                error.setVisibility(View.GONE);showUrl(address);
            }
            @Override public void doUpdateVisitedHistory(WebView v,String address,boolean reload){showUrl(address);}
            @Override public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError e){
                if(!req.isForMainFrame())return;
                String raw=getIntent().getStringExtra("http");
                error.setVisibility(View.VISIBLE);
                error.setText("网页加载失败，可刷新或在浏览器打开");error.setOnClickListener(null);
                if(raw==null||!raw.startsWith("http://")||!("https://"+raw.substring(7)).equals(req.getUrl().toString())
                        ||e.getErrorCode()==WebViewClient.ERROR_FAILED_SSL_HANDSHAKE)return;
                error.setText("HTTPS 连接失败 · 点此选择原始 HTTP 地址");
                error.setOnClickListener(b->new android.app.AlertDialog.Builder(Original.this)
                    .setTitle("在外部浏览器打开 HTTP 原文？")
                    .setMessage(Uri.parse(raw).getHost()+" 的 HTTP 连接未加密，内容可能被查看或修改。请勿输入账号或密码。")
                    .setNegativeButton("取消",null).setPositiveButton("继续",(d,n)->{
                        try{startActivity(Intent.createChooser(new Intent(Intent.ACTION_VIEW,Uri.parse(raw))
                            .addCategory(Intent.CATEGORY_BROWSABLE),"在浏览器打开"));}
                        catch(ActivityNotFoundException ex){Toast.makeText(Original.this,"没有可用的浏览器",Toast.LENGTH_SHORT).show();}
                    }).show());
            }
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        // 渲染进程退出后已无 WebView 历史，刷新仍应打开当前看到的链接。
        if(web==null||web.saveState(out)==null)out.putString("retryUrl",current);
    }
    @Override public void onBackPressed(){if(web!=null&&web.canGoBack())web.goBack();else finish();}
    private void dispose(){
        if(web==null)return;
        if(web.getParent() instanceof ViewGroup)((ViewGroup)web.getParent()).removeView(web);
        web.destroy();web=null;
    }
    @Override protected void onDestroy(){dispose();super.onDestroy();}
}
