package cn.shiye.reader;

import android.app.*;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

public class Main extends ReaderActivity {
    static final String[] FILTERS={"following","unread","video","hot","all"};
    static final String[] NAMES={"订阅","未读","视频","热榜","全部"};
    ArrayList<JSONObject> items=new ArrayList<>();
    ReadingSections sections;
    ReadingPager pager;
    private TextView sourceHeading;
    private boolean feedComplete;
    private String feedBinding="";
    private void revealNames(boolean complete){
        if(pager!=null)pager.revealNames(complete);
        if(sourceHeading!=null)sourceHeading.setText(complete?sourceName:"阅读");
    }
    private void verifiedNames(boolean complete){
        if(pager!=null&&complete&&feedComplete&&foreground&&hub.paired())
            sections.verifyNames(new ReadingSections.NameScope(hub.generation(),feedBinding,feedNetwork,hub.preference(),feedRemote));
        revealNames(complete);
    }
    private boolean keepColumnNames(String binding,long network){
        if(pager==null||!foreground||!hub.paired())return false;
        boolean remote=hub.remoteActive();
        return (remote?hub.routesEnabled():hub.canReadLocalList())&&
                sections.keepNames(hub.generation(),binding,network,hub.preference(),remote);
    }
    int tab,section,source;
    volatile int version;
    boolean connectionExpanded;
    String query="",sourceName="",cursor="",page="",selected="",cacheKey="";
    boolean searching,loading;
    ListView list;
    TextView note;
    TextView historyLink;
    PublicArchive.Site site;
    AlertDialog readingSettings,sessionDialog;
    // 只复用同一前台页面间刚刚获得的完整首屏。受限线路、分组、搜索和离线页重新核验。
    private final TabPages tabPages=new TabPages();
    private String activeSession;
    private boolean changingSession;
    private String layoutProbeSession="",layoutProbeBinding="";
    private long layoutProbeNetwork=-1,layoutProbeTime;
    private int layoutProbeMode;
    private boolean checkPendingLayout(){
        if(!hub.prefs.contains(ReadingSections.DRAFT))return false;
        String session=hub.generation(),binding=hub.routeBinding();
        long network=hub.network(),now=android.os.SystemClock.elapsedRealtime();
        int mode=hub.preference();
        if(layoutProbeSession.equals(session)&&layoutProbeBinding.equals(binding)&&
                layoutProbeNetwork==network&&layoutProbeMode==mode&&now-layoutProbeTime<60000)return false;
        layoutProbeSession=session;layoutProbeBinding=binding;layoutProbeNetwork=network;
        layoutProbeMode=mode;layoutProbeTime=now;
        return true;
    }
    private LoginPage loginPage;
    PersonalPage personalPage;

    private void closeSensitiveDialog(){
        if(("agent".equals(page)||"personal".equals(page)||"sources".equals(page)||"unreadDesk".equals(page))&&sessionDialog!=null){
            sessionDialog.dismiss();sessionDialog=null;
        }
    }
    CheckBox loginRemember;
    final SharedPreferences.OnSharedPreferenceChangeListener sessionListener=(prefs,key)->{
        if(isDestroyed()||isFinishing()||changingSession)return;
        if(key==null||"iv".equals(key)||"routeIv".equals(key)||"localListBlocked".equals(key)||
                "preferredRoute".equals(key)||"signedOut".equals(key)){
            tabPages.clear();
            if("feed".equals(page)&&(!"localListBlocked".equals(key)||!hub.canReadLocalList())){
                feedComplete=false;revealNames(false);
            }
        }
        if("signedOut".equals(key)&&!hub.paired()){
            activeSession=hub.generation();
            if("pair".equals(page))pair();else checkSession();
        }else if("iv".equals(key)&&!hub.generation().equals(activeSession)){
            // 同一应用可有多个窗口。其他窗口换号后，旧页面及弹窗不能再操作新账户。
            version++;finish();
        }
    };
    void checkSession(){
        if(!hub.paired()&&!"pair".equals(page)){
            pair();
            pairMessage.setText("设备授权已失效，请重新登录");
        }
    }
    EditText serverAddress,searchField;
    TextView profileAction,pairMessage;
    String importedCertificate="";
    static final int OPEN_PROFILE=92,IMPORT_RSS=93,EDIT_SECTIONS=94;
    JSONObject sourceStatus;
    boolean offline;
    private long feedNetwork=-1;
    private boolean feedRemote;
    UnreadDesk.State unreadDesk;
    UnreadDesk deskView;
    private boolean fromUnreadDesk,fromDelivery;
    TextView unreadAction;
    private boolean supportsUnread;

    void invalidateUnread(){
        tabPages.clear();
        Shelf.refresh(this);
    }
    void openDeskItem(JSONObject row){
        if(!"unreadDesk".equals(page))return;
        fromUnreadDesk=true;
        detail(row.optString("id"));
    }
    boolean checkingCache;
    long lastCheck;
    JSONObject opened;
    Cards cards;
    int savedTop,savedIndex;
    ReadingPosition readingPosition;

    private boolean switchingTab,foreground;
    private void selectFeed(int next){
        switchingTab="feed".equals(page)&&source==0&&!searching&&tab!=next;
        try{tab=next;reset();home();}
        finally{switchingTab=false;}
    }
    void begin(String name){
        unreadAction=null;deskView=null;
        if(!"unreadDesk".equals(name)&&!"detail".equals(name)){
            unreadDesk=null;
            fromUnreadDesk=false;
        }
        if(!"connections".equals(name))connectionExpanded=false;
        if(!"feed".equals(name))tabPages.clear();
        cancelReadTap();
        closeSensitiveDialog();
        if(personalPage!=null){personalPage.dispose();personalPage=null;}
        if(loginPage!=null){loginPage.clearSecrets();loginPage=null;}
        if("pair".equals(page)){
            if(sessionDialog!=null)sessionDialog.dismiss();
            sessionDialog=null;
            loginRemember=null;serverAddress=null;profileAction=pairMessage=null;importedCertificate="";
        }
        if(pager!=null){pager.finish();pager.remember();pager=null;}
        if(readingPosition!=null){readingPosition.save();readingPosition=null;}
        opened=null;searchField=null;
        page=name;version++;loading=false;
        screen=box(false);screen.setBackgroundColor(PAPER);setContentView(screen);
    }
    void nav(){
        navigation(tab,XPage.config(this).getInt("xMode",0)!=3,n->{
            if(n==0){readTap();return;}
            cancelReadTap();
            if(n==3){XPage.open(this);return;}
            if(n==1){
                if(tab==1&&source==0&&!searching&&"feed".equals(page)){
                    if(!loading)load(false);
                }else selectFeed(1);
                return;
            }
            tab=n;reset();home();
        });
        XPage.bindNavigation(this);
    }

    private Runnable pendingRead;
    private int readVersion,topVersion=-1;
    private boolean loadingMore,readRequested;
    private void cancelReadTap(){
        if(pendingRead!=null)uiNetwork.removeCallbacks(pendingRead);
        pendingRead=null;
    }
    private void readTap(){
        if(pendingRead!=null&&readVersion==version&&pager!=null){
            cancelReadTap();
            pager.finish();
            savedIndex=savedTop=0;
            // 解除旧首行和滚动惯性，避免刷新提示改变列表高度后恢复旧位置。
            list.setAdapter(cards);
            list.setSelectionFromTop(0,0);
            // 取消旧锚点恢复。首击切页已请求首页时复用该结果，翻页则作废旧回调。
            pager.restoreSpot=false;
            if(loading&&loadingMore){version++;loading=false;}
            topVersion=version;
            if(!loading&&!readRequested)refresh();
            return;
        }
        cancelReadTap();
        boolean entering=pager==null;
        if(entering){
            selectFeed(0);
            if(pager==null)return;
        }
        readRequested=entering&&loading;
        readVersion=version;
        pendingRead=()->{
            pendingRead=null;
            if(readVersion!=version||pager==null)return;
            if(!entering&&!loading){
                pager.remember();pager.restoreSpot=true;topVersion=-1;
                load(false);
            }
        };
        uiNetwork.postDelayed(pendingRead,ViewConfiguration.getDoubleTapTimeout());
    }

