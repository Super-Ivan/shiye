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
    static final String[] FILTERS={"following","unread","video","hot","knowledge","all"};
    static final String[] NAMES={"订阅","未读","视频","热榜","知识","全部"};
    ArrayList<JSONObject> items=new ArrayList<>();
    ReadingSections sections;
    ReadingPager pager;
    int tab,section,version,source;
    String query="",sourceName="",cursor="",page="",selected="",cacheKey="";
    boolean searching,loading;
    ListView list;
    TextView note;
    TextView historyLink;
    PublicArchive.Site site;
    AlertDialog readingSettings,sessionDialog;
    private String activeSession;
    private boolean changingSession,loginMode;
    private EditText password;
    final SharedPreferences.OnSharedPreferenceChangeListener sessionListener=(prefs,key)->{
        if(isDestroyed()||isFinishing()||changingSession)return;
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
            pairMessage.setText("设备已退出，请重新配对");
        }
    }
    EditText serverAddress;
    TextView profileAction,pairMessage;
    String importedCertificate="";
    static final int OPEN_PROFILE=92,IMPORT_RSS=93,EDIT_SECTIONS=94;
    JSONObject sourceStatus;
    boolean offline;
    boolean checkingCache;
    long lastCheck;
    JSONObject opened;
    Cards cards;
    int savedTop,savedIndex;
    ReadingPosition readingPosition;

    void begin(String name){
        if(password!=null){password.setText("");password=null;}
        if("pair".equals(page)){
            if(sessionDialog!=null)sessionDialog.dismiss();
            sessionDialog=null;
            serverAddress=null;profileAction=pairMessage=null;importedCertificate="";
        }
        if(pager!=null){pager.finish();pager.remember();pager=null;}
        if(readingPosition!=null){readingPosition.save();readingPosition=null;}
        opened=null;
        page=name;version++;loading=false;
        screen=box(false);screen.setBackgroundColor(PAPER);setContentView(screen);
    }
    void nav(){
        navigation(tab,XPage.config(this).getInt("xMode",0)!=3,n->{
            if(n==3){XPage.open(this);return;}
            tab=n;reset();home();
        });
    }

    interface Job {JSONObject run() throws Exception;}
    interface Done {void accept(JSONObject result) throws Exception;}
    interface Failed {void accept(Exception error);}
    void async(Job job,Done done,Failed fail){
        int v=version;
        String session=hub.generation();
        hub.execute(()->{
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
                pair(state.getBoolean("loginMode"));
                if(state.containsKey("pairOrigin"))
                    setProfile(state.getString("pairOrigin",""),state.getString("pairCertificate",""));
            }else if(state.getBoolean("connections"))connections();
            else if(state.getBoolean("checks"))checks();else if(!selected.isEmpty())detail(selected);else home();
        }else enter(getIntent());
    }
    @Override protected void onSaveInstanceState(Bundle s){
        super.onSaveInstanceState(s);
        if(!activeSession.equals(hub.generation()))return;
        s.putString("sessionTag",hub.sessionTag());
        s.putBoolean("loginMode",loginMode);
        s.putBoolean("groupView",groupView);s.putString("sourceFilter",sourceFilter);
        s.putInt("tab",tab);s.putInt("section",section);s.putInt("source",source);s.putString("name",sourceName);
        if(site!=null)s.putString("archiveHome",site.home);
        s.putBoolean("searching",searching);s.putString("q",query);s.putString("item",selected);
        s.putBoolean("checks","checks".equals(page));
        s.putBoolean("connections","connections".equals(page));
        s.putBoolean("pairing","pair".equals(page));
        // 切到浏览器取码时进程可能被回收。仅保留合法地址及已确认的公开证书。
        if("pair".equals(page)){
            try{
                s.putString("pairOrigin",Hub.enteredOrigin(serverAddress.getText().toString()));
                s.putString("pairCertificate",importedCertificate);
            }catch(Hub.Problem invalid){
                s.putString("pairOrigin","");
            }
        }
    }
    private long lastRouteCheck;
    private void learnRoutes(){
        long now=SystemClock.elapsedRealtime();
        if(!hub.paired()||hub.routesDisabled()||hub.remoteActive()||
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
            }catch(Exception ignored){/* 外出时保留在家取得的配置。 */}
        });
    }
    @Override protected void onResume(){
        super.onResume();
        learnRoutes();
        Shelf.foreground(hub);
    }
    @Override protected void onPause(){
        Shelf.background();
        if(pager!=null)pager.remember();
        if(readingPosition!=null)readingPosition.save();
        super.onPause();
    }
    @Override protected void onDestroy(){
        if(password!=null)password.setText("");
        hub.prefs.unregisterOnSharedPreferenceChangeListener(sessionListener);
        super.onDestroy();
    }
    @Override protected void onRestart(){
        super.onRestart();
        if(!hub.paired()){checkSession();return;}
        if("pair".equals(page))return;
        if("connections".equals(page))connections();
        else if("checks".equals(page))checks();
        else if(!loading){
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
        site=null;
        if(pager!=null)pager.remember();
        selected="";source=0;query="";searching=false;items.clear();savedIndex=savedTop=0;
    }
    @Override public void onBackPressed(){
        if(page.equals("pair")&&hub.paired()){connections();return;}
        if(page.equals("connections")){home();return;}
        if(page.equals("checks")){connections();return;}
        if(page.equals("detail")){
            selected="";
            if(items.isEmpty())home();else showFeed(true);
        }else if(searching){searching=false;query="";showFeed(false);}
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
        serverAddress.setEnabled(certificate.isEmpty()&&!(loginMode&&hub.paired()));
        serverAddress.setText(address);
        profileAction.setText(certificate.isEmpty()?"导入服务器配置":"移除已导入的配置");
        pairMessage.setText("");
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==EDIT_SECTIONS){
            if(!hub.paired())checkSession();
            else if("feed".equals(page)&&pager!=null){
                ReadingSections updated=new ReadingSections(hub);
                if(result==RESULT_OK||!updated.titles.equals(sections.titles)){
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
        async(()->hub.profile(data.getData()),profile->{
            String destination=profile.getString("origin"),cert=profile.getString("certificate");
            new AlertDialog.Builder(this).setTitle("核对服务器证书")
                .setMessage(destination+"\n\nSHA-256\n"+profile.getString("sha256")+
                    "\n\n请通过 NAS 终端独立核对指纹。此证书只用于拾页连接上方地址。")
                .setNegativeButton("取消",null)
                .setPositiveButton("核对一致，导入",(d,i)->setProfile(destination,cert)).show();
        },e->pairMessage.setText(Hub.message(e)));
    }
    void pair(){pair(false);}
    void pair(boolean login){
        boolean replacing=hub.paired();
        boolean switching=login&&replacing;
        loginMode=login;
        sections=null;section=0;
        if(readingSettings!=null)readingSettings.dismiss();
        if(sessionDialog!=null)sessionDialog.dismiss();
        sessionDialog=readingSettings=null;
        list=null;cards=null;sourceStatus=null;offline=false;lastCheck=0;checkingCache=false;
        sourceName=cursor=cacheKey="";note=historyLink=typography=readButton=null;
        sourceScroll=null;detailStar=null;
        begin("pair");reset();tab=0;sourceFilter="";sourceLabels.clear();groupView=false;
        if(replacing)header(switching?"切换账号":"更换服务器或重新配对",true);
        ScrollView scroll=new ScrollView(this);screen.addView(scroll);
        LinearLayout panel=box(false);pad(panel,28,30);scroll.addView(panel);
        gap(panel,10);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.mark);add(panel,logo,dp(66),dp(66),0);
        gap(panel,24);
        panel.addView(text("拾页",36,INK,true));gap(panel,10);
        TextView intro=text(switching?"在家庭网络输入另一账号和密码。验证成功后才会切换，返回或输错密码会保留当前账号。":
                replacing?"新配对成功后才切换。返回或输入错误，不影响原来的连接。":"把每天想读的内容，收在一起。",17,MUTED,false);
        panel.addView(intro);gap(panel,24);
        panel.addView(text("连接服务器",20,INK,true));gap(panel,8);
        EditText address=serverAddress=edit("域名或 IP，可带端口");
        address.setSaveEnabled(false);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(hub.server());panel.addView(address);gap(panel,10);
        if(!switching)panel.addView(action(login?"使用配对码":"使用账号密码登录",()->{
            String target=address.getText().toString(),cert=importedCertificate;
            pair(!login);
            if(!replacing)setProfile(target,cert);
        }));
        panel.addView(text(login?"请使用管理员提供的账号。管理员可使用 admin 和管理密码。本机不保存密码。":
            replacing?"同一台 Hub 切换公网域名，请返回选择「切换线路」，无需新码。换服务器请填新地址，再输入新码。":(Hub.DEFAULT.startsWith("https://127.0.0.1")?
            "通用版请先填写家庭服务器地址或导入配置。":"家庭版已预填服务器地址。")+
            "在家庭网络打开管理页，登录后选择「配对手机」。配对码 10 分钟内有效。",15,MUTED,false));
        gap(panel,20);
        EditText username=edit("账号"),code=edit(login?"密码":"8 位配对码");
        if(login){
            username.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            username.setSaveEnabled(false);username.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            panel.addView(username);
            password=code;
            code.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }else{
            code.setInputType(InputType.TYPE_CLASS_NUMBER);
            code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});code.setLetterSpacing(.18f);
            code.setTextSize(23);
        }
        code.setSaveEnabled(false);code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);panel.addView(code);
        TextView result=pairMessage=text("",14,RED,false);panel.addView(result);gap(panel,12);
        String title=switching?"登录并切换":login?"登录并开始阅读":"连接并开始阅读";
        TextView connect=primary(title,()->{});
        connect.setOnClickListener(v->{
            String user=username.getText().toString().trim();
            if(login&&(user.isEmpty()||code.length()==0)){result.setText("请输入账号和密码");return;}
            if(!login&&code.length()!=8){result.setText("请输入完整的 8 位配对码");return;}
            String previous=hub.generation(),target=address.getText().toString(),certificate=importedCertificate;
            int current=version;
            Runnable submit=()->{
                if(current!=version||!previous.equals(hub.generation()))return;
                String s=code.getText().toString();
                if(login)code.setText("");
                connect.setEnabled(false);result.setText("");connect.setText("正在连接…");
                profileAction.setEnabled(false);address.setEnabled(false);
                async(()->login?hub.prepareLogin(Hub.enteredOrigin(target),user,s,certificate,previous):
                        hub.preparePair(Hub.enteredOrigin(target),s,certificate,previous),r->{
                    changingSession=true;
                    try{hub.finishPair(r);activeSession=hub.generation();}
                    finally{changingSession=false;}
                    hideKeys(code);lastRouteCheck=0;learnRoutes();home();Shelf.refresh(this);
                },err->{connect.setEnabled(true);profileAction.setEnabled(true);address.setEnabled(!switching&&certificate.isEmpty());
                    connect.setText(title);result.setText(Hub.message(err));});
            };
            if(!replacing)submit.run();
            else sessionDialog=new AlertDialog.Builder(this).setTitle(login?"切换到 "+user+"？":"确认重新配对？")
                .setMessage("成功后清除本机旧缓存、正文位置和连接设置，桌面组件将显示新账号内容。原账号保留已读和收藏，请在原管理页撤销旧设备授权。X 登录需单独清除。")
                .setNegativeButton("取消",null).setPositiveButton(login?"确认切换":"确认配对",(d,i)->submit.run()).show();
        });
        panel.addView(connect);
        profileAction=action("导入服务器配置",()->{
            if(!importedCertificate.isEmpty()){setProfile(hub.server(),"");code.setText("");return;}
            try{
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*"),OPEN_PROFILE);
            }catch(ActivityNotFoundException e){toast("未找到系统文件选择器");}
        });
        setProfile(hub.server(),replacing?hub.prefs.getString("certificate",""):"");
        if(!switching)panel.addView(profileAction);
        ConnectionPage.webLink(this,panel);
        if(XPage.config(this).getInt("xMode",0)!=3)
            panel.addView(action("直接浏览 X 推荐 · 无需配对",()->XPage.open(this)));
        panel.addView(action("X 打开方式",()->XPage.settings(this)));
        panel.addView(text("自签名服务器请向管理员取得连接配置和证书指纹。远程阅读地址不能用于登录或配对。",13,MUTED,false));
        panel.addView(action("帮助与关于",()->ReaderHelp.show(this)));
    }
    void hideKeys(View v){getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(),0);}

    void showFeed(boolean restore){
        begin("feed");
        historyLink=null;
        if(!restore){items.clear();cursor="";savedIndex=savedTop=0;sourceStatus=null;offline=false;}
        if(searching){
            LinearLayout bar=box(true);pad(bar,6,4);screen.addView(bar);
            button(bar,R.drawable.ic_back,"关闭搜索",this::onBackPressed);
            EditText e=edit("搜索标题和正文");e.setText(query);e.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
            fill(bar,e);
            Runnable submit=()->{query=e.getText().toString().trim();hideKeys(e);showFeed(false);};
            bar.addView(action("搜索",submit));
            e.setOnEditorActionListener((v,action,event)->{submit.run();return true;});
            if(query.isEmpty()){
                e.requestFocus();e.postDelayed(()->getSystemService(InputMethodManager.class).showSoftInput(e,0),180);
            }
        }else{
            LinearLayout bar=header(source!=0?sourceName:tab==1?"我的收藏":"拾页",source!=0);
            if(source==0)bar.addView(action("连接",this::connections));
            button(bar,R.drawable.ic_search,"搜索",()->{searching=true;showFeed(false);});
            button(bar,R.drawable.ic_reload,"刷新",this::refresh);
        }
        if(tab==0 && source==0 && !searching){
            String old=sections==null?null:sections.visible.get(section);
            sections=new ReadingSections(hub);
            section=old==null?Math.min(section,sections.visible.size()-1):Math.max(0,sections.visible.indexOf(old));
            pager=new ReadingPager(this);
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
            cards=new Cards(items,filter());list.setAdapter(cards);
            add(screen,list,MATCH,0,1);
        }
        cards.more=restore&&!cursor.isEmpty();
        nav();
        if(restore){
            list.setSelectionFromTop(savedIndex,savedTop);
            if(items.isEmpty())load(false);
            else if(offline)offlineHint();
            else pageHint();
        }else if(pager!=null&&pager.resumeColumn()){
            // 返回已有栏目时保持快照和锚点，显式刷新才重排。
        }else if(!searching||!query.isEmpty())load(false);
        else hint("输入关键词，查找文章、视频和笔记",null);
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
    String retryTime(JSONObject status){
        long due=status.optLong("due");
        return due*1000L>System.currentTimeMillis()?stamp(due)+" 自动重试":"等待重试";
    }
    void offlineHint(){
        if(cacheKey.equals("items?filter=starred")){
            hint(items.isEmpty()?"离线，暂无缓存的收藏 · 点击重试":"离线 · 仅显示本机缓存的收藏 · 点击重试",()->load(false));
            return;
        }
        long at=hub.prefs.getLong(cacheKey+".at",0);
        hint((at>0?"离线快照  "+stamp(at/1000):"连接中断")+"   ·   点击重试",()->load(false));
    }
    void pageHint(){
        if(sourceStatus!=null && sourceStatus.optInt("failures")>0){
            long last=sourceStatus.optLong("last_success");
            String url=sourceStatus.optString("platform_url");
            boolean link=url.startsWith("https://");
            hint(sourceProblem(sourceStatus)+" · "+(last>0?"缓存于 "+stamp(last):"暂无缓存")+"\n"+
                retryTime(sourceStatus)+(link?"   ·   查看原平台 ↗":""),link?()->{
                    Original.open(this,url);
                }:null);
            note.setTextColor(RED);
        }else{
            hint(items.isEmpty()?(tab==1?"还没有收藏，点击文章旁的书签即可保存":"没有匹配的内容"):"",null);
        }
    }
    void refresh(){
        if(loading)return;
        Shelf.syncVisible(hub,true);
        lastCheck=0;
        if(hub.remoteActive()){load(false);return;}
        if(stateFilter()||source<0||personalColumn()){hint("正在刷新…",null);load(false);return;}
        if(!offline && sourceStatus!=null && sourceStatus.optInt("failures")>0 &&
                sourceStatus.optLong("due")*1000L>System.currentTimeMillis()){
            toast(retryTime(sourceStatus));
            load(false);
            return;
        }
        hint("正在同步订阅…",null);loading=true;
        int sid=source;
        async(()->hub.call("refresh","POST",sid>0?new JSONObject().put("source",sid):new JSONObject()),
            r->pollSync(30),e->{loading=false;toast(Hub.message(e));load(false);});
    }
    void pollSync(int remaining){
        int current=version;
        screen.postDelayed(()->{
            if(current!=version||isDestroyed())return;
            async(()->hub.get("sync"),r->{
                if(r.optBoolean("running")){
                    if(remaining>1){pollSync(remaining-1);return;}
                    toast("仍在后台同步，请稍后查看");
                }
                loading=false;Shelf.refresh(this);load(false);
            },e->{loading=false;load(false);});
        },1000);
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
    void load(boolean more){
        if(loading)return;
        loading=true;
        String group=personalColumn()?sections.visible.get(section):null;
        String route=group!=null?ReadingSections.route(group):"items?filter="+filter()+(source>0?"&source="+source:source<0?"&group="+Uri.encode(sourceName):"")+(query.isEmpty()?"":"&q="+Uri.encode(query));
        cacheKey=route;
        String suffix=more?"&cursor="+cursor:"";
        if(items.isEmpty())hint("正在读取…",null);
        async(()->group==null?hub.get(route+suffix):ReadingSections.readGroup(hub,group,suffix),result->{
            loading=false;
            if(group!=null&&pager!=null){
                sections.titles.put(group,result.getString("sectionName"));
                pager.rename(section);
            }
            if(!more&&!searching){
                hub.save(route,result);
                if(pager!=null)hub.prefs.edit().remove("columnSpot."+sections.visible.get(section)).apply();
            }
            applyPage(result,more);
            if(more&&pager!=null)hub.save(route,result.put("items",new JSONArray(items)));
            offline=false;
            sourceStatus=result.optJSONObject("source_status");
            pageHint();
            if(!more)checkCache(false);
        },err->{
            loading=false;
            if(err instanceof Hub.Problem refused&&refused.status==403){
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
            if(!more&&!searching&&items.isEmpty()){
                if(route.equals("items?filter=starred")){
                    loading=true;
                    async(()->LocalCache.page(hub,route),snapshot->{
                        loading=false;offline=true;applyPage(snapshot,false);
                        offlineHint();
                    },e->{loading=false;hint("读取离线收藏失败，点击重试",()->load(false));});
                    return;
                }
                applyPage(hub.cached(route),false);
            }
            offline=true;
            if(items.isEmpty()||more)hint(Hub.message(err)+"，点此重试",()->load(more));
            else offlineHint();
        });
    }
    void applyPage(JSONObject obj,boolean more){
        if(!more)items.clear();
        JSONArray array=obj.optJSONArray("items");
        if(array!=null)for(int i=0;i<array.length();i++)items.add(array.optJSONObject(i));
        cursor=obj.isNull("next")?"":obj.optString("next","");
        cards.more=!cursor.isEmpty();
        cards.notifyDataSetChanged();
        showArchiveLink();
        if(!more)list.setSelection(0);
    }

    String when(long value){
        if(value==0)return "日期不详";
        long age=(System.currentTimeMillis()/1000-value)/60;
        if(age<1)return "刚刚";
        if(age<60)return age+" 分钟前";
        if(age<1440)return age/60+" 小时前";
        return dated(value,"MM 月 dd 日");
    }
    ImageView picture(JSONObject x,int width){
        ImageView cover=new ImageView(this);
        cover.setBackground(round(MINT,12));cover.setClipToOutline(true);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if(hub.prefs.getBoolean("images",true))Pictures.show(cover,x.optString("image"),width);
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
        boolean more;
        Cards(ArrayList<JSONObject> rows,String filter){items=rows;kind=filter;}
        public int getCount(){return items.size()+(more?1:0);}
        public Object getItem(int i){return i<items.size()?items.get(i):null;}
        public long getItemId(int i){return i;}
        public View getView(int pos,View ignored,ViewGroup parent){
            if(pos>=items.size())return action("加载更多",()->load(true));
            JSONObject x=items.get(pos);
            boolean read=x.optBoolean("read"),video=x.optString("kind").equals("video");
            boolean hasImage=!x.optString("image").isEmpty()&&hub.prefs.getBoolean("images",true);
            boolean lead=(pos==0&&!searching&&tab==0&&source==0&&hasImage)||kind.equals("video")&&hasImage;
            LinearLayout outer=box(false),content=box(false);pad(content,18,0);outer.addView(content);
            if(lead){
                gap(content,15);
                add(content,picture(x,900),MATCH,dp(176),0);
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
            TextView title=text(x.optString("title"),lead?21:18,read?MUTED:INK,!read);
            title.setMaxLines(4);title.setEllipsize(TextUtils.TruncateAt.END);
            column.addView(title);
            String desc=ReadingStyle.preview(withoutHeading(x,"excerpt"));
            if(!kind.equals("hot") && desc.length()>15 && !desc.startsWith(x.optString("title"))){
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
                cards.notifyDataSetChanged();
                if(showingList&&removedAbove>0&&!items.isEmpty())
                    list.setSelectionFromTop(Math.min(first-removedAbove,items.size()-1),top);
                if(removed&&items.isEmpty()&&!loading)load(false);
            }
        }catch(JSONException e){toast("状态更新失败，请刷新");}
    }
    void change(JSONObject x,String key,boolean value){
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
                boolean gone=e instanceof Hub.Problem && ((Hub.Problem)e).status==404;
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
    private void fitTelegramAction(TextView button){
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
        if(target==null)return false;
        try{
            startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(target.url))
                    .setPackage(target.app).addCategory(Intent.CATEGORY_BROWSABLE));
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
            catch(Hub.Problem e){if(e.status==404)purge(key,session);throw e;}
        },article->{
            screen.removeView(msg);
            hub.save("article."+key,article);
            trimCache();
            renderArticle(article,false);
            if(!article.optBoolean("read"))change(article,"read",true);
        },e->{
            JSONObject cached=hub.cached("article."+key);
            if(e instanceof Hub.Problem p&&(p.status==404||p.status==403)){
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
            for(int n=0;n<keys.size()-20;n++)edit.remove(keys.get(n)).remove(keys.get(n)+".at")
                    .remove(ReadingPosition.key(keys.get(n).substring(8)));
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
        body.addView(text((offline?"离线副本  ":"")+x.optString("source_name")+"    "+date,13,GREEN,true));
        gap(body,12);
        TextView headline=text(x.optString("title"),26,INK,true);
        headline.setTextIsSelectable(true);body.addView(headline);gap(body,20);
        PublicArchive.Site author=PublicArchive.identify(x.optString("url"));
        if(author!=null){
            TextView archive=action("浏览"+author.label+"往期  ›",()->PublicArchive.open(this,author));
            archive.setBackground(round(MINT,14));body.addView(archive);gap(body,16);
        }else if(!Original.weeklyEdition(x.optString("url")).isEmpty()||x.optString("title").contains("科技爱好者周刊")){
            TextView archive=action("浏览往期周刊  ›",()->WeeklyArchive.open(this));
            archive.setBackground(round(MINT,14));body.addView(archive);gap(body,16);
        }
        String copy=withoutHeading(x,"body");
        if(copy.trim().isEmpty()||copy.equals(x.optString("title")))copy="此订阅只提供标题，请打开原文查看。";
        final String raw=copy;
        RichArticle article=new RichArticle(this,x,scroll,raw);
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
            String telegram=TelegramLink.parse(url);
            boolean video="video".equals(x.optString("kind"));
            String title=telegram!=null?"在 Telegram 打开":video?"观看原视频 ↗":"打开原文 ↗";
            TextView open=primary(title,()->{
                if(telegram!=null&&openTelegram(telegram))return;
                JSONObject layout=x.optJSONObject("layout");
                if(!video||!openVideoApp(url))
                    Original.open(this,url,layout==null?"":layout.optString("http_original"));
            });
            if(telegram!=null){
                fitTelegramAction(readButton);
                fitTelegramAction(open);
                add(tools,open,0,WRAP,1.5f);
            }else fill(tools,open);
        }
        screen.addView(tools);updateTools(x);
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
    void sources(){sources(0);}
    void sources(int scrollTop){
        begin("sources");
        LinearLayout bar=header("订阅源",false);
        ((TextView)bar.getChildAt(1)).setAutoSizeTextTypeUniformWithConfiguration(
                16,25,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        ImageView find=icon(R.drawable.ic_search,"查找订阅源",()->{});
        find.setEnabled(false);add(bar,find,dp(44),dp(46),0);
        TextView addSource=primary("＋ 添加订阅",this::newSource);
        addSource.setTextSize(14);pad(addSource,12,6);addSource.setMinHeight(dp(40));
        bar.addView(addSource);
        button(bar,R.drawable.ic_more,"阅读设置与桌面组件",()->new AlertDialog.Builder(this)
              .setItems(new String[]{"连接与设备","阅读设置","添加桌面组件","重新加载订阅源","帮助与关于"},(dialog,i)->{
                  if(i==0)connections();else if(i==1)settings();else if(i==2)pin();else if(i==3)sources();else ReaderHelp.show(this);
            }).show());
        line(screen);
        ScrollView scroll=new ScrollView(this);
        sourceScroll=scroll;
        LinearLayout body=box(false);scroll.addView(body);
        pad(body,16,4);add(screen,scroll,MATCH,0,1);nav();
        LinearLayout tools=box(true);
        LinearLayout rss=sourceTool(R.drawable.ic_rss,"批量导入 RSS",()->startActivityForResult(new Intent(this,FeedImport.class),IMPORT_RSS));
        LinearLayout create=sourceTool(R.drawable.ic_plus,"新建分组",()->{});create.setEnabled(false);
        fill(tools,rss);add(tools,new Space(this),dp(10),dp(1),0);fill(tools,create);
        gap(body,10);body.addView(tools);
        LinearLayout search=box(true);body.addView(search);search.setVisibility(View.GONE);
        EditText field=edit("名称、分组或域名");fill(search,field);
        LinearLayout content=box(false);body.addView(content);
        TextView msg=text("正在获取订阅…",14,MUTED,false);pad(msg,0,14);body.addView(msg);
        async(()->hub.get("sources"),obj->{
            if(Hub.remoteResult(obj)){
                addSource.setVisibility(View.GONE);tools.setVisibility(View.GONE);
                find.setVisibility(View.GONE);
                msg.setText(hub.routeLabel()+(hub.prefs.getBoolean("followAll",false)?" · 与家庭订阅同步":" · 自定义范围")+"，管理请连接家庭网络");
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
            SourceGroups groups=new SourceGroups(this,obj);
            Shelf.syncVisible(hub,true);
            create.setOnClickListener(v->groups.edit(""));
            create.setEnabled(true);
            find.setEnabled(true);
            Runnable close=()->{
                hideKeys(field);search.setVisibility(View.GONE);tools.setVisibility(View.VISIBLE);
                groups.render(content);scroll.scrollTo(0,0);
            };
            search.addView(action("取消",close));
            find.setOnClickListener(v->{
                if(search.getVisibility()==View.VISIBLE){close.run();return;}
                scroll.scrollTo(0,0);tools.setVisibility(View.GONE);search.setVisibility(View.VISIBLE);
                field.setText("");field.requestFocus();
                field.post(()->getSystemService(InputMethodManager.class).showSoftInput(field,0));
            });
            field.addTextChangedListener(new TextWatcher(){
                public void beforeTextChanged(CharSequence s,int a,int b,int c){}
                public void onTextChanged(CharSequence s,int a,int b,int c){}
                public void afterTextChanged(Editable s){
                    if(search.getVisibility()==View.VISIBLE)groups.find(s.toString());
                }
            });
            body.removeView(msg);
            groups.render(content);
            if(scrollTop>0)scroll.post(()->scroll.scrollTo(0,scrollTop));
        },e->{msg.setText(getString(R.string.retry,Hub.message(e)));msg.setOnClickListener(v->sources());});
    }
    static String sourceProblem(JSONObject x){
        return switch(x.optString("error")){
            case "http_503","empty_feed" -> "来源暂不可用";
            case "http_429" -> "来源限流";
            case "http_401","http_403" -> "来源拒绝访问";
            case "TimeoutError","timeout" -> "来源响应超时";
            case "not_feed" -> "订阅格式异常";
            default -> "更新失败";
        };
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
        String error=x.optString("error");
        boolean failed=x.optBoolean("enabled")&&!error.isEmpty();
        desc.addView(text(x.optInt("count")+" 篇  ·  "+(last>0?
                (failed?"上次成功 "+stamp(last):when(last)+"更新"):"尚未更新"),12,MUTED,false));
        if(failed)desc.addView(text(sourceProblem(x)+" · "+retryTime(x),12,RED,false));
        fill(row,desc);
        boolean archived=x.optBoolean("archived");
        if(x.has("version")){
            TextView edit=action(archived?"恢复":"编辑",()->{
                if(archived)SourceEditor.archive(this,x,false);
                else SourceEditor.edit(this,x);
            });
            edit.setContentDescription((archived?"恢复 ":"编辑 ")+name);row.addView(edit);
        }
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
    void newSource(){
        LinearLayout form=box(false);pad(form,22,8);
        String[] types={"自动识别主页链接","RSS / Atom","YouTube 频道","B 站视频","B 站动态","微博博主","Telegram 公开频道","X 公开账号"};
        String[] kinds={"","rss","youtube","bili_video","bili_dynamic","weibo","telegram","x"};
        String[] hints={"粘贴公开主页或订阅链接","https://…","UC 开头的频道 ID","UP 主数字 UID","UP 主数字 UID","博主数字 UID","频道用户名，如 @telegram","用户名，如 @_RSSHub"};
        Spinner platform=new Spinner(this);
        ArrayAdapter<String> choices=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,types);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        platform.setAdapter(choices);
        add(form,platform,MATCH,dp(48),0);
        EditText name=edit("名称（可选）"),url=edit(hints[0]);
        url.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        form.addView(url);
        TextView help=text("",14,MUTED,false);pad(help,8,6);form.addView(help);
        RadioGroup scope=new RadioGroup(this);scope.setOrientation(LinearLayout.HORIZONTAL);
        for(String label:new String[]{"视频","动态","全部"}){
            RadioButton item=new RadioButton(this);item.setId(View.generateViewId());item.setText(label);
            scope.addView(item,new RadioGroup.LayoutParams(0,dp(48),1));
        }
        form.addView(scope);form.addView(name);
        AutoCompleteTextView category=SourceEditor.categories(this,"");
        form.addView(category);
        class SharePreview implements Runnable {
            int sequence;
            void lookup(String address,int ticket){
                if(ticket!=sequence||!url.isAttachedToWindow())return;
                java.util.concurrent.CompletableFuture.supplyAsync(()->{
                    try{return resolveShare(address);}
                    catch(java.io.IOException|RuntimeException unavailable){return null;}
                }).thenAccept(link->url.post(()->{
                    if(ticket!=sequence||!url.isAttachedToWindow())return;
                    if(link==null){
                        help.setText(R.string.space_retry);
                        help.setOnClickListener(v->run());
                        return;
                    }
                    url.setText("https://space.bilibili.com/"+link.value+
                            ("bili_dynamic".equals(link.kind)?"/dynamic":""));
                    url.setSelection(url.length());
                }));
            }
            @Override public void run(){
                int ticket=++sequence;
                help.setOnClickListener(null);
                int pos=platform.getSelectedItemPosition();
                if(pos<0)return;
                String raw=url.getText().toString().trim();
                SourceLink link=pos==0?SourceLink.parse(raw):null;
                String address=pos==0?BiliShare.shortUrl(raw):null;
                url.setHint(hints[pos]);
                scope.setVisibility(link!=null&&link.bili()?View.VISIBLE:View.GONE);
                if(link!=null&&link.bili())scope.check(scope.getChildAt(link.kind.equals("bili_dynamic")?1:0).getId());
                name.setHint(link==null?(pos==0?"名称（可选）":"名称"):link.suggestedName());
                if(pos!=0)help.setText(pos==1?"仅支持公开 HTTPS 订阅，请勿填写含密钥的链接。":"只添加公开账号，不需要密码。");
                else if(address!=null){
                    help.setText("正在向 B 站解析个人空间…");
                    url.postDelayed(()->lookup(address,ticket),400);
                }
                else if(link!=null)help.setText(link.kind.equals("rss")?"RSS / Atom · "+link.label+"，请确认链接不含密钥":
                        link.suggestedName()+(link.bili()?"，请选择关注内容":"，可自定义名称"));
                else help.setText(raw.isEmpty()?"可直接粘贴 B 站个人空间分享文案。短链会向 B 站查询。也支持微博、X、Telegram 和 YouTube 频道链接。":
                        "未识别。请粘贴完整 HTTPS 主页链接，或在上方选择平台手动添加。");
            }
        }
        SharePreview preview=new SharePreview();
        platform.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(AdapterView<?> p){}
            public void onItemSelected(AdapterView<?> p,View v,int pos,long id){preview.run();}
        });
        url.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable s){preview.run();}
        });
        preview.run();
        ScrollView scroll=new ScrollView(this);scroll.addView(form);
        AlertDialog d=sessionDialog=new AlertDialog.Builder(this).setTitle("添加订阅").setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton("添加",null).show();
        d.getButton(-1).setOnClickListener(b->{
            int pos=platform.getSelectedItemPosition();
            String raw=url.getText().toString().trim(),custom=name.getText().toString().trim();
            SourceLink link=pos==0?SourceLink.parse(raw):null;
            if(pos==0&&link==null){
                if(BiliShare.shortUrl(raw)==null)preview.run();
                else toast("请先确认短链解析出的账号");
                return;
            }
            String value=link==null?raw:link.value;
            String title=custom.isEmpty()&&link!=null?link.suggestedName():custom;
            int choice=scope.indexOfChild(scope.findViewById(scope.getCheckedRadioButtonId()));
            String[] selected=link==null?new String[]{kinds[pos]}:link.kinds(choice);
            if(title.isEmpty()||value.isEmpty()||(selected[0].equals("rss")&&!value.startsWith("https://"))){
                help.setText("请填写名称和有效的地址或账号");return;
            }
            if(title.codePointCount(0,title.length())>(link!=null&&link.bili()?55:60)){
                help.setText("名称过长，请缩短后重试");return;
            }
            String label=category.getText().toString().trim();
            if(label.codePointCount(0,label.length())>30){help.setText("分类名最多 30 字");return;}
            View[] controls={b,d.getButton(-2),platform,url,name,category,scope.getChildAt(0),scope.getChildAt(1),scope.getChildAt(2)};
            for(View control:controls)control.setEnabled(false);
            d.setCancelable(false);help.setText("正在验证订阅…");
            String session=hub.generation();
            async(()->{
                JSONObject result=new JSONObject();
                for(String kind:selected){
                    if(!session.equals(hub.generation()))throw new java.io.IOException();
                    String suffix=link!=null&&link.bili()?(kind.equals("bili_video")?" · 视频":" · 动态"):"";
                    try{
                        hub.call("sources","POST",new JSONObject().put("kind",kind).put("url",value).put("name",title+suffix).put("label",label));
                        result.put(kind,"已添加");
                    }catch(Exception e){
                        if(!hub.paired())throw e;
                        result.put(kind,Hub.message(e));
                    }
                }
                return result;
            },result->{
                int added=0;
                StringJoiner report=new StringJoiner("\n");
                for(String kind:selected){
                    String status=result.getString(kind);
                    if(status.equals("已添加"))added++;
                    report.add((selected.length==1?"":kind.equals("bili_video")?"视频 · ":"动态 · ")+status);
                }
                if(added>0){
                    d.dismiss();sourceFilter="";sources();
                    if(added<selected.length)new AlertDialog.Builder(this).setTitle("部分订阅已添加")
                        .setMessage(report.toString()+"\n稍后可单独添加未成功的类型。").setPositiveButton("知道了",null).show();
                    else toast(added==2?"已添加视频和动态":"订阅已添加");
                }else{
                    d.setCancelable(true);for(View control:controls)control.setEnabled(true);
                    help.setText(report.toString());
                }
            },e->{
                d.setCancelable(true);for(View control:controls)control.setEnabled(true);
                help.setText(Hub.message(e));
            });
        });
    }
    void connections(){ConnectionPage.show(this);}
    void logout(){
        sessionDialog=new AlertDialog.Builder(this).setTitle("退出并清除本机缓存？")
                    .setMessage("服务器保留订阅、已读和收藏。本机会清除配对、远程凭据、缓存和正文阅读位置。X 登录需在 X 页面「更多」中单独清除。")
                    .setNegativeButton("取消",null).setPositiveButton("退出",(d,k)->async(()->hub.call("session","DELETE",null),
                        r->forget(),e->sessionDialog=new AlertDialog.Builder(this).setTitle("无法从服务器退出")
                            .setMessage("只清除本机数据后可更换服务器，旧服务器上的设备授权仍有效。")
                            .setNegativeButton("取消",null).setPositiveButton("只清除本机",(a,b)->forget()).show())).show();
    }
    void settings(){
        boolean[] options={hub.prefs.getBoolean("images",true)};
        LinearLayout title=box(false);pad(title,24,16);
        title.addView(text("阅读设置",20,INK,true));
        title.addView(text(hub.server(),14,MUTED,false));
        TextView device=text("正在核对设备编号…",14,MUTED,false);title.addView(device);
        title.addView(action("连接与设备",()->{readingSettings.dismiss();connections();}));
        title.addView(action("X 推荐 · 打开方式与入口",()->{readingSettings.dismiss();XPage.settings(this);}));
        readingSettings=new AlertDialog.Builder(this).setCustomTitle(title)
                .setMultiChoiceItems(new String[]{"从原站加载配图"},options,(d,i,on)->hub.prefs.edit().putBoolean("images",on).apply())
                .setPositiveButton("完成",null)
                .show();
        async(()->hub.get("session"),r->{
            String id=r.getString("id");
            hub.prefs.edit().putString("deviceId",id).apply();
            device.setText(getString(R.string.device_id,id));
        },e->{
            String id=hub.prefs.getString("deviceId","");
            device.setText(id.isEmpty()?"暂时无法获取设备编号":getString(R.string.device_id,id));
        });
    }
    void checks(){
        begin("checks");
        header("连接与桌面检查",true);line(screen);
        ScrollView scroll=new ScrollView(this);
        LinearLayout body=box(false);pad(body,20,16);scroll.addView(body);add(screen,scroll,MATCH,0,1);
        String appVersion="";
        try{appVersion=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}
        catch(android.content.pm.PackageManager.NameNotFoundException ignored){}
        body.addView(text(getString(R.string.app_name)+" "+appVersion+"   ·   Android "+Build.VERSION.RELEASE,14,MUTED,false));
        gap(body,16);
        TextView connection=text("正在连接…",18,INK,true);body.addView(connection);
        gap(body,12);
        TextView retry=action("重新检查",this::checks);
        retry.setEnabled(false);body.addView(retry);line(body);gap(body,16);
        body.addView(action("切换线路与管理设备",this::connections));line(body);gap(body,16);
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
        async(()->hub.inspectRoute(hub.preference(),false),result->{
            result.getString("id");connection.setText("已连接 · "+hub.routeLabel());connection.setTextColor(GREEN);
            retry.setEnabled(true);
        },e->{connection.setText(Hub.message(e));connection.setTextColor(RED);retry.setEnabled(true);});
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
