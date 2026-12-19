package cn.shiye.reader;

import android.app.AlertDialog;
import android.content.*;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.util.Arrays;
import org.json.*;

/** 登录、切换和重新配对共用同一个表单。所有成功回调均受发起页及原会话约束。 */
final class LoginPage {
    private final Main m;
    private final Hub hub;
    private final boolean login,replacing;
    private final String previous;
    private final int version;
    private EditText address,username,code;
    private CheckBox remember;
    private TextView connect,choices;
    private boolean busy;

    LoginPage(Main main,boolean login){
        m=main;hub=m.hub;this.login=login;
        previous=hub.generation();replacing=hub.paired();version=m.version;
    }
    private boolean current(){
        return !busy&&version==m.version&&previous.equals(hub.generation())&&!m.isFinishing()&&!m.isDestroyed();
    }
    void show(){
        ScrollView scroll=new ScrollView(m);
        m.add(m.screen,scroll,Main.MATCH,0,1);
        LinearLayout panel=m.box(false);m.pad(panel,24,22);scroll.addView(panel);
        if(!replacing){
            LinearLayout brand=m.box(true);
            ImageView logo=new ImageView(m);logo.setImageResource(R.drawable.mark);m.add(brand,logo,m.dp(44),m.dp(44),0);
            brand.addView(m.text("  拾页",29,Main.INK,true));panel.addView(brand);
            m.gap(panel,18);
        }
        choices=m.action("选择已记住的账号",this::list);
        choices.setBackground(m.round(Main.MINT,14));
        choices.setVisibility(hub.saved.any()?View.VISIBLE:View.GONE);panel.addView(choices);
        m.gap(panel,10);
        if(!login)panel.addView(m.text("在内网管理页选择「配对手机」，输入 10 分钟内有效的一次性码。",14,Main.MUTED,false));
        LinearLayout label=m.box(true);
        m.fill(label,m.text("服务器地址",14,Main.MUTED,true));
        if(login&&!BuildConfig.SHIYE_DIRECT.isEmpty())
            label.addView(m.action("预设线路",this::presets));
        panel.addView(label);
        address=m.serverAddress=m.edit("域名或 IP，可带端口");
        address.setSaveEnabled(false);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        panel.addView(address);
        if(replacing&&login&&hub.routesEnabled())panel.addView(m.action("选择已验证的线路",this::endpoints));
        username=m.edit("账号");code=m.password=m.edit(login?"密码":"8 位配对码");
        if(login){
            username.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            username.setSaveEnabled(false);username.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            panel.addView(username);
            code.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }else{
            code.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});code.setLetterSpacing(.18f);
        }
        code.setSaveEnabled(false);code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);panel.addView(code);
        remember=m.loginRemember=new CheckBox(m);remember.setText("记住此账号，切换时免输密码");
        remember.setTextColor(Main.INK);remember.setChecked(true);panel.addView(remember);
        m.pairMessage=m.text("",14,Main.RED,false);panel.addView(m.pairMessage);m.gap(panel,8);
        connect=m.primary(title(),this::submit);panel.addView(connect);
        panel.addView(m.action(login?"使用配对码":"使用账号密码登录",()->{
            if(!current())return;
            String target=address.getText().toString(),cert=m.importedCertificate;
            m.pair(!login);m.setProfile(target,cert);m.loginRemember.setChecked(remember.isChecked());
        }));
        m.profileAction=m.action("导入服务器配置",this::importProfile);
        String initial=hub.server();
        if(!replacing&&initial.equals("https://127.0.0.1:18443"))initial="";
        m.setProfile(initial,replacing?hub.prefs.getString("certificate",""):"");
        if(login){
            m.editDomain=m.action("使用此证书连接公网域名",()->{
                if(!current())return;
                address.setEnabled(true);address.setText("");address.requestFocus();code.setText("");
                m.editDomain.setVisibility(View.GONE);
            });
            m.editDomain.setVisibility(m.importedCertificate.isEmpty()?View.GONE:View.VISIBLE);
            panel.addView(m.editDomain);
        }
        panel.addView(m.action("帮助与关于",()->ReaderHelp.show(m)));
        LinearLayout extra=m.box(false);extra.setVisibility(View.GONE);
        panel.addView(m.action("更多选项",()->extra.setVisibility(extra.getVisibility()==View.GONE?View.VISIBLE:View.GONE)));
        panel.addView(extra);
        extra.addView(m.profileAction);
        if(!m.importedCertificate.isEmpty())extra.setVisibility(View.VISIBLE);
        ConnectionPage.webLink(m,extra);
        if(XPage.config(m).getInt("xMode",0)!=3)extra.addView(m.action("直接浏览 X 推荐",()->XPage.open(m)));
        extra.addView(m.action("X 打开方式",()->XPage.settings(m)));
        extra.addView(m.text("只加密保存设备授权，不保存密码。共享设备请取消记住并在使用后退出。",13,Main.MUTED,false));
    }
    private void presets(){
        if(!current())return;
        String[] urls={Hub.DEFAULT,BuildConfig.SHIYE_DIRECT,BuildConfig.SHIYE_BACKUP};
        String[] labels={"自动选择（推荐）","IPv6 直连\n"+urls[1],"备用域名\n"+urls[2]};
        m.sessionDialog=new AlertDialog.Builder(m).setTitle("选择登录线路")
            .setItems(Arrays.copyOf(labels,urls[2].isEmpty()?2:3),(dialog,i)->{
                if(current()){m.setProfile(urls[i],"");code.setText("");}
            }).setNegativeButton("取消",null).show();
    }
    private void importProfile(){
        if(!current())return;
        if(!m.importedCertificate.isEmpty()){m.setProfile("","");code.setText("");return;}
        try{
            m.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*"),Main.OPEN_PROFILE);
        }catch(ActivityNotFoundException e){m.toast("未找到系统文件选择器");}
    }
    private void endpoints(){
        if(!current())return;
        m.async(()->new JSONObject().put("addresses",new JSONArray(Arrays.asList(hub.addresses()))),r->{
            if(!current())return;
            JSONArray urls=r.getJSONArray("addresses");
            String[] labels=new String[urls.length()];
            for(int i=0;i<labels.length;i++)labels[i]=urls.getString(i);
            m.sessionDialog=new AlertDialog.Builder(m).setTitle("登录地址").setItems(labels,(d,i)->{
                if(current())m.setProfile(labels[i],hub.prefs.getString("certificate",""));
            }).setNegativeButton("取消",null).show();
        },e->m.pairMessage.setText(Hub.message(e)));
    }
    private String title(){return login?(replacing?"登录并切换":"登录"):"确认配对";}
    private void submit(){
        if(!current())return;
        String user=username.getText().toString().trim();
        String target;
        try{target=Hub.enteredOrigin(address.getText().toString());}
        catch(Hub.Problem e){m.pairMessage.setText(e.getMessage());return;}
        if(login&&(user.isEmpty()||code.length()==0)){m.pairMessage.setText("请输入账号和密码");return;}
        if(!login&&code.length()!=8){m.pairMessage.setText("请输入完整的 8 位配对码");return;}
        String cert=m.importedCertificate;
        boolean keep=remember.isChecked();
        Runnable send=()->{
            if(!current())return;
            String secret=code.getText().toString();code.setText("");
            run(()->(login?hub.prepareLogin(target,user,secret,cert,previous):
                    hub.preparePair(target,secret,cert,previous)).put("remember",keep));
        };
        if(!replacing)send.run();
        else m.sessionDialog=new AlertDialog.Builder(m).setTitle(login?"切换到 "+user+"？":"确认重新配对？")
                .setMessage(target+"\n\n"+notice()).setNegativeButton("取消",null)
                .setPositiveButton("确认切换",(d,i)->send.run()).show();
    }
    private String notice(){
        return (hub.remember()&&!hub.account().isEmpty()?"当前账号将保留在本机，切回时无需密码。":"当前账号将从本机移除，旧授权需在管理页撤销。")+
                "切换后清除旧缓存和正文位置，桌面组件将显示新账号的内容。X 登录独立保留。";
    }
    private void run(Main.Job job){
        if(!current())return;
        busy=true;choices.setEnabled(false);connect.setEnabled(false);connect.setText("正在验证…");
        boolean editable=address.isEnabled();
        remember.setEnabled(false);username.setEnabled(false);code.setEnabled(false);
        m.profileAction.setEnabled(false);address.setEnabled(false);m.pairMessage.setText("");
        m.async(job,m::activate,e->{
            busy=false;choices.setEnabled(true);choices.setVisibility(hub.saved.any()?View.VISIBLE:View.GONE);
            connect.setEnabled(true);connect.setText(title());m.profileAction.setEnabled(true);
            remember.setEnabled(true);username.setEnabled(true);code.setEnabled(true);
            address.setEnabled(editable);m.pairMessage.setText(Hub.message(e));
        });
    }
    private void list(){
        if(!current())return;
        m.async(hub.saved::choices,data->{
            if(!current())return;
            JSONArray rows=data.getJSONArray("rows");
            if(rows.length()==0){choices.setVisibility(View.GONE);return;}
            String[] labels=new String[rows.length()];
            JSONObject[] records=new JSONObject[rows.length()];
            for(int i=0;i<rows.length();i++){
                JSONObject row=records[i]=rows.getJSONObject(i);
                labels[i]=row.optBoolean("invalid")?"本机授权无法读取":row.getString("name")+"\n"+row.getString("server");
            }
            m.sessionDialog=new AlertDialog.Builder(m).setTitle("已记住的账号")
                    .setItems(labels,(d,i)->select(labels[i],records[i])).setNegativeButton("取消",null).show();
        },e->m.pairMessage.setText(Hub.message(e)));
    }
    private void select(String label,JSONObject row){
        if(!current())return;
        String id=row.optString("id");
        AlertDialog.Builder dialog=new AlertDialog.Builder(m).setTitle(label).setNegativeButton("取消",null)
                .setNeutralButton("忘记",(d,i)->{
                    if(!current())return;
                    m.sessionDialog=new AlertDialog.Builder(m).setTitle("从本机忘记账号？")
                            .setMessage("本机会移除记住的登录凭据。服务器授权仍有效，可在管理页撤销。")
                            .setNegativeButton("取消",null).setPositiveButton("忘记",(a,b)->{
                                if(!current())return;
                                hub.saved.remove(id,null);choices.setVisibility(hub.saved.any()?View.VISIBLE:View.GONE);
                            }).show();
                });
        if(!row.optBoolean("invalid"))dialog.setMessage(replacing?notice():"验证设备授权后登录。")
                .setPositiveButton(replacing?"确认切换":"登录",(d,i)->run(()->hub.prepareSaved(id,previous)));
        m.sessionDialog=dialog.show();
    }
}