    interface Job {JSONObject run() throws Exception;}
    interface Done {void accept(JSONObject result) throws Exception;}
    interface Failed {void accept(Exception error);}
    // 只有可丢弃的页面读取可以在排队期间取消。写入始终遵循原会话与顺序。
    void async(boolean pageRead,Job job,Done done,Failed fail){
        int v=version;
        async(()->pageRead&&v!=version?null:job.run(),done,fail);
    }
    void async(Job job,Done done,Failed fail){dispatch(Hub.IO,job,done,fail);}
    void dispatch(java.util.concurrent.Executor executor,Job job,Done done,Failed fail){
        int v=version;
        String session=hub.generation();
        hub.execute(executor,()->{
            try{
                JSONObject result=job.run();
                runOnUiThread(()->{
                    if(v!=version||isDestroyed()||isFinishing()||!session.equals(hub.generation()))return;
                    try{done.accept(result);}catch(Exception e){fail.accept(e);}
                });
            }catch(Exception ex){
                runOnUiThread(()->{
                    if(v!=version||isDestroyed()||isFinishing()||!session.equals(hub.generation()))return;
                    if(!hub.paired()&&!page.equals("pair")){pair();toast(Hub.message(ex));}
                    else fail.accept(ex);
                });
            }
        });
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        hub=new Hub(this);
        activeSession=hub.generation();
        hub.prefs.registerOnSharedPreferenceChangeListener(sessionListener);
        if(state!=null&&!hub.sessionTag().equals(state.getString("sessionTag"))){
            if(hub.paired())home();else pair();
        }else if(state!=null){
            tab=state.getInt("tab");section=state.getInt("section");
            groupView=state.getBoolean("groupView",false);sourceFilter=state.getString("sourceFilter","");
            source=state.getInt("source");sourceName=state.getString("name","");
            site=PublicArchive.identify(state.getString("archiveHome",""));
            searching=state.getBoolean("searching");query=state.getString("q","");
            selected=state.getString("item","");
            if(!hub.paired()||state.getBoolean("pairing")){
                pair(state.getBoolean("registration",false)?LoginPage.Mode.REGISTER:
                        state.getBoolean("loginMode",true)?LoginPage.Mode.LOGIN:LoginPage.Mode.PAIR);
                loginRemember.setChecked(state.getBoolean("remember",true));
                if(state.containsKey("pairOrigin")&&!state.getBoolean("defaultAddress",false))
                    setProfile(state.getString("pairOrigin",""),state.getString("pairCertificate",""));
            }else if(state.getBoolean("connections"))connections();
            else if(state.getBoolean("checks"))checks();else if(!selected.isEmpty())detail(selected);else home();
        }else enter(getIntent());
    }
    @Override protected void onSaveInstanceState(Bundle s){
        super.onSaveInstanceState(s);
        if(!activeSession.equals(hub.generation()))return;
        s.putString("sessionTag",hub.sessionTag());
        s.putBoolean("groupView",groupView);s.putString("sourceFilter",sourceFilter);
        s.putInt("tab",tab);s.putInt("section",section);s.putInt("source",source);s.putString("name",sourceName);
        if(site!=null)s.putString("archiveHome",site.home);
        s.putBoolean("searching",searching);s.putString("q",query);s.putString("item",selected);
        s.putBoolean("checks","checks".equals(page));
        s.putBoolean("connections","connections".equals(page));
        s.putBoolean("pairing","pair".equals(page));
        // 切到浏览器取码时进程可能被回收。仅保留合法地址及已确认的公开证书。
        if("pair".equals(page)){
            s.putBoolean("loginMode",loginPage.mode==LoginPage.Mode.LOGIN);
            s.putBoolean("registration",loginPage.mode==LoginPage.Mode.REGISTER);
            s.putBoolean("remember",loginRemember.isChecked());
            String draft=LoginPage.draft(serverAddress.getText().toString());
            s.putString("pairOrigin",draft);
            s.putBoolean("defaultAddress",loginPage.defaultAddress);
            if(!draft.isEmpty())s.putString("pairCertificate",importedCertificate);
        }
    }
    private android.net.ConnectivityManager.NetworkCallback watcher;
    private long watched;
    private final Handler uiNetwork=new Handler(Looper.getMainLooper());
    private final Runnable routeChanged=()->{
        if(watcher==null||isDestroyed()||isFinishing())return;
        long current=hub.network();
        if(current==watched)return;
        watched=current;tabPages.clear();
        unreadDesk=null;
        if("unreadDesk".equals(page)&&hub.paired()){
            PublicLogin.clearReads();
            UnreadDesk.show(this);return;
        }
        if("feed".equals(page)&&feedNetwork!=current&&!hub.offlineNames()){
            feedComplete=false;revealNames(false);
        }
        PublicLogin.clearReads();
        if(searchField!=null&&feedNetwork!=current){
            recheckSearch(current);
            return;
        }
        if(current==0||!hub.paired())return;
        if("feed".equals(page)&&feedNetwork!=current&&!searching){
            // 不打断阅读正文或正在编辑的表单，切网后只重取当前列表。
            showFeed(false);
        }else if("connections".equals(page))connections();
        else if("sources".equals(page)&&sessionDialog==null)sources();
    };
    // 保持原输入框、光标和输入法。草稿不得作为新搜索提交，旧网络的回调也不能再填回旧结果。
    void recheckSearch(long network){
        if(searchField==null)return;
        version++;loading=false;loadingMore=false;
        feedNetwork=network;feedBinding=hub.routeBinding();feedComplete=false;
        applyPage(new JSONObject(),false);
        if(!query.equals(searchField.getText().toString().trim()))query="";
        if(network==0)hint("网络已断开，连接后可继续搜索",null);
        else if(query.isEmpty())hint("网络已切换，点搜索查看当前可见内容",null);
        else load(false);
    }
    @Override protected void onStart(){
        super.onStart();
        if(hub==null||watcher!=null)return;
        android.net.ConnectivityManager cm=getSystemService(android.net.ConnectivityManager.class);
        if(cm==null)return;
        watched=hub.network();
        watcher=new android.net.ConnectivityManager.NetworkCallback(){
            private void changed(){
                uiNetwork.removeCallbacks(routeChanged);
                uiNetwork.postDelayed(routeChanged,400);
            }
            @Override public void onAvailable(android.net.Network network){changed();}
            @Override public void onLost(android.net.Network network){changed();}
        };
        try{cm.registerDefaultNetworkCallback(watcher);}catch(RuntimeException ignored){watcher=null;}
    }
    @Override protected void onStop(){
        if(watcher!=null){
            try{getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(watcher);}
            catch(RuntimeException ignored){}
            watcher=null;
        }
        uiNetwork.removeCallbacks(routeChanged);
        super.onStop();
    }

