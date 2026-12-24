package cn.shiye.reader;

import android.app.AlertDialog;
import android.content.*;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.util.Arrays;
import org.json.*;

/** 登录、注册和配对共用地址与切换确认。所有成功回调均受发起页及原会话约束。 */
final class LoginPage {
    enum Mode { LOGIN, REGISTER, PAIR }
    final Mode mode;
    private final Main m;
    private final Hub hub;
    private final boolean replacing;
    private final String previous;
    private final int version;
    private EditText address,username,code,confirm,invite;
    private CheckBox remember;
    private TextView connect,choices,changeServer,advanced;
    private boolean busy,binding,keepCertificate;
    boolean defaultAddress;
    private int revision,importRevision=-1;
    boolean acceptsImport(){return current()&&importRevision>=0&&revision==importRevision;}
    static String draft(String raw){
        String value=raw.trim();
        return value.length()<=300&&value.matches("(?i)(?:https?://)?[a-z0-9.:%_-]*")?value:"";
    }
    private TextView transportNote;

    LoginPage(Main main,Mode mode){
        m=main;hub=m.hub;this.mode=mode;
        previous=hub.generation();replacing=hub.paired();version=m.version;
    }
    private boolean active(){
        return version==m.version&&previous.equals(hub.generation())&&!m.isFinishing()&&!m.isDestroyed();
    }
    private boolean current(){return !busy&&active();}
    static String initialAddress(Mode mode,boolean replacing,String server,String preset,String direct){
        if(!replacing&&server.equals(preset)&&mode!=Mode.PAIR&&!direct.isEmpty())return direct;
        if(!replacing&&server.equals("https://127.0.0.1:18443"))return "";
        if(server.equals(preset)&&!direct.isEmpty()&&server.endsWith(":18443"))
            return java.net.URI.create(server).getHost();
        return server;
    }
    void show(){
        ScrollView scroll=new ScrollView(m);
        m.add(m.screen,scroll,Main.MATCH,0,1);
        LinearLayout panel=m.box(false);m.pad(panel,24,22);scroll.addView(panel);
        if(!replacing&&mode!=Mode.REGISTER){
            LinearLayout brand=m.box(true);
            ImageView logo=new ImageView(m);logo.setImageResource(R.drawable.mark);m.add(brand,logo,m.dp(44),m.dp(44),0);
            brand.addView(m.text("  拾页",29,Main.INK,true));panel.addView(brand);
            m.gap(panel,18);
        }
        choices=m.action("选择已记住的账号",this::list);
        choices.setBackground(m.round(Main.MINT,14));
        choices.setVisibility(mode!=Mode.REGISTER&&hub.saved.any()?View.VISIBLE:View.GONE);panel.addView(choices);
        m.gap(panel,10);
        if(mode==Mode.PAIR)panel.addView(m.text("仅供旧设备在内网配对。在 Hub 网页选择「配对手机」，输入 10 分钟内有效的一次性码。",14,Main.MUTED,false));
        if(mode==Mode.REGISTER)panel.addView(m.text("创建个人阅读账号，注册成功后自动登录。",14,Main.MUTED,false));
        LinearLayout label=m.box(true);
        m.fill(label,m.text("服务器地址",14,Main.MUTED,true));
        changeServer=m.action("更换",this::changeServer);
        changeServer.setContentDescription("更换服务器");
        label.addView(changeServer);
        panel.addView(label);
        address=m.serverAddress=m.edit("域名或 IP，可带端口");
        address.setSaveEnabled(false);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        panel.addView(address);
        transportNote=m.text("",13,Main.RED,false);panel.addView(transportNote);
        address.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            public void onTextChanged(CharSequence text,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable text){
                boolean http=text.toString().trim().regionMatches(true,0,"http://",0,7);
                transportNote.setVisibility(http?View.VISIBLE:View.GONE);
                transportNote.setText(http?"HTTP 不加密密码和内容，仅在可信局域网使用。":"");
                revision++;
                if(binding||busy)return;
                defaultAddress=false;
                clearSecrets();
                if(!keepCertificate||http){
                    m.importedCertificate="";keepCertificate=false;profileChanged();
                }
                m.pairMessage.setText("");
            }
        });
        username=m.edit("账号");code=secretField(mode==Mode.PAIR?"8 位配对码":"密码");
        if(mode!=Mode.PAIR){
            username.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            username.setSaveEnabled(false);username.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            panel.addView(username);
            if(mode==Mode.REGISTER)panel.addView(m.text("3–24 位，小写字母开头，可用小写字母、数字和下划线。",13,Main.MUTED,false));
        }else{
            code.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});code.setLetterSpacing(.18f);
        }
        panel.addView(code);
        if(mode==Mode.REGISTER){
            panel.addView(m.text("8–128 个字符，首尾不能有空格。",13,Main.MUTED,false));
            confirm=secretField("确认密码");panel.addView(confirm);
            invite=secretField("邀请码");panel.addView(invite);
            panel.addView(m.text("私有站点需邀请码，请向管理员索取。开放站点可留空。",13,Main.MUTED,false));
        }
        remember=m.loginRemember=new CheckBox(m);remember.setText("记住此账号");
        remember.setTextColor(Main.INK);remember.setChecked(true);panel.addView(remember);
        m.pairMessage=m.text("",14,Main.RED,false);panel.addView(m.pairMessage);m.gap(panel,8);
        connect=m.primary(title(),this::submit);panel.addView(connect);
        if(mode==Mode.LOGIN){
            m.gap(panel,10);
            TextView register=m.action("注册账号",()->changeTo(Mode.REGISTER));
            register.setBackground(m.round(Main.MINT,14));panel.addView(register);
        }else panel.addView(m.action("使用账号密码登录",()->changeTo(Mode.LOGIN)));
        m.profileAction=m.action("导入服务器配置",this::importProfile);
        String initial=initialAddress(mode,replacing,hub.server(),Hub.DEFAULT,BuildConfig.SHIYE_DIRECT);
        m.setProfile(initial,replacing?hub.prefs.getString("certificate",""):"");
        defaultAddress=true;
        m.gap(panel,10);
        LinearLayout footer=m.box(true);panel.addView(footer);
        LinearLayout extra=m.box(false);extra.setVisibility(View.GONE);
        advanced=m.action("高级设置  ▾",()->{
            boolean open=extra.getVisibility()!=View.VISIBLE;
            extra.setVisibility(open?View.VISIBLE:View.GONE);
            advanced.setText(open?"高级设置  ▴":"高级设置  ▾");
            if(open)scroll.post(()->{if(active()&&extra.isShown())scroll.smoothScrollTo(0,extra.getBottom());});
        });
        m.fill(footer,advanced);m.fill(footer,m.action("帮助与关于",()->ReaderHelp.show(m,this::clearSecrets)));
        extra.setBackground(m.round(0xffffffff,16));m.pad(extra,12,6);panel.addView(extra);
        if(mode!=Mode.PAIR){
            if(replacing&&hub.routesEnabled())extra.addView(m.action("选择已验证的地址",this::endpoints));
            else if(!BuildConfig.SHIYE_DIRECT.isEmpty())extra.addView(m.action("预设线路",this::presets));
        }
        extra.addView(m.profileAction);
        if(mode==Mode.LOGIN)extra.addView(m.action("使用配对码（旧版）",()->changeTo(Mode.PAIR)));
    }
    void bindAddress(String target){
        binding=true;keepCertificate=false;defaultAddress=false;
        try{
            address.setEnabled(!busy);address.setText(target);address.setSelection(address.length());
            profileChanged();
        }finally{binding=false;}
    }
    private void focusAddress(){
        address.post(()->{
            if(!current())return;
            address.requestFocus();address.setSelection(address.length());
            m.getSystemService(android.view.inputmethod.InputMethodManager.class)
                .showSoftInput(address,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
    }
    void profileChanged(){
        changeServer.setVisibility(m.importedCertificate.isEmpty()?View.GONE:View.VISIBLE);
    }
    private void changeServer(){
        if(!current())return;
        if(mode==Mode.PAIR){m.setProfile("","");focusAddress();return;}
        // 已导入的服务器可以手填其公网地址。切换到不同站点时不用旧站点的信任配置。
        m.sessionDialog=new AlertDialog.Builder(m).setTitle("更换服务器")
            .setItems(new String[]{"填写其他服务器地址","填写当前服务器的另一个地址"},(d,i)->{
                if(!current())return;
                if(i==0)m.setProfile("","");
                else{keepCertificate=true;address.setEnabled(true);address.setText("");clearSecrets();m.pairMessage.setText("");}
                focusAddress();
            }).setNegativeButton("取消",null).show();
    }
    private EditText secretField(String hint){
        EditText field=m.edit(hint);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setSaveEnabled(false);field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return field;
    }
    void clearSecrets(){
        code.setText("");
        if(confirm!=null){confirm.setText("");invite.setText("");}
    }
    void changeTo(Mode next){
        if(!active()||busy&&mode!=Mode.REGISTER)return;
        String target=address.getText().toString(),cert=m.importedCertificate;
        m.pair(next);
        // 旧配对只用内网预设。用户指定的地址与证书始终一起保留。
        if(!defaultAddress)m.setProfile(target,cert);
        m.loginRemember.setChecked(remember.isChecked());
        if(busy)m.pairMessage.setText("已取消自动登录。注册请求可能已送达，请尝试登录。");
    }
    private void presets(){
        if(!current())return;
        String[] urls={Hub.DEFAULT,BuildConfig.SHIYE_DIRECT,BuildConfig.SHIYE_BACKUP};
        String[] labels={"自动选择（推荐）","IPv6 直连\n"+urls[1],"备用域名\n"+urls[2]};
        m.sessionDialog=new AlertDialog.Builder(m).setTitle("选择登录线路")
            .setItems(Arrays.copyOf(labels,urls[2].isEmpty()?2:3),(dialog,i)->{
                if(current())m.setProfile(urls[i],"");
            }).setNegativeButton("取消",null).show();
    }
    private void importProfile(){
        if(!current())return;
        try{
            importRevision=++revision;
            m.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*"),Main.OPEN_PROFILE);
        }catch(ActivityNotFoundException e){m.toast("未找到系统文件选择器");}
    }
    private void endpoints(){
        if(!current())return;
        int before=revision;
        m.async(()->new JSONObject().put("addresses",new JSONArray(Arrays.asList(hub.addresses()))),r->{
            if(!current()||revision!=before)return;
            JSONArray urls=r.getJSONArray("addresses");
            String[] labels=new String[urls.length()];
            for(int i=0;i<labels.length;i++)labels[i]=urls.getString(i);
            m.sessionDialog=new AlertDialog.Builder(m).setTitle("登录地址").setItems(labels,(d,i)->{
                if(current())m.setProfile(labels[i],hub.prefs.getString("certificate",""));
            }).setNegativeButton("取消",null).show();
        },e->m.pairMessage.setText(Hub.message(e)));
    }
    private String title(){
        if(mode==Mode.REGISTER)return replacing?"注册并切换":"注册并登录";
        return mode==Mode.LOGIN?(replacing?"登录并切换":"登录"):"确认配对";
    }
    static String registrationError(String name,String password,CharSequence confirmation){
        if(name.equals("admin"))return "admin 为保留名称，请换一个账号";
        if(!name.matches("[a-z][a-z0-9_]{2,23}"))
            return "账号需以小写字母开头，限 3–24 位小写字母、数字或下划线";
        int count=password.codePointCount(0,password.length());
        if(count<8||count>128||Character.isSpaceChar(password.codePointAt(0))||
                Character.isSpaceChar(password.codePointBefore(password.length()))||
                password.matches("(?s).*[\\x00-\\x1f\\x7f].*"))
            return "密码需为 8–128 个字符，首尾不能有空格";
        return password.contentEquals(confirmation)?"":"两次输入的密码不一致";
    }
    private void submit(){
        if(!current())return;
        String user=mode==Mode.REGISTER?username.getText().toString():username.getText().toString().trim();
        String target;
        try{target=Hub.enteredOrigin(address.getText().toString());}
        catch(Hub.Problem e){m.pairMessage.setText(e.getMessage());return;}
        if(mode==Mode.REGISTER){
            String error=registrationError(user,code.getText().toString(),confirm.getText());
            if(!error.isEmpty()){m.pairMessage.setText(error);return;}
            if(invite.length()>128){m.pairMessage.setText("邀请码过长，请核对后再试");return;}
        }
        if(mode==Mode.LOGIN&&(user.isEmpty()||code.length()==0)){m.pairMessage.setText("请输入账号和密码");return;}
        if(mode==Mode.PAIR&&code.length()!=8){m.pairMessage.setText("请输入完整的 8 位配对码");return;}
        String cert=m.importedCertificate;
        boolean keep=remember.isChecked();
        Runnable send=()->{
            if(!current())return;
            String secret=code.getText().toString(),invitation=invite==null?"":invite.getText().toString().trim();
            clearSecrets();
            run(()->(switch(mode){
                case REGISTER -> hub.prepareRegistration(target,user,secret,invitation,cert,previous);
                case LOGIN -> hub.prepareLogin(target,user,secret,cert,previous);
                case PAIR -> hub.preparePair(target,secret,cert,previous);
            }).put("remember",keep),options->chooseExpired(options,target,user,cert,keep));
        };
        if(!replacing)send.run();
        else m.sessionDialog=new AlertDialog.Builder(m).setTitle(mode==Mode.PAIR?"确认重新配对？":
                (mode==Mode.REGISTER?"注册并切换到 ":"切换到 ")+user+"？")
                .setMessage(target+"\n\n"+notice()).setNegativeButton("取消",null)
                .setPositiveButton("确认切换",(d,i)->send.run()).show();
    }
    private String notice(){
        return (hub.remember()&&!hub.account().isEmpty()?"当前账号将保留在本机，切回时无需密码。":"当前账号将从本机移除，旧授权需在管理页撤销。")+
                "切换后清除旧缓存和正文位置，桌面组件将显示新账号的内容。X 登录独立保留。";
    }
    private void chooseExpired(JSONArray options,String target,String user,String cert,boolean keep){
        if(!current()||mode!=Mode.LOGIN)return;
        int issuedAt=revision;
        String[] labels=new String[options.length()];
        java.text.DateFormat date=new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.CHINA);
        for(int i=0;i<options.length();i++){
            JSONObject item=options.optJSONObject(i);
            String name=item.optString("name").replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]"," ").trim();
            labels[i]=(name.isEmpty()?"未命名设备":name)+" · "+item.optString("id")+
                    "\n登录 "+date.format(new java.util.Date(item.optLong("created")*1000L))+
                    "\n过期 "+date.format(new java.util.Date(item.optLong("expires")*1000L));
        }
        m.sessionDialog=new AlertDialog.Builder(m).setTitle(user+" 的设备已满，选择一台回收")
                .setNegativeButton("取消",null).setItems(labels,(dialog,index)->{
            if(!current()||revision!=issuedAt)return;
            String ticket=options.optJSONObject(index).optString("ticket");
            EditText password=new EditText(m);
            password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
            password.setSingleLine();password.setSaveEnabled(false);password.setHint("再次输入账号密码");
            m.sessionDialog=new AlertDialog.Builder(m).setTitle("回收这台设备并登录？")
                    .setMessage(target+"\n"+user+"\n\n"+labels[index]+
                            "\n\n该设备的远程授权已过期。回收会同时撤销它的内网访问，其他设备不受影响。")
                    .setView(password).setNegativeButton("取消",null)
                    .setPositiveButton("确认回收并登录",(d,n)->{
                        if(!current()||revision!=issuedAt)return;
                        String secret=password.getText().toString();password.setText("");
                        if(secret.isEmpty()){m.pairMessage.setText("未输入密码，已取消回收");return;}
                        run(()->hub.reclaimLogin(target,user,secret,cert,previous,ticket).put("remember",keep));
                    }).setOnDismissListener(d->password.setText("")).show();
        }).show();
    }
    private void run(Main.Job job){run(job,null);}
    private void run(Main.Job job,java.util.function.Consumer<JSONArray> recovery){
        if(!current())return;
        busy=true;choices.setEnabled(false);connect.setEnabled(false);connect.setText("正在验证…");
        revision++;
        remember.setEnabled(false);username.setEnabled(false);code.setEnabled(false);
        if(confirm!=null){confirm.setEnabled(false);invite.setEnabled(false);}
        m.profileAction.setEnabled(false);address.setEnabled(false);m.pairMessage.setText("");
        m.async(job,m::activate,e->{
            busy=false;choices.setEnabled(true);choices.setVisibility(mode!=Mode.REGISTER&&hub.saved.any()?View.VISIBLE:View.GONE);
            connect.setEnabled(true);connect.setText(title());m.profileAction.setEnabled(true);
            remember.setEnabled(true);username.setEnabled(true);code.setEnabled(true);
            if(confirm!=null){confirm.setEnabled(true);invite.setEnabled(true);}
            address.setEnabled(true);m.pairMessage.setText(Hub.message(e));
            if(e instanceof Hub.SavedExpired expired&&mode==Mode.LOGIN){
                clearSecrets();
                m.sessionDialog=new AlertDialog.Builder(m).setTitle("需要重新登录")
                        .setMessage(expired.server+"\n账号  "+expired.user+"\n\n此设备的授权已失效。是否填入原站点和账号？")
                        .setNegativeButton("取消",null).setPositiveButton("填入账号",(d,i)->{
                            if(!current())return;
                            m.setProfile(expired.server,expired.certificate);
                            defaultAddress=false;
                            username.setText(expired.user);clearSecrets();code.requestFocus();
                            m.pairMessage.setText("请核对服务器并重新输入密码");
                        }).show();
            }else if(recovery!=null&&e instanceof PublicLogin.Full full)recovery.accept(full.choices);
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
                records[i]=rows.getJSONObject(i);
            }
            java.util.Arrays.sort(records,(a,b)->{
                int site=a.optString("server").compareToIgnoreCase(b.optString("server"));
                return site!=0?site:Long.compare(b.optLong("last"),a.optLong("last"));
            });
            for(int i=0;i<records.length;i++){
                JSONObject row=records[i];long last=row.optLong("last");
                labels[i]=row.optBoolean("invalid")?"本机授权无法读取":row.getString("server")+"\n"+row.getString("name")+
                        (last>0?"  ·  上次使用 "+Main.stamp(last):"  ·  切换时验证");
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