    private long lastRouteCheck;
    private void learnRoutes(){
        long now=SystemClock.elapsedRealtime();
        if(!hub.paired()||hub.routesDisabled()||hub.remoteActive()||hub.routesEnabled()&&hub.publicNetwork(hub.server())||
                lastRouteCheck>0&&now-lastRouteCheck<60000)return;
        lastRouteCheck=now;
        Hub current=hub;
        String session=current.generation();
        current.execute(()->{
            try{
                String before=current.prefs.getString("routeIv","");
                current.syncRoutes();
                if(!before.equals(current.prefs.getString("routeIv","")))
                    runOnUiThread(()->{if(!isDestroyed()&&"connections".equals(page)&&session.equals(current.generation()))connections();});
            }catch(Exception ignored){/* 外出时保留已验证的配置。 */}
        });
    }
    @Override protected void onResume(){
        super.onResume();foreground=true;
        learnRoutes();
        Shelf.foreground(hub);
    }
    @Override protected void onPause(){
        cancelReadTap();
        closeSensitiveDialog();
        Shelf.background();
        if(pager!=null)pager.remember();
        if(readingPosition!=null)readingPosition.save();
        foreground=false;tabPages.clear();
        if(sections!=null)sections.forgetScope();
        super.onPause();
    }
    @Override protected void onDestroy(){
        closeSensitiveDialog();
        if(personalPage!=null)personalPage.dispose();
        if(loginPage!=null)loginPage.clearSecrets();
        hub.prefs.unregisterOnSharedPreferenceChangeListener(sessionListener);
        super.onDestroy();
    }
    @Override protected void onRestart(){
        super.onRestart();
        if(!hub.paired()){checkSession();return;}
        if("pair".equals(page)||"personal".equals(page)||"agent".equals(page))return;
        if("unreadDesk".equals(page)){
            if(deskView!=null&&deskView.stillCurrent())return;
            unreadDesk=null;
            UnreadDesk.show(this);
        }
        else if("connections".equals(page))connections();
        else if("checks".equals(page))checks();
        else if(searchField!=null&&(feedNetwork!=hub.network()||!feedBinding.equals(hub.routeBinding()))){
            recheckSearch(hub.network());
        }else if("feed".equals(page)&&(!feedBinding.equals(hub.routeBinding())||
                feedNetwork!=hub.network())&&!searching){
            // 后台切网时没有回调。即使旧网读取仍在排队，也必须按新网络重新取首屏。
            showFeed(false);
        }else if(!loading){
            // 已缓存的 ID 无法覆盖其他设备刚加入收藏或改回未读的文章。
            if("feed".equals(page)&&pager==null&&stateFilter()&&(!searching||!query.isEmpty())&&
                    list.getFirstVisiblePosition()==0&&
                    (list.getChildCount()==0||list.getChildAt(0).getTop()>=0)){
                lastCheck=0;
                load(false);
            }else checkCache(true);
        }
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        if(XPage.RETURN.equals(intent.getAction())){
            if(!hub.paired()){checkSession();return;}
            int target=XPage.returnTab(intent);
            if(target>=0&&target<3&&target!=tab){tab=target;reset();home();}
            return;
        }
        setIntent(intent);enter(intent);
    }
    void enter(Intent i){
        reset();tab=0;
        if(!hub.paired()){pair();return;}
        if(XPage.RETURN.equals(i.getAction()))tab=Math.max(0,Math.min(2,XPage.returnTab(i)));
        String key=Shelf.clickedItem(hub,i);
        if(key!=null&&key.matches("[a-f0-9]{32}")) detail(key);else home();
    }
    void reset(){
        site=null;fromDelivery=false;
        if(pager!=null)pager.remember();
        selected="";source=0;query="";searching=false;items.clear();savedIndex=savedTop=0;
    }
    @Override public void onBackPressed(){
        if(loginPage!=null&&loginPage.mode==LoginPage.Mode.REGISTER){loginPage.changeTo(LoginPage.Mode.LOGIN);return;}
        if(page.equals("pair")&&hub.paired()){connections();return;}
        if(page.equals("personal")){connections();return;}
        if(page.equals("agent")){sources();return;}
        if(page.equals("connections")){home();return;}
        if(page.equals("checks")){connections();return;}
        if(page.equals("unreadDesk")){
            selected="";tabPages.clear();showFeed(false);return;
        }
        if(page.equals("detail")){
            selected="";
            if(fromUnreadDesk){fromUnreadDesk=false;UnreadDesk.show(this);return;}
            if(items.isEmpty())home();else showFeed(true);
        }else if(searching){searching=false;query="";showFeed(false);}
        else if(pager!=null&&cards.hot!=null&&cards.hot.board!=0)cards.hot.select(0);
        else if(source!=0&&fromDelivery){tab=2;reset();AgentPage.show(this);}
        else if(source!=0){tab=2;reset();home();}
        else if(tab!=0){tab=0;reset();home();}
        else if(!isTaskRoot())finishAffinity();
        else super.onBackPressed();
    }
    void home(){
        if(tab==2)sources();else showFeed(false);
    }
    EditText edit(String hint){
        EditText e=new EditText(this);e.setTextColor(INK);e.setHintTextColor(MUTED);
        e.setHint(hint);e.setSingleLine();e.setTextSize(16);pad(e,8,12);return e;
    }
    void setProfile(String address,String certificate){
        importedCertificate=certificate;
        if(loginPage!=null)loginPage.clearSecrets();
        if(loginPage!=null)loginPage.bindAddress(address);
        else serverAddress.setText(address);
        pairMessage.setText("");
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(personalPage!=null&&personalPage.result(request,result,data))return;
        if(request==EDIT_SECTIONS){
            if(!hub.paired())checkSession();
            else if("feed".equals(page)&&pager!=null){
                ReadingSections updated=new ReadingSections(hub);
                if(result==RESULT_OK||!hub.offlineNames()||!updated.titles.equals(sections.titles)){
                    if(result==RESULT_OK){section=0;sections=null;}
                    showFeed(false);
                }
            }
            return;
        }
        if(request==IMPORT_RSS){
            if(!hub.paired())checkSession();
            else if(result==RESULT_OK&&"sources".equals(page)){
                sourceFilter="";groupView=false;sources();
            }
            return;
        }
        if(request!=OPEN_PROFILE||result!=RESULT_OK||data==null||data.getData()==null||!"pair".equals(page))return;
        LoginPage editor=loginPage;
        if(editor==null||!editor.acceptsImport())return;
        async(()->hub.profile(data.getData()),profile->{
            if(editor!=loginPage||!editor.acceptsImport())return;
            String destination=profile.getString("origin"),cert=profile.getString("certificate");
            sessionDialog=new AlertDialog.Builder(this).setTitle("核对服务器证书")
                .setMessage(destination+"\n\nSHA-256\n"+profile.getString("sha256")+
                    "\n\n请向管理员独立核对指纹。此证书用于验证该服务器身份。")
                .setNegativeButton("取消",null)
                .setPositiveButton("核对一致，导入",(d,i)->{
                    if(editor==loginPage&&editor.acceptsImport())setProfile(destination,cert);
                }).show();
        },e->{if(editor==loginPage&&editor.acceptsImport())pairMessage.setText(Hub.message(e));});
    }
    void pair(){pair(LoginPage.Mode.LOGIN);}
    void pair(LoginPage.Mode mode){
        boolean replacing=hub.paired();
        sections=null;section=0;
        if(readingSettings!=null)readingSettings.dismiss();
        if(sessionDialog!=null)sessionDialog.dismiss();
        sessionDialog=readingSettings=null;
        list=null;cards=null;sourceStatus=null;offline=false;lastCheck=0;checkingCache=false;
        sourceName=cursor=cacheKey="";note=historyLink=typography=readButton=null;
        sourceScroll=null;detailStar=null;
        begin("pair");reset();tab=0;sourceFilter="";sourceLabels.clear();groupView=false;supportsXFilters=false;
        if(mode==LoginPage.Mode.REGISTER)header("注册账号",true);
        else if(replacing)header(mode==LoginPage.Mode.LOGIN?"切换账号":"使用配对码",true);
        loginPage=new LoginPage(this,mode);
        loginPage.show();
    }
    void activate(JSONObject pending) throws Exception {
        changingSession=true;
        try{hub.finishPair(pending);activeSession=hub.generation();}
        finally{changingSession=false;}
        hideKeys(serverAddress);lastRouteCheck=0;learnRoutes();home();Shelf.refresh(this);
    }
    void hideKeys(View v){getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(),0);}

    private ImageView headerAction(LinearLayout bar,int resource,String label,Runnable click){
        ImageView action=icon(resource,label,click);
        pad(action,12,12);
        add(bar,action,dp(48),dp(48),0);
        return action;
    }
    void firstArticle(JSONObject row){
        reset();source=row.optInt("id");sourceName=row.optString("name");
        site=PublicArchive.identify(row.optString("value"));tab=0;
        showFeed(false);
        cards.openFirst=true;
    }
    void showFeed(boolean restore){
        begin("feed");
        historyLink=null;sourceHeading=null;
        if(restore&&(!feedBinding.equals(hub.routeBinding())||hub.routesEnabled()&&feedNetwork!=hub.network()))restore=false;
        if(!restore){items.clear();cursor="";savedIndex=savedTop=0;sourceStatus=null;offline=false;}
        if(searching){
            LinearLayout bar=box(true);pad(bar,6,4);screen.addView(bar);
            button(bar,R.drawable.ic_back,"关闭搜索",this::onBackPressed);
            EditText e=edit("搜索标题和正文");searchField=e;e.setText(query);e.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
            fill(bar,e);
            Runnable submit=()->{query=e.getText().toString().trim();hideKeys(e);showFeed(false);};
            bar.addView(action("搜索",submit));
            e.setOnEditorActionListener((v,action,event)->{submit.run();return true;});
            if(query.isEmpty()){
                e.requestFocus();e.postDelayed(()->getSystemService(InputMethodManager.class).showSoftInput(e,0),180);
            }
        }else{
            LinearLayout bar=header(source!=0?"阅读":tab==1?"我的收藏":"拾页",source!=0);
            if(source!=0)sourceHeading=(TextView)bar.getChildAt(1);
            headerAction(bar,R.drawable.ic_search,"搜索",()->{searching=true;showFeed(false);});
            if(source==0)headerAction(bar,R.drawable.ic_more,"连接与设备",this::connections);
        }
        if(tab==0 && source==0 && !searching){
            String old=sections==null?null:sections.visible.get(section);
            sections=new ReadingSections(hub);
            section=old==null?Math.min(section,sections.visible.size()-1):Math.max(0,sections.visible.indexOf(old));
            HotBoards previous=restore&&cards!=null?cards.hot:null;
            pager=new ReadingPager(this);
            if(previous!=null&&cards.hot!=null)cards.hot.restore(previous);
        }else{
            line(screen);
            note=text("",14,MUTED,false);pad(note,15,10);note.setGravity(Gravity.CENTER);
            note.setVisibility(View.GONE);screen.addView(note);
            if(source>0&&!searching){
                historyLink=action("",()->{});
                historyLink.setBackground(round(MINT,12));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(MATCH,WRAP);
                lp.setMargins(dp(16),dp(8),dp(16),dp(4));
                screen.addView(historyLink,lp);
                showArchiveLink();
            }
            list=new ListView(this);list.setDivider(null);list.setVerticalScrollBarEnabled(false);
            list.setCacheColorHint(Color.TRANSPARENT);
            cards=new Cards(items,filter());list.setAdapter(cards);watchBottom(list);
            add(screen,list,MATCH,0,1);
        }
        cards.more=restore&&!cursor.isEmpty();
        nav();
        if(restore){
            if(unreadAction!=null&&supportsUnread)unreadAction.setVisibility(View.VISIBLE);
            verifiedNames(feedComplete&&feedNetwork==hub.network()||hub.offlineNames());
            list.setSelectionFromTop(savedIndex,savedTop);
            if(items.isEmpty())load(false);
            else if(offline)offlineHint();
            else pageHint();
        }else if(pager!=null&&checkPendingLayout()){
            // 仅切回带布局的账号时核对一次。失败仍可阅读，目录恢复后再合并。
            loading=true;
            async(true,()->hub.get("sources"),catalog->{
                loading=false;
                if(hub.prefs.contains(ReadingSections.PREF)){
                    sections=null;section=0;showFeed(false);
                }else load(false);
            },error->{loading=false;load(false);});
        }else if(switchingTab&&restoreTab()){
            // 下拉或双击仍会跳过短时复用并刷新。
        }else if(pager!=null&&pager.resumeColumn()){
            // 仅内网栏目可直接恢复。自动选路时先确认当前可见范围，再恢复锚点。
        }else if(!searching||!query.isEmpty())load(false);
        else hint("输入关键词，查找文章、视频和笔记",null);
    }
    private boolean restoreTab(){
        if(!foreground||personalColumn()||searching||source!=0)return false;
        String route="items?filter="+filter();
        TabPages.Entry entry=tabPages.lookup(hub,tab,route);
        if(entry==null)return false;
        cacheKey=route;feedNetwork=entry.network;feedBinding=entry.binding;
        feedComplete=true;feedRemote=entry.remote;verifiedNames(true);
        applyPage(entry.data,false);
        if(pager!=null)restoreListSpot();
        pageHint();
        return true;
    }
    void hint(String message,Runnable click){
        note.setTextColor(MUTED);note.setText(message);note.setVisibility(message.isEmpty()?View.GONE:View.VISIBLE);
        note.setOnClickListener(v->{if(click!=null)click.run();});
    }
    static String dated(long seconds,String pattern){
        Calendar date=Calendar.getInstance();
        int year=date.get(Calendar.YEAR);
        date.setTimeInMillis(seconds*1000L);
        return new SimpleDateFormat(date.get(Calendar.YEAR)==year?pattern:"yyyy/MM/dd",Locale.CHINA).format(date.getTime());
    }
    static String stamp(long seconds){
        if(seconds==0)return "日期不详";
        return dated(seconds,"MM/dd HH:mm");
    }
    String validationHint(JSONObject status){
        if(status.optBoolean("quota_blocked")||!status.optBoolean("automatic",true))
            return "待验证 · "+retryTime(status);
        long due=status.optLong("next_retry",status.optLong("due"));
        if(due>0&&!status.optBoolean("verification_due",true))return "待验证 · "+stamp(due)+" 后再试";
        return "等待首次验证";
    }
    String retryTime(JSONObject status){
        long due=status.optLong("next_retry",status.optLong("due"));
        if(status.optBoolean("quota_blocked"))return due>0?"配额已满，最早 "+stamp(due)+" 可重试":"请检查账号配额";
        if(!status.optBoolean("automatic",true))return "请在 Hub 网页手动刷新";
        if(due<=0&&status.has("next_retry"))return "暂无重试计划";
        return due*1000L>System.currentTimeMillis()?stamp(due)+" 自动重试":"等待重试";
    }
    void offlineHint(){
        if(cacheKey.equals("items?filter=starred")){
            hint(items.isEmpty()?"离线，暂无缓存的收藏 · 点击重试":"离线 · 仅显示本机缓存的收藏 · 点击重试",()->load(false));
            return;
        }
        long at=cards.hot!=null&&cards.hot.board!=0?0:hub.prefs.getLong(cacheKey+".at",0);
        hint((at>0?"离线快照  "+stamp(at/1000):"连接中断")+"   ·   点击重试",()->load(false));
    }
    void pageHint(){
        if(sourceStatus!=null&&"pending".equals(sourceStatus.optString("status"))){
            hint(validationHint(sourceStatus),null);
        }else if(sourceStatus!=null && sourceStatus.optInt("failures")>0){
            long last=sourceStatus.optLong("last_success");
            String url=sourceStatus.optString("platform_url");
            boolean link=url.startsWith("https://");
            hint(sourceProblem(sourceStatus)+" · "+(last>0?"缓存于 "+stamp(last):"暂无缓存")+"\n"+
                retryTime(sourceStatus)+(link?"   ·   查看原平台 ↗":""),link?()->{
                    Original.open(this,url);
                }:null);
            note.setTextColor(RED);
        }else if("hot".equals(filter())&&!searching&&source==0){
            hint(items.isEmpty()?"暂无榜单内容，点此选择平台":"",()->HotBoards.manage(this));
            note.setTextColor(GREEN);
        }else if(items.isEmpty()&&!cursor.isEmpty()&&"unread".equals(filter())){
            // 旧版 Hub 可能整页都是热榜，保留列表底部的唯一翻页入口。
            hint("",null);
        }else if(items.isEmpty()&&searching&&!query.isEmpty()){
            hint(tab==1?"没有匹配的收藏":"没有匹配的内容",null);
        }else if(items.isEmpty()&&cards.onboarding!=null){
            hint("",null);
        }else if(items.isEmpty()&&"following".equals(filter())){
            hint("还没有订阅内容，点此查看或添加订阅源",()->{tab=2;reset();sources();});
            note.setTextColor(GREEN);
        }else{
            hint(items.isEmpty()?(tab==1?"还没有收藏，点击文章旁的书签即可保存":ReadingSections.emptyHint(filter())):"",null);
        }
    }
    void refresh(){
        if(loading)return;
        Shelf.syncVisible(hub,true);
        lastCheck=0;
        // 下拉和列表刷新只取 Hub 已有内容。作者端抓取由 Hub 定时执行。
        hint("正在刷新…",null);
        load(false);
    }
    boolean personalColumn(){
        return tab==0&&source==0&&!searching&&sections!=null&&ReadingSections.group(sections.visible.get(section));
    }
    String filter(){
        if(tab==1)return "starred";
        if(source!=0||searching||personalColumn())return "all";
        return sections==null?FILTERS[section]:sections.visible.get(section);
    }
    boolean stateFilter(){return "starred".equals(filter())||"unread".equals(filter());}
    // 仅 ReadingPager 已通过单线路、本地可读检查的快照。翻页不能沿用上一栏的范围。
    void bindLocalSnapshot(){
        feedNetwork=hub.network();feedBinding=hub.routeBinding();
        feedRemote=false;feedComplete=true;
    }
    private void restartList(){
        sourceStatus=null;offline=false;
        applyPage(new JSONObject(),false);
        load(false);
    }
    // 只在当前列表有滚动手势时触发。恢复位置、后台预览或重试失败时不自动翻页。
    void watchBottom(ListView view){
        view.setOnScrollListener(new AbsListView.OnScrollListener(){
            boolean moving;
            public void onScrollStateChanged(AbsListView v,int state){
                moving=state!=SCROLL_STATE_IDLE;
                if(moving)check();
            }
            public void onScroll(AbsListView v,int first,int visible,int total){
                if(moving&&visible>0&&first+visible>=total-2)check();
            }
            void check(){
                if(list!=view||loading||offline||cursor.isEmpty()||!foreground||!"feed".equals(page)
                        ||view.getLastVisiblePosition()<items.size()-2)return;
                moving=false;
                load(true);
            }
        });
    }
    void load(boolean more){
        if(loading)return;
        long requestNetwork=hub.network();
        String requestBinding=hub.routeBinding();
        boolean sameList=feedNetwork==requestNetwork&&feedBinding.equals(requestBinding);
        boolean wasRemote=feedRemote,wasComplete=feedComplete;
        if(more&&feedNetwork!=requestNetwork){restartList();return;}
        loadingMore=more;
        loading=true;
        if(more)cards.notifyDataSetChanged();
        if(!more){
            feedNetwork=requestNetwork;feedRemote=false;feedComplete=false;
            if(searching)feedBinding=requestBinding;
            if(!hub.offlineNames()&&!keepColumnNames(requestBinding,requestNetwork))revealNames(false);
        }
        boolean resume=!more&&pager!=null&&pager.restoreSpot;
        if(pager!=null)pager.restoreSpot=false;
        String group=personalColumn()?sections.visible.get(section):null;
        String route=group!=null?ReadingSections.route(group):"items?filter="+filter()+(source>0?"&source="+source:source<0?"&group="+Uri.encode(sourceName):"")+(query.isEmpty()?"":"&q="+Uri.encode(query));
        boolean singleBoard=cards.hot!=null&&cards.hot.board!=0;
        String boardQuery=singleBoard?"&source="+cards.hot.board:"";
        cacheKey=route;
        String suffix=more?"&cursor="+cursor:"";
        if(!more)tabPages.drop(tab);
        if(items.isEmpty()){
            int requestVersion=version;
            uiNetwork.postDelayed(()->{
                if(requestVersion==version&&loading&&items.isEmpty()&&!isDestroyed()&&!isFinishing())
                    hint("正在读取…",null);
            },250);
        }
        async(true,()->group==null?hub.get(route+boardQuery+suffix):ReadingSections.readGroup(hub,group,suffix),result->{
            loading=false;
            boolean remote=Hub.remoteResult(result);
            if(!requestBinding.equals(hub.routeBinding())){
                revealNames(false);restartList();return;
            }
            if(more&&(!RoutePolicy.samePageScope(feedNetwork,hub.network(),feedRemote,remote)
                    ||feedComplete!=Hub.completeRead(result))){
                revealNames(false);
                restartList();return;
            }
            JSONObject liveSpot=null;
            if(!more){
                if(requestNetwork!=hub.network()){
                    revealNames(false);
                    applyPage(new JSONObject(),false);
                    hint("网络已切换，点此重新读取",()->load(false));return;
                }
                // 刷新期间用户可能已经继续向下读。按回包时的首行定位，避免退回发请求时的旧位置。
                if(pager!=null&&"unread".equals(filter())&&list.canScrollVertically(-1))
                    liveSpot=pager.visibleSpot();
                feedRemote=remote;
                feedBinding=requestBinding;
                feedComplete=Hub.completeRead(result);
                if(!feedComplete)tabPages.clear();
                verifiedNames(feedComplete);
                // 已读到第二页或更深，首屏无法覆盖当前位置。仅同一可见范围下保留原列表和游标。
                JSONArray incoming=result.optJSONArray("items");
                if(liveSpot!=null&&sameList&&wasRemote==remote&&wasComplete==feedComplete&&
                        !result.isNull("next")&&!result.optString("next").isEmpty()&&incoming!=null&&
                        liveSpot.optInt("index")>=incoming.length()){
                    offline=false;pageHint();checkCache(false);return;
                }
            }
            if(group!=null&&pager!=null){
                sections.titles.put(group,result.getString("sectionName"));
                pager.rename(section);
            }
            if(!more&&!searching&&!singleBoard){
                if(foreground&&source==0&&group==null&&feedComplete)
                    tabPages.save(hub,tab,route,requestNetwork,remote,result);
                hub.save(route,result);
                if(pager!=null&&(!resume||topVersion==version))hub.prefs.edit().remove("columnSpot."+sections.visible.get(section)).apply();
            }
            applyPage(result,more);
            if(liveSpot!=null&&!items.isEmpty()){
                // 高度改变时 ListView 会优先同步旧行号，重新绑定后按文章而非旧行号定位。
                list.setAdapter(cards);
                list.setSelectionFromTop(ReadingPager.position(items,liveSpot),liveSpot.optInt("top"));
            }else if(resume)restoreListSpot();
            if(more&&pager!=null&&!singleBoard)hub.save(route,result.put("items",new JSONArray(items)));
            offline=false;
            sourceStatus=result.optJSONObject("source_status");
            pageHint();
            if(cards.openFirst&&!more&&!items.isEmpty()){
                cards.openFirst=false;
                String key=items.get(0).optString("id");
                if(key.matches("[a-f0-9]{32}")){detail(key);return;}
            }
            if(!more)checkCache(false);
        },err->{
            loading=false;
            tabPages.clear();
            if(!hub.offlineNames()||err instanceof Hub.Problem problem&&problem.denied()){
                feedComplete=false;revealNames(false);
            }
            if(err instanceof Hub.Problem refused&&(refused.status==403||refused.status==401||
                    refused.remote&&refused.denied())){
                applyPage(new JSONObject(),false);
                hint(Hub.message(err),()->load(false));return;
            }
            if(group!=null&&err instanceof Hub.Problem p&&(p.status==410||p.status==412)){
                hub.prefs.edit().remove(route).remove(route+".at").apply();
                if(p.status==410){
                    toast("原分组已删除或合并，已移出栏目");showFeed(false);return;
                }
                applyPage(new JSONObject(),false);
                hint(Hub.message(err),()->load(false));return;
            }
            if(more&&(feedNetwork!=hub.network()||!feedRemote&&!hub.canReadLocalList())){
                applyPage(new JSONObject(),false);
                hint("连接范围已变化，点此重新读取",()->load(false));return;
            }
            if(!more&&!searching&&!singleBoard&&items.isEmpty()&&hub.canReadLocalList()){
                if(route.equals("items?filter=starred")){
                    loading=true;
                    async(()->LocalCache.page(hub,route),snapshot->{
                        loading=false;offline=true;applyPage(snapshot,false);
                        offlineHint();
                    },e->{loading=false;hint("读取离线收藏失败，点击重试",()->load(false));});
                    return;
                }
                applyPage(hub.cached(route),false);
                if(resume)restoreListSpot();
            }
            offline=true;
            if(more)cards.notifyDataSetChanged();
            if(items.isEmpty()||more)hint(Hub.message(err)+"，点此重试",()->load(more));
            else offlineHint();
        });
    }
    private void restoreListSpot(){
        if(items.isEmpty()||pager==null||topVersion==version)return;
        JSONObject spot=hub.cached("columnSpot."+sections.visible.get(section));
        if(spot.has("id"))list.setSelectionFromTop(ReadingPager.position(items,spot),spot.optInt("top"));
    }
    void applyPage(JSONObject obj,boolean more){
        if(!more&&unreadAction!=null){
            int total=obj.optInt("unread_total",-1);
            supportsUnread=total>=0;
            unreadAction.setVisibility(supportsUnread?View.VISIBLE:View.GONE);
            if(total>=0)unreadAction.setText(getString(R.string.unread_summary,total));
        }
        if(cards.hot!=null&&!more)obj=cards.hot.prepare(obj);
        if(!more){
            items.clear();
            cards.onboarding="following".equals(filter())&&feedComplete?obj.optJSONObject("onboarding"):null;
        }
        JSONArray array=obj.optJSONArray("items");
        HashSet<String> seen=new HashSet<>();
        if(more)for(JSONObject item:items)seen.add(item.optString("id"));
        if(array!=null)for(int i=0;i<array.length();i++){
            JSONObject row=array.optJSONObject(i);
            if(row!=null&&(!row.has("id")||seen.add(row.optString("id"))))items.add(row);
        }
        cursor=obj.isNull("next")?"":obj.optString("next","");
        cards.more=!cursor.isEmpty();
        cards.notifyDataSetChanged();
        showArchiveLink();
        if(!more)list.setSelection(0);
        if(!more&&cards.hot!=null&&!items.isEmpty())cards.hot.restoreOverview();
    }

    String when(long value){
        if(value==0)return "日期不详";
        long age=(System.currentTimeMillis()/1000-value)/60;
        if(age<1)return "刚刚";
        if(age<60)return age+" 分钟前";
        if(age<1440)return age/60+" 小时前";
        return dated(value,"MM 月 dd 日");
    }
    // 旧源偶尔把引号实体作为普通标题文本送出。显示层只解码实体，不解析 HTML。
    static String titleOf(JSONObject item){
        return item.optString("title").replace("&quot;","\"").replace("&#34;","\"")
                .replace("&apos;","'").replace("&#39;","'").replace("&amp;","&");
    }
    ImageView picture(JSONObject x,int width){
        ImageView cover=new ImageView(this);
        cover.setBackground(round(MINT,12));cover.setClipToOutline(true);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if(hub.prefs.getBoolean("images",true))Pictures.show(cover,hub,x,width);
        else cover.setVisibility(View.GONE);
        return cover;
    }
    void star(ImageView b,JSONObject x){
        b.setImageResource(x.optBoolean("starred")?R.drawable.ic_saved:R.drawable.ic_save);
        b.setContentDescription(x.optBoolean("starred")?"取消收藏":"收藏文章");
        b.setColorFilter(x.optBoolean("starred")?GREEN:MUTED);
        b.setOnClickListener(v->change(x,"starred",!x.optBoolean("starred")));
    }

    void showArchiveLink(){
        if(historyLink==null)return;
        boolean weekly=sourceName.contains("科技爱好者周刊")||sourceName.contains("阮一峰");
        for(JSONObject x:items){
            if(site!=null||weekly)break;
            site=PublicArchive.identify(x.optString("url"));
            weekly=!Original.weeklyEdition(x.optString("url")).isEmpty()||x.optString("title").contains("科技爱好者周刊");
        }
        historyLink.setVisibility(site!=null||weekly?View.VISIBLE:View.GONE);
        historyLink.setText(site==null?"浏览往期周刊  ›":"浏览"+site.label+"往期  ›");
        historyLink.setOnClickListener(v->{
            if(site!=null)PublicArchive.open(this,site);else WeeklyArchive.open(this);
        });
    }

    class Cards extends BaseAdapter {
        final ArrayList<JSONObject> items;
        final String kind;
        final HotBoards hot;
        boolean more,openFirst;
        Cards(ArrayList<JSONObject> rows,String filter){
            items=rows;kind=filter;
            hot="hot".equals(filter)?new HotBoards(Main.this):null;
        }
        JSONObject onboarding;
        public int getCount(){return items.isEmpty()&&onboarding!=null?1:items.size()+(more?1:0);}
        public Object getItem(int i){return i<items.size()?items.get(i):null;}
        public long getItemId(int i){return i;}
        public View getView(int pos,View ignored,ViewGroup parent){
            if(items.isEmpty()&&onboarding!=null){
                return FirstSubscription.card(Main.this,onboarding,action->{
                    if(!"feed".equals(page)||cards!=this)return;
                    tab=2;reset();sourceFilter="";groupView=false;
                    sources(0,null,false,action);
                });
            }
            if(pos>=items.size()){
                TextView next=action(loading?"正在加载…":offline?"加载失败，点此重试":items.isEmpty()?"已跳过热榜，点此继续加载":"继续上滑加载",()->{
                    if(!cursor.isEmpty()&&cards==this)load(true);
                });
                return next;
            }
            JSONObject x=items.get(pos);
            if(hot!=null)return hot.row(x,pos==0||items.get(pos-1).optLong("source")!=x.optLong("source"));
            boolean read=x.optBoolean("read"),video=x.optString("kind").equals("video");
            boolean hasImage=Pictures.has(x)&&hub.prefs.getBoolean("images",true);
            boolean weibo=WeiboPost.matches(x);
            boolean lead=hasImage&&(video||(!weibo&&pos==0&&!searching&&tab==0&&source==0));
            LinearLayout outer=box(false),content=box(false);pad(content,18,0);outer.addView(content);
            if(lead){
                if(video)VideoPoster.addTo(Main.this,content,x,false);
                else{
                    gap(content,15);
                    add(content,picture(x,900),MATCH,dp(176),0);
                }
            }
            LinearLayout info=box(true);
            String badge=x.optString("source_name");
            if(video)badge="▶  "+badge;
            TextView label=text(badge,13,GREEN,true);label.setMaxLines(1);label.setEllipsize(TextUtils.TruncateAt.END);
            label.setMaxWidth(dp(158));
            if(kind.equals("following")){
                pad(label,8,3);label.setBackground(round(read?0xffedf1ee:MINT,7));
                if(read)label.setTextColor(MUTED);
            }
            info.addView(label);
            fill(info,text("    "+when(x.optLong("published")),12,MUTED,false));
            ImageView bookmark=icon(R.drawable.ic_save,"收藏文章",()->{});star(bookmark,x);pad(bookmark,12,12);
            add(info,bookmark,dp(44),dp(44),0);
            content.addView(info);
            LinearLayout body=box(true),column=box(false);
            String heading=video?VideoPoster.heading(x,"excerpt"):titleOf(x);
            TextView title=text(heading,lead?21:18,read?MUTED:INK,!read);
            title.setMaxLines(4);title.setEllipsize(TextUtils.TruncateAt.END);
            column.addView(title);
            String desc=ReadingStyle.preview(video?VideoPoster.remainder(x.optString("excerpt"),heading):withoutHeading(x,"excerpt"));
            if(desc.length()>15&&!desc.startsWith(heading)&&
                    !(weibo&&WeiboPost.repeats(heading,desc))){
                gap(column,6);
                TextView sub=text(desc,14,MUTED,false);sub.setMaxLines(lead||kind.equals("following")?2:1);
                sub.setEllipsize(TextUtils.TruncateAt.END);column.addView(sub);
            }
            fill(body,column);
            if(!lead && hasImage){
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(96),dp(77));lp.leftMargin=dp(13);
                body.addView(picture(x,300),lp);
            }
            content.addView(body);gap(content,15);line(content);
            content.setOnClickListener(v->{
                if(!"feed".equals(page)||cards!=this)return;
                savedIndex=list.getFirstVisiblePosition();
                savedTop=list.getChildAt(0)==null?0:list.getChildAt(0).getTop();
                // 先留下详情返回点。详情重建、刷新、桌面组件入口都不会重复外跳。
                detail(x.optString("id"));
                if(video)openVideoApp(x.optString("url"));
            });
            return outer;
        }
    }

    void checkCache(boolean force){
        long now=SystemClock.elapsedRealtime();
        if(checkingCache||(!force&&lastCheck>0&&now-lastCheck<60000))return;
        String session=hub.generation();
        if(session.isEmpty())return;
        Set<String> visible=new HashSet<>();
        for(JSONObject row:items)visible.add(row.optString("id"));
        if(opened!=null)visible.add(opened.optString("id"));
        checkingCache=true;
        hub.execute(()->{
            try{
                JSONObject states=LocalCache.verify(hub,session,visible);
                runOnUiThread(()->{
                    if(isDestroyed()||!session.equals(hub.generation()))return;
                    lastCheck=SystemClock.elapsedRealtime();
                    reconcile(states);
                });
            }catch(Exception ignored){
                // 兼容不支持批量核对的旧服务。无权访问时由 Hub 清除本机令牌。
            }finally{
                runOnUiThread(()->{
                    if(!session.equals(hub.generation()))return;
                    checkingCache=false;
                    if(!isDestroyed())checkSession();
                });
            }
        });
    }
    void reconcile(JSONObject states){
        tabPages.reconcile(states);
        boolean removed=false,changed=false;
        boolean showingList=page.equals("feed")&&list.getChildCount()>0;
        int first=showingList?list.getFirstVisiblePosition():savedIndex;
        int top=showingList?list.getChildAt(0).getTop():savedTop;
        int position=0,removedAbove=0;
        try{
            for(Iterator<JSONObject> iter=items.iterator();iter.hasNext();){
                JSONObject row=iter.next();
                int index=position++;
                if(!states.has(row.optString("id")))continue;
                changed|=LocalCache.update(row,states);
                if(LocalCache.stale(row,states)||LocalCache.excluded(row,filter())){
                    if(index<first)removedAbove++;
                    iter.remove();removed=true;
                }
            }
            if(page.equals("detail"))savedIndex=first-removedAbove;
            if(page.equals("detail")&&opened!=null){
                if(LocalCache.stale(opened,states)){detail(selected);return;}
                if(LocalCache.update(opened,states))updateTools(opened);
            }
            if(page.equals("feed")&&(removed||changed)){
                if(removed&&unreadAction!=null)unreadAction.setText(R.string.unread_action);
                cards.notifyDataSetChanged();
                if(showingList&&removedAbove>0&&!items.isEmpty())
                    list.setSelectionFromTop(Math.min(first-removedAbove,items.size()-1),top);
                if(removed&&items.isEmpty()&&!loading)load(false);
            }
        }catch(JSONException e){toast("状态更新失败，请刷新");}
    }
    void change(JSONObject x,String key,boolean value){
        tabPages.clear();
        String id=x.optString("id"),session=hub.generation();
        hub.execute(()->{
            if(session.isEmpty()||!session.equals(hub.generation()))return;
            try{
                JSONObject response=hub.call("items/"+id+"/state","PATCH",new JSONObject().put(key,value));
                JSONObject states=new JSONObject().put(id,response);
                LocalCache.apply(hub,session,states);
                Shelf.refresh(this);
                runOnUiThread(()->{
                    if(isDestroyed()||!session.equals(hub.generation()))return;
                    reconcile(states);
                    if(key.equals("starred"))toast(value?"已加入收藏":"已取消收藏");
                });
            }catch(Exception e){
                boolean gone=e instanceof Hub.Problem p&&!p.remote&&p.status==404;
                if(gone)purge(id,session);
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    if(!hub.paired())checkSession();
                    else if(session.equals(hub.generation())&&!gone)toast("未确认保存，"+Hub.message(e));
                });
            }
        });
    }
    void purge(String id,String session){
        try{
            JSONObject states=new JSONObject().put(id,JSONObject.NULL);
            LocalCache.apply(hub,session,states);
            runOnUiThread(()->{
                if(!isDestroyed()&&session.equals(hub.generation()))reconcile(states);
            });
        }catch(JSONException ignored){}
    }
    ImageView detailStar;
    TextView typography;
    TextView readButton;
    private void fitOriginalAction(TextView button){
        int max=Math.round(button.getTextSize());
        button.setMaxLines(1);
        button.setMinHeight(dp(48));
        pad(button,6,10);
        if(max>dp(12))button.setAutoSizeTextTypeUniformWithConfiguration(
                dp(12),max,1,android.util.TypedValue.COMPLEX_UNIT_PX);
    }
    void updateTools(JSONObject article){
        star(detailStar,article);
        readButton.setText(article.optBoolean("read")?"标为未读":"标为已读");
    }
    private boolean openTelegram(String target){
        for(String pkg:new String[]{"org.telegram.messenger","org.telegram.messenger.web","org.thunderdog.challegram"}){
            try{
                startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(target))
                        .setPackage(pkg).addCategory(Intent.CATEGORY_BROWSABLE));
                return true;
            }catch(ActivityNotFoundException|SecurityException unavailable){
                // 继续尝试官网版或 Telegram X，均不可用时保留网页入口。
            }
        }
        return false;
    }
    boolean openVideoApp(String url){
        VideoLink target=VideoLink.parse(url);
        return target!=null&&openApp(target.app,target.url);
    }
    boolean openApp(String app,String url){
        try{
            startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url))
                    .setPackage(app).addCategory(url.startsWith("sinaweibo://detail?mblogid=")?
                            Intent.CATEGORY_DEFAULT:Intent.CATEGORY_BROWSABLE));
            return true;
        }catch(ActivityNotFoundException|SecurityException unavailable){
            return false;
        }
    }
    void detail(String key){
        begin("detail");selected=key;
        LinearLayout top=header("阅读",true);
        typography=action("Aa",()->{});typography.setTextSize(18);
        typography.setContentDescription("阅读排版");typography.setEnabled(false);
        add(top,typography,dp(52),dp(48),0);
        detailStar=icon(R.drawable.ic_save,"收藏",()->{});
        add(top,detailStar,dp(48),dp(48),0);
        line(screen);
        TextView msg=text("正在打开…",15,MUTED,false);pad(msg,20,24);screen.addView(msg);
        String session=hub.generation();
        async(()->{
            try{return hub.get("items/"+key);}
            catch(Hub.Problem e){if(e.status==404&&!e.remote)purge(key,session);throw e;}
        },article->{
            screen.removeView(msg);
            hub.save("article."+key,article);
            trimCache();
            renderArticle(article,false);
            if(!article.optBoolean("read"))change(article,"read",true);
        },e->{
            JSONObject cached=hub.cached("article."+key);
            if(e instanceof Hub.Problem p&&p.denied()){
                msg.setText(Hub.message(e));return;
            }
            if(cached.has("body")){
                screen.removeView(msg);renderArticle(cached,true);
            }else{
                msg.setText(getString(R.string.retry,Hub.message(e)));msg.setOnClickListener(v->detail(key));
            }
        });
    }
    void trimCache(){
        ArrayList<String> keys=new ArrayList<>();
        for(String key:hub.prefs.getAll().keySet())if(key.startsWith("article.")&&!key.endsWith(".at"))keys.add(key);
        if(keys.size()>20){
            keys.sort(Comparator.comparingLong(k->hub.prefs.getLong(k+".at",0)));
            SharedPreferences.Editor edit=hub.prefs.edit();
            for(int n=0;n<keys.size()-20;n++)edit.remove(keys.get(n)).remove(keys.get(n)+".at");
            edit.apply();
        }
    }
    String withoutHeading(JSONObject x,String field){
        String value=x.optString(field).trim();
        int end=value.indexOf('\n');
        if(end>=0 && value.substring(0,end).trim().equals(x.optString("title"))){
            return value.substring(end+1).trim();
        }
        return value;
    }
    void renderArticle(JSONObject x,boolean offline){
        opened=x;
        ScrollView scroll=new ScrollView(this);
        LinearLayout body=box(false);pad(body,22,18);scroll.addView(body);
        add(screen,scroll,MATCH,0,1);
        String date=x.optLong("published")==0?"日期不详":new SimpleDateFormat("yyyy/MM/dd  HH:mm",Locale.CHINA).format(new Date(x.optLong("published")*1000L));
        boolean weibo=WeiboPost.matches(x);
        boolean video="video".equals(x.optString("kind"));
        String sourceLabel=(offline?"离线副本  ":"")+x.optString("source_name");
        if(video){
            LinearLayout meta=box(true);
            TextView byline=text(sourceLabel,13,GREEN,true);
            byline.setSingleLine();byline.setEllipsize(TextUtils.TruncateAt.END);
            byline.setPadding(0,0,dp(10),0);fill(meta,byline);
            TextView time=text(date,13,GREEN,true);
            time.setSingleLine();meta.addView(time);
            body.addView(meta);
        }else body.addView(text(sourceLabel+"    "+date,13,GREEN,true));
        gap(body,12);
        TextView headline=null;
        if(video||!weibo||WeiboPost.independentTitle(x)){
            boolean shortPost=weibo&&!video;
            headline=text(video?VideoPoster.heading(x,"body"):titleOf(x),shortPost?18:26,INK,true);
            headline.setTextIsSelectable(true);body.addView(headline);gap(body,shortPost?8:20);
        }
        PublicArchive.Site author=PublicArchive.identify(x.optString("url"));
        if(author!=null){
            TextView archive=action("浏览"+author.label+"往期  ›",()->PublicArchive.open(this,author));
            archive.setBackground(round(MINT,14));body.addView(archive);gap(body,16);
        }else if(!weibo&&(!Original.weeklyEdition(x.optString("url")).isEmpty()||x.optString("title").contains("科技爱好者周刊"))){
            TextView archive=action("浏览往期周刊  ›",()->WeeklyArchive.open(this));
            archive.setBackground(round(MINT,14));body.addView(archive);gap(body,16);
        }
        String raw=weibo?WeiboPost.body(x):x.optString("body");
        if(video)raw=VideoPoster.remainder(raw,headline.getText().toString());
        else if(!weibo)raw=withoutHeading(x,"body");
        if(!video&&!weibo&&(raw.isEmpty()||raw.equals(x.optString("title")))){
            raw="此订阅只提供标题，请打开原文查看。";
        }
        RichArticle article=new RichArticle(this,x,scroll,raw);
        if(video)article.videoTitle=headline;
        body.addView(article);article.render();
        readingPosition=new ReadingPosition(hub,x,article);
        readingPosition.resume();
        TextView progress=(TextView)((LinearLayout)typography.getParent()).getChildAt(1);
        progress.setOnClickListener(v->scroll.smoothScrollTo(0,0));
        progress.setContentDescription("阅读，点此回到开头");
        scroll.setOnScrollChangeListener((View v,int sx,int y,int oldX,int oldY)->{
            article.visibleImages();
            int range=body.getHeight()-scroll.getHeight();
            int percent=range<=0?0:Math.min(100,Math.round(100f*y/range));
            String label=percent>0?"阅读 · "+percent+"%":"阅读";
            if(!label.contentEquals(progress.getText()))progress.setText(label);
        });
        typography.setEnabled(true);
        typography.setOnClickListener(v->ReadingStyle.panel(this,article,scroll));
        JSONArray reports=x.optJSONArray("reports");
        if(reports!=null&&reports.length()>0){
            gap(body,24);line(body);gap(body,16);
            body.addView(text("所属日报",14,MUTED,true));
            for(int i=0;i<reports.length();i++){
                JSONObject entry=reports.optJSONObject(i);
                if(entry==null||!entry.optString("id").matches("[a-f0-9]{32}"))continue;
                TextView button=action(entry.optString("title")+"  ›",()->report(entry.optString("id")));
                button.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                body.addView(button);
            }
        }
        gap(body,40);line(screen);
        LinearLayout tools=box(true);pad(tools,12,6);
        readButton=action("",()->change(x,"read",!x.optBoolean("read")));
        fill(tools,readButton);
        String url=x.optString("url");
        if(url.startsWith("https://")){
            String telegram=video?null:TelegramLink.parse(url);
            OriginalLink target=OriginalLink.parse(url);
            String title=video?"观看原视频 ↗":telegram!=null?"在 Telegram 打开":target!=null&&target.app.equals("com.sina.weibo")?
                    "打开微博 ↗":target!=null&&target.app.equals("com.twitter.android")?
                    "在 X 打开 ↗":target!=null&&target.app.equals("com.coolapk.market")?
                    "打开酷安 ↗":"打开原文 ↗";
            TextView open=primary(title,()->openOriginal(x));
            if(video||telegram!=null){
                fitOriginalAction(readButton);
                fitOriginalAction(open);
                add(tools,open,0,WRAP,1.5f);
            }else fill(tools,open);
        }
        screen.addView(tools);updateTools(x);
    }
    void openOriginal(JSONObject x){
        String url=x.optString("url");
        String telegram=TelegramLink.parse(url);
        if(telegram!=null&&openTelegram(telegram))return;
        OriginalLink target=OriginalLink.parse(url);
        JSONObject layout=x.optJSONObject("layout");
        if(target==null||!target.open(this::openApp))
            Original.open(this,target!=null&&target.app.equals("com.coolapk.market")?target.url:url,layout==null?"":layout.optString("http_original"));
    }

    void report(String key){
        async(()->hub.call("reports/"+key,"GET",null),r->{
            LinearLayout content=box(false);pad(content,20,14);
            ScrollView scroll=new ScrollView(this);scroll.addView(content);
            TextView summary=text("",16,INK,false);
            ReadingStyle.apply(this,summary,r.optString("markdown"));content.addView(summary);
            gap(content,12);line(content);
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle(r.getString("title"))
                    .setView(scroll).setNegativeButton("关闭",null).create();
            JSONArray members=r.getJSONArray("items");
            for(int i=0;i<members.length();i++){
                JSONObject member=members.getJSONObject(i);
                String id=member.getString("id");
                String label=member.optString("title")+(member.optInt("revision")!=member.optInt("batch_revision")?" · 已更新":"");
                TextView row=action(label,()->{dialog.dismiss();if(!id.equals(selected))detail(id);});
                row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);content.addView(row);
            }
            dialog.show();
        },e->toast(Hub.message(e)));
    }
    final Set<String> sourceLabels=new TreeSet<>();
    boolean supportsXFilters;
    boolean groupView;
    String sourceFilter="";
    ScrollView sourceScroll;
    LinearLayout sourceTool(int icon,String title,Runnable click){
        LinearLayout item=box(true);item.setGravity(Gravity.CENTER);
        item.setMinimumHeight(dp(48));item.setBackground(round(0xffe7f2ec,12));
        ImageView image=new ImageView(this);image.setImageResource(icon);image.setColorFilter(GREEN);
        add(item,image,dp(20),dp(20),0);
        TextView label=text(title,14,GREEN,true);pad(label,6,6);item.addView(label);
        item.setOnClickListener(v->click.run());return item;
    }
    void sourceRemoved(){tabPages.clear();Shelf.refresh(this);}
    void sourceMenu(AlertDialog.Builder builder){
        AlertDialog menu=builder.create();
        menu.setOnDismissListener(d->{if(sessionDialog==menu)sessionDialog=null;});
        sessionDialog=menu;
        menu.show();
    }
    void sourceMore(boolean manage){
        List<String> actions=new ArrayList<>(Arrays.asList("连接与设备","阅读设置","添加桌面组件","重新加载订阅源","Agent 投递","帮助与关于"));
        if(manage)actions.add(0,"分享订阅");
        sourceMenu(new AlertDialog.Builder(this).setItems(actions.toArray(new String[0]),(dialog,i)->{
            switch(actions.get(i)){
                case "分享订阅" -> SourceShare.choose(this);
                case "连接与设备" -> connections();
                case "阅读设置" -> settings();
                case "添加桌面组件" -> pin();
                case "重新加载订阅源" -> sources();
                case "Agent 投递" -> AgentPage.show(this);
                case "帮助与关于" -> ReaderHelp.show(this);
            }
        }));
    }
    void importSources(){
        sourceMenu(new AlertDialog.Builder(this).setTitle("批量导入")
            .setItems(new String[]{"用分享码导入","选择 OPML 文件","批量粘贴 RSS"},(dialog,i)->{
                if(i==0)SourceShare.receive(this);
                else startActivityForResult(new Intent(this,FeedImport.class).putExtra(FeedImport.OPEN_FILE,i==1),IMPORT_RSS);
            }).setNegativeButton("取消",null));
    }
    void sources(){sources(0);}
    void afterShareImport(JSONObject result){
        int count=result.optInt("added");
        String note=!result.optBoolean("automatic",true)?"，请在 Hub 手动刷新":
                result.optBoolean("queued")?"，已安排验证":"，等待后台验证";
        toast("已导入 "+count+" 个订阅"+note);
        sourceFilter="";groupView=false;sourceRemoved();
        sources(0,result.optJSONArray("added_ids"));
    }
    void sources(int scrollTop){sources(scrollTop,null);}
    private void sources(int scrollTop,JSONArray imported){
        sources(scrollTop,imported,false);
    }
    private void sources(int scrollTop,JSONArray imported,boolean openSearch){
        sources(scrollTop,imported,openSearch,null);
    }
    private void sources(int scrollTop,JSONArray imported,boolean openSearch,FirstSubscription action){
        begin("sources");
        LinearLayout bar=header("订阅源",false);
        ((TextView)bar.getChildAt(1)).setAutoSizeTextTypeUniformWithConfiguration(
                16,25,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        ImageView find=headerAction(bar,R.drawable.ic_search,"查找订阅源",()->{});
        find.setEnabled(false);
        ImageView more=headerAction(bar,R.drawable.ic_more,"订阅源更多操作",()->sourceMore(false));
        more.setTag("sourceMore");
        line(screen);
        ScrollView scroll=new ScrollView(this);
        sourceScroll=scroll;
        LinearLayout body=box(false);scroll.addView(body);
        pad(body,16,4);add(screen,scroll,MATCH,0,1);nav();
        LinearLayout tools=box(true);
        LinearLayout rss=sourceTool(R.drawable.ic_rss,"批量导入",this::importSources);
        TextView addSource=primary("＋ 添加订阅",this::newSource);
        addSource.setTextSize(14);pad(addSource,6,6);addSource.setMinHeight(dp(48));
        fill(tools,rss);add(tools,new Space(this),dp(10),dp(1),0);fill(tools,addSource);
        tools.setVisibility(View.GONE);gap(body,10);body.addView(tools);
        LinearLayout search=box(true);body.addView(search);search.setVisibility(View.GONE);
        EditText field=edit("名称、分组或域名");fill(search,field);
        LinearLayout content=box(false);body.addView(content);
        TextView msg=text("正在获取订阅…",14,MUTED,false);pad(msg,0,14);body.addView(msg);
        async(()->hub.get("sources"),obj->{
            if(Hub.remoteResult(obj)&&!obj.optBoolean("manage")){
                find.setVisibility(View.GONE);
                msg.setText(hub.routeLabel()+(hub.prefs.getBoolean("followAll",false)?" · 仅普通订阅":" · 自定义范围")+"；当前设备仅可阅读，请使用完整账号登录后管理");
                JSONArray visible=obj.getJSONArray("sources");
                for(int i=0;i<visible.length();i++){
                    JSONObject row=visible.getJSONObject(i);
                    TextView entry=action(row.getString("name")+"  ·  "+row.optInt("count")+" 篇",()->{
                        reset();source=row.optInt("id");sourceName=row.optString("name");tab=0;showFeed(false);
                    });
                    entry.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                    content.addView(entry);line(content);
                }
                return;
            }
            supportsXFilters=Boolean.TRUE.equals(obj.opt("supports_x_filters"));
            SourceValidation catalog=new SourceValidation(this,obj,imported,scroll,content,msg,search);
            more.setOnClickListener(v->sourceMore(true));
            tools.setVisibility(View.VISIBLE);
            if(!Hub.remoteResult(obj))Shelf.syncVisible(hub,true);
            find.setEnabled(true);
            Runnable close=()->{
                hideKeys(field);search.setVisibility(View.GONE);tools.setVisibility(View.VISIBLE);
                catalog.groups.render(content);scroll.scrollTo(0,0);
            };
            search.addView(action("取消",close));
            find.setOnClickListener(v->{
                if(search.getVisibility()==View.VISIBLE){close.run();return;}
                if(catalog.groups.discovering){
                    catalog.groups.discovery.hideKeyboard();
                    if(catalog.groups.discovery.changed){sources(0,null,true);return;}
                }
                scroll.scrollTo(0,0);tools.setVisibility(View.GONE);search.setVisibility(View.VISIBLE);
                field.setText("");field.requestFocus();
                field.post(()->getSystemService(InputMethodManager.class).showSoftInput(field,0));
            });
            field.addTextChangedListener(new TextWatcher(){
                public void beforeTextChanged(CharSequence s,int a,int b,int c){}
                public void onTextChanged(CharSequence s,int a,int b,int c){}
                public void afterTextChanged(Editable s){
                    if(search.getVisibility()==View.VISIBLE)catalog.groups.find(s.toString());
                }
            });
            body.removeView(msg);
            body.addView(msg,body.indexOfChild(content));
            catalog.groups.discovering=action==FirstSubscription.DISCOVER&&catalog.groups.discovery!=null;
            catalog.show();
            if(action==FirstSubscription.ADD)newSource();
            if(action==FirstSubscription.SHARE)SourceShare.receive(this);
            if(openSearch)find.performClick();
            if(scrollTop>0)scroll.post(()->scroll.scrollTo(0,scrollTop));
        },e->{msg.setText(getString(R.string.retry,Hub.message(e)));msg.setOnClickListener(v->sources());});
    }
    static String sourceProblem(JSONObject x){
        return SourceStatus.explain(x.optString("status",x.optString("error")));
    }
    void readDelivery(String sourceId){deliverySource(sourceId,false);}
    void editDelivery(String sourceId){deliverySource(sourceId,true);}
    private void deliverySource(String sourceId,boolean edit){
        if(!"agent".equals(page)||!sourceId.matches("[1-9][0-9]{0,9}"))return;
        // 操作前重读当前账号的目录，不能凭过期卡片授予编辑权限。
        async(true,()->hub.get("sources"),catalog->{
            if(!Hub.completeRead(catalog)){toast("当前设备无法管理此投递，请使用完整账号登录");return;}
            JSONArray rows=catalog.getJSONArray("sources");
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                if(!"agent".equals(row.optString("category"))||!sourceId.equals(row.optString("id")))continue;
                if(edit){
                    if(!row.has("version")||row.optBoolean("read_only")&&catalog.optString("account_group_version").isEmpty()){
                        toast("此站点暂不支持编辑该来源，请更新 Hub");return;
                    }
                    sourceLabels.clear();
                    JSONArray groups=catalog.optJSONArray("groups");
                    if(groups!=null)for(int n=0;n<groups.length();n++)sourceLabels.add(groups.getString(n));
                    sessionDialog=SourceEditor.edit(this,row);
                }else if(!row.optBoolean("enabled")){
                    toast("请先在订阅源中启用该栏目");
                }else{
                    reset();fromDelivery=true;source=row.getInt("id");sourceName=row.optString("name");tab=0;showFeed(false);
                }
                return;
            }
            toast("未找到该投递来源，请重新加载");
        },error->toast(Hub.message(error)));
    }
    void sourceRow(LinearLayout body,JSONObject x){
        LinearLayout row=box(true),desc=box(false);pad(row,0,10);
        String name=x.optString("name");
        boolean enabled=x.optBoolean("enabled");
        TextView title=text(name,16,enabled?INK:MUTED,true);
        title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
        desc.addView(title);gap(desc,4);
        String label=x.optString("label");
        String info=groupView?SourceGroups.type(x):label;
        if(!enabled)info=x.optBoolean("archived")?"已归档":"已停用";
        if(!info.isEmpty()){
            TextView meta=text(info,12,enabled?GREEN:MUTED,false);
            meta.setMaxLines(1);meta.setEllipsize(TextUtils.TruncateAt.END);desc.addView(meta);gap(desc,3);
        }
        long last=x.optLong("last_success");
        boolean failed=SourceStatus.failed(x);
        if(SourceStatus.waiting(x))desc.addView(text(validationHint(x),13,GREEN,true));
        else if(SourceStatus.awaitingContent(x))desc.addView(text("暂时没有新内容 · "+retryTime(x),13,MUTED,false));
        else desc.addView(text(x.optInt("count")+" 篇  ·  "+(last>0?
                (failed?"上次成功 "+stamp(last):when(last)+"更新"):"尚未更新"),12,MUTED,false));
        if(failed)desc.addView(text(sourceProblem(x)+" · "+retryTime(x),12,RED,false));
        if("x".equals(x.optString("kind"))&&Boolean.TRUE.equals(x.opt("x_partial"))){
            boolean replies=x.optBoolean("include_replies"),reposts=x.optBoolean("include_reposts");
            String missing=replies==reposts?"回复或转发":replies?"回复":"转发";
            desc.addView(text("本次可能缺少"+missing,12,MUTED,false));
        }
        fill(row,desc);
        boolean archived=x.optBoolean("archived");
        if(x.optBoolean("read_only")){
            TextView action=text(enabled?"阅读  ›":"只读",14,enabled?GREEN:MUTED,false);
            pad(action,10,10);row.addView(action);
            if(enabled&&!archived)row.setOnClickListener(v->{
                reset();source=x.optInt("id");sourceName=name;tab=0;showFeed(false);
            });
            body.addView(row);line(body);return;
        }
        if(x.has("version")){
            TextView edit=action(archived?"恢复":"编辑",()->{
                if(archived)SourceEditor.archive(this,x,false);
                else SourceEditor.edit(this,x);
            });
            edit.setContentDescription((archived?"恢复 ":"编辑 ")+name);row.addView(edit);
        }
        if(archived&&SourceEditor.canDelete(x))row.addView(SourceEditor.deleteButton(this,x,null));
        if(archived){body.addView(row);line(body);return;}
        Switch toggle=new Switch(this);toggle.setChecked(x.optBoolean("enabled"));toggle.setContentDescription("订阅 "+name);
        add(row,toggle,dp(52),dp(48),0);
        toggle.setOnClickListener(v->{
            boolean on=toggle.isChecked();toggle.setEnabled(false);
            int source=x.optInt("id");
            async(()->hub.call("sources/"+source,"PATCH",new JSONObject().put("enabled",on)),s->{
                sources(sourceScroll.getScrollY());
            },e->{toggle.setChecked(!on);toggle.setEnabled(true);toast(Hub.message(e));});
        });
        desc.setOnClickListener(v->{
            if(!toggle.isChecked()){toast("请先启用此订阅");return;}
            reset();source=x.optInt("id");sourceName=name;site=PublicArchive.identify(x.optString("value"));tab=0;showFeed(false);
        });
        body.addView(row);line(body);
    }
    SourceLink resolveShare(String address) throws java.io.IOException {
        return BiliShare.resolve(address,BiliShare::redirect);
    }
    void newSource(){new SourceForm(this).show();}
    void connections(){ConnectionPage.show(this);}
    void endSession(String session,JSONObject close,Failed failure){
        int origin=version;
        Hub current=hub;
        current.execute(()->{
            try{
                if(!current.endSession(session,close))return;
            }catch(Exception error){
                runOnUiThread(()->{
                    if(!session.equals(current.generation()))return;
                    if(origin==version&&!isFinishing()&&!isDestroyed())failure.accept(error);
                    else Toast.makeText(getApplicationContext(),close==null?"未确认退出，请检查设备授权":"未确认注销，请重新登录后核对",Toast.LENGTH_LONG).show();
                });
                return;
            }
            runOnUiThread(()->{
                if(current.paired()||isDestroyed()||isFinishing())return;
                if(!"pair".equals(page))pair();
                if(pairMessage!=null)pairMessage.setText(close==null?"已退出并清除本机缓存":"已申请注销");
                if(close!=null)toast("已申请注销，7 天内可联系管理员恢复");
            });
        });
    }
    void logout(){
        String session=hub.generation();
        sessionDialog=new AlertDialog.Builder(this).setTitle("退出并清除本机缓存？")
                    .setMessage("服务器保留订阅、已读和收藏。本机会清除当前账号的登录凭据、缓存和正文位置。其他已记住的账号仍可登录，X 登录需在 X 页单独清除。")
                    .setNegativeButton("取消",null).setPositiveButton("退出",(d,k)->endSession(session,null,e->sessionDialog=new AlertDialog.Builder(this).setTitle("未确认服务器已退出")
                            .setMessage(Hub.message(e)+"\n只清除本机后，服务器仍可能保留设备授权。请用原账号在网页撤销旧设备。")
                            .setNegativeButton("取消",null).setPositiveButton("只清除本机",(a,b)->{
                                synchronized(Hub.class){if(session.equals(hub.generation()))forget();}
                            }).show())).show();
    }
    void settings(){
        boolean[] options={hub.prefs.getBoolean("images",true)};
        LinearLayout title=box(false);pad(title,24,16);
        title.addView(text("阅读设置",20,INK,true));
        title.addView(action("连接与设备",()->{readingSettings.dismiss();connections();}));
        if(XPage.config(this).getInt("xMode",0)==3)
            title.addView(action("恢复 X 推荐",()->{readingSettings.dismiss();XPage.settings(this);}));
        readingSettings=new AlertDialog.Builder(this).setCustomTitle(title)
                .setMultiChoiceItems(new String[]{"显示封面和配图"},options,(d,i,on)->hub.prefs.edit().putBoolean("images",on).apply())
                .setPositiveButton("完成",null)
                .show();
    }
    void checks(){
        begin("checks");
        header("桌面组件与离线检查",true);line(screen);
        ScrollView scroll=new ScrollView(this);
        LinearLayout body=box(false);pad(body,20,16);scroll.addView(body);add(screen,scroll,MATCH,0,1);
        String appVersion="";
        try{appVersion=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
        catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
        body.addView(text(getString(R.string.app_name)+" "+appVersion+"   ·   Android "+Build.VERSION.RELEASE,14,MUTED,false));
        gap(body,16);
        int[] ids=AppWidgetManager.getInstance(this).getAppWidgetIds(new ComponentName(this,Shelf.class));
        body.addView(text("桌面组件   "+ids.length+" 个",18,INK,true));gap(body,8);
        if(ids.length==0){
            String app=getString(R.string.app_name);
            body.addView(text("当前「"+app+"」没有绑定组件。正式版和体验版分别统计。长按桌面空白处，在小组件中选择「"+app+"」。",14,MUTED,false));
            body.addView(action("添加桌面组件",this::pin));
        }else{
            Map<String,Integer> modes=new LinkedHashMap<>();
            for(int id:ids)modes.merge(hub.prefs.getString("mode."+id,"picks"),1,Integer::sum);
            for(String mode:modes.keySet())
                body.addView(snapshot(Shelf.label(mode,hub.cached("shelf."+mode)),mode,modes.get(mode)));
            String last=hub.prefs.getString("lastWidgetFailure","");
            if(!last.isEmpty())body.addView(text(last,14,RED,false));
            body.addView(text(Shelf.meteredRestriction(this)?"当前计费网络限制了拾页后台流量，可打开系统设置核对。":
                "如仅在桌面更新失败，打开拾页可重新同步。请检查系统是否允许拾页后台联网及后台运行。",14,MUTED,false));
            body.addView(action("查看拾页系统设置",()->{
                try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package",getPackageName(),null)));}
                catch(ActivityNotFoundException|SecurityException unavailable){toast("请从系统设置打开拾页应用信息");}
            }));
            body.addView(text("点每个组件顶部的名称，独立选择精选、最新或我的分组。请在绑定组件的同一版本中编辑订阅。",14,MUTED,false));
            gap(body,6);
            body.addView(text("「同步」是手机取得简讯的时间，「来源」是这批简讯的来源最近一次更新的时间。刷新组件不会立即重抓所有订阅。",14,MUTED,false));
            TextView refresh=action("刷新桌面组件",()->{});
            refresh.setOnClickListener(v->{
                int versionAtStart=version;
                refresh.setEnabled(false);refresh.setText("正在刷新…");
                Shelf.work.execute(()->{
                    boolean ok=Shelf.load(getApplicationContext(),ids);
                    runOnUiThread(()->{
                        if(isDestroyed()||versionAtStart!=version)return;
                        if(!hub.paired()){pair();return;}
                        toast(ok?"已重新获取桌面快照":"未能刷新全部组件，请检查网络");
                        checks();
                    });
                });
            });
            body.addView(refresh);
        }
        line(body);gap(body,16);
        int articles=0;
        for(String key:hub.prefs.getAll().keySet())
            if(key.startsWith("article.")&&!key.endsWith(".at"))articles++;
        body.addView(text("离线正文   "+articles+" 篇",18,INK,true));gap(body,6);
        body.addView(text("保留最近打开的 20 篇正文。配图和原文网页可能仍需联网。",14,MUTED,false));
        gap(body,18);line(body);gap(body,16);
        body.addView(text("应用内浏览器",18,INK,true));gap(body,6);
        String provider="未检测到系统 WebView，请在系统设置中检查是否已启用。";
        try{
            android.content.pm.PackageInfo info=android.webkit.WebView.getCurrentWebViewPackage();
            if(info!=null)provider="系统 WebView "+info.versionName+"。请从文章详情打开原文验证加载。";
        }catch(RuntimeException|LinkageError ignored){}
        body.addView(text(provider,14,MUTED,false));
    }
    TextView snapshot(String label,String mode,int count){
        long at=hub.prefs.getLong("shelf."+mode+".at",0);
        JSONArray rows=hub.cached("shelf."+mode).optJSONArray("items");
        String summary=at>0&&rows!=null?rows.length()+" 条 · "+stamp(at/1000)+" 获取":"尚未获取快照";
        return text(label+" × "+count+"    "+summary,14,MUTED,false);
    }
    void forget(){hub.forget();if(!page.equals("pair"))pair();}
    void pin(){
        AppWidgetManager m=AppWidgetManager.getInstance(this);
        if(!m.isRequestPinAppWidgetSupported()||!m.requestPinAppWidget(new ComponentName(this,Shelf.class),null,null))
            toast("请长按桌面，在小组件中选择拾页");
    }
}
