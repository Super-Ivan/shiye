package cn.shiye.reader;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;
import java.io.*;
import java.text.*;
import java.util.*;

import static cn.shiye.reader.ReaderActivity.*;

/** 当前阅读账号的数据。只写入用户在系统文件选择器新建的 ZIP。 */
final class PersonalPage extends AccountPage {
    private static final int CREATE_ZIP=175;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private char[] pending;
    private String fileName;
    private String username;
    private TextView export,close;

    static void show(Main m){
        PersonalPage page=new PersonalPage(m);
        m.personalPage=page;page.load();
    }
    private PersonalPage(Main m){super(m,"personal","个人数据与配额");}

    private void load(){
        busy=true;body.removeAllViews();body.addView(notice);
        message("正在读取…",false);
        m.async(()->request("profile",null),data->{
            username=data.getString("username");
            if(!username.equals(hub.account()))throw new Hub.Problem(403,"账号已更换，请重新进入");
            boolean primary=data.getBoolean("primary");
            body.removeAllViews();
            LinearLayout info=card(username);
            JSONObject usage=data.optJSONObject("usage");
            JSONObject quota=data.optJSONObject("quota");
            if(quota!=null)limits(info,quota);
            else if(usage!=null)details(info,usage.optInt("sources")+" 个来源  ·  "+usage.optInt("items")+" 篇文章");
            body.addView(notice);message("",false);
            LinearLayout panel=card("数据备份");
            details(panel,"导出订阅、分组、文章、已读和收藏。文件可能含私人内容，请保存在安全位置。超过 48 MiB 请用 Hub 网页导出。");
            m.gap(panel,14);
            export=m.primary("导出我的数据",()->confirm(false));panel.addView(export);
            if(!primary){
                m.gap(body,12);close=m.action("注销账号",()->confirm(true));
                close.setTextColor(RED);body.addView(close);
            }
            busy=false;
        },e->unavailable(e,this::load));
    }
    private void limits(LinearLayout info,JSONObject quota) throws Exception {
        JSONObject used=quota.getJSONObject("used"),limits=quota.getJSONObject("limits");
        m.gap(info,4);
        meter(info,"启用订阅",used.getInt("sources"),limits.getInt("sources"));
        meter(info,"入库文章",used.getInt("items"),limits.getInt("items"));
        meter(info,"数据库 (MiB)",used.getInt("mib"),limits.getInt("mib"));
        meter(info,"近一小时抓取",used.getInt("fetches"),limits.getInt("fetches"));
        if(quota.has("source_cap"))meter(info,"来源总数",quota.optInt("total_sources"),quota.getInt("source_cap"));
        details(info,"归档可释放启用名额。原来源和文章仍会保留并占用空间。");
        if(used.getInt("fetches")>=limits.getInt("fetches")){
            long time=quota.optLong("reset_at")*1000L;
            details(info,time>System.currentTimeMillis()?"抓取名额约从 "+
                    new SimpleDateFormat("HH:mm",Locale.getDefault()).format(new Date(time))+" 开始恢复。":"请稍后再刷新。");
        }
        if(used.getInt("items")>=limits.getInt("items")||used.getInt("mib")>=limits.getInt("mib"))
            details(info,"存量已达上限，仍可阅读和导出。请联系管理员调整配额。");
    }
    private void meter(LinearLayout panel,String name,int value,int max){
        m.gap(panel,12);
        LinearLayout label=m.box(true);panel.addView(label);
        m.fill(label,m.text(name,14,INK,false));
        label.addView(m.text(NumberFormat.getIntegerInstance().format(value)+" / "+
                NumberFormat.getIntegerInstance().format(max),14,value>=max?RED:GREEN,true));
        ProgressBar meter=new ProgressBar(m,null,android.R.attr.progressBarStyleHorizontal);
        meter.setMax(max);meter.setProgress(value);
        meter.setProgressTintList(android.content.res.ColorStateList.valueOf(value>=max?RED:GREEN));
        m.add(panel,meter,MATCH,m.dp(8),0);
    }
    private void confirm(boolean closing){
        if(!active()||busy)return;
        LinearLayout form=m.box(false);
        form.addView(m.text(closing?"注销后立即退出所有设备，撤销投递权限。7 天内可联系管理员恢复，之后清除在线内容。历史备份另行轮换。请先导出数据。":
                "验证 "+username+" 的密码后导出 ZIP。请勿把文件发送到公共位置。",15,INK,false));
        m.gap(form,10);
        EditText name=closing?input(form,"输入账号 "+username+" 确认注销"):null;
        EditText secret=password(form);
        AlertDialog d=dialog(closing?"注销 "+username+"？":"导出我的数据",form,
                closing?"确认注销":"选择保存位置",closing,()->secret.setText(""));
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!active()||busy)return;
            if(name!=null&&!username.contentEquals(name.getText())){name.setError("请输入当前账号");return;}
            if(secret.length()==0){secret.setError("请输入当前密码");return;}
            String value=secret.getText().toString();secret.setText("");d.dismiss();
            if(closing)cancelAccount(value);else chooseFile(value);
        });
    }
    private void state(boolean running,String msg,boolean error){
        busy=running;export.setEnabled(!running);
        if(close!=null)close.setEnabled(!running);
        message(msg,error);
        if(!msg.isEmpty())notice.requestRectangleOnScreen(new android.graphics.Rect(0,0,notice.getWidth(),notice.getHeight()));
    }
    private void cancelAccount(String password){
        state(true,"正在确认注销…",false);
        m.async(()->request("profile/close",new JSONObject().put("username",username).put("password",password)),reply->{
            if(!reply.optBoolean("ok"))throw new Hub.Problem(0,"未确认注销，请重新登录后核对");
            m.forget();m.toast("已申请注销，7 天内可联系管理员恢复");
        },e->state(false,Hub.message(e),true));
    }
    private void chooseFile(String secret){
        fileName="Shiye-"+new SimpleDateFormat("yyyyMMdd",Locale.ROOT).format(new Date())+"-"+
                UUID.randomUUID().toString().substring(0,8)+".zip";
        state(true,"请选择安全的保存位置",false);
        pending=secret.toCharArray();
        ui.postDelayed(this::dispose,120000L);
        try{
            m.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_TITLE,fileName),CREATE_ZIP);
        }catch(RuntimeException unavailable){
            dispose();state(false,"无法打开系统文件选择器",true);
        }
    }
    void dispose(){
        ui.removeCallbacksAndMessages(null);
        if(pending!=null){Arrays.fill(pending,'\0');pending=null;}
    }
    boolean result(int request,int result,Intent data){
        if(request!=CREATE_ZIP)return false;
        if(!active()||fileName==null||!busy){dispose();return true;}
        Uri uri=data==null?null:data.getData();
        if(result!=Activity.RESULT_OK||uri==null){
            dispose();state(false,"已取消保存",false);return true;
        }
        String password=pending==null?null:new String(pending);
        dispose();
        state(true,"正在导出，请保留此页面…",false);
        String name=fileName;fileName=null;
        m.async(()->{
            write(uri,name,password);
            return new JSONObject();
        },ok->state(false,"ZIP 已保存到所选位置",false),
        e->state(false,Hub.message(e),true));
        return true;
    }

    private void write(Uri uri,String name,String password) throws Exception {
        ContentResolver resolver=m.getContentResolver();
        boolean ours=false;
        try{
            if(!"content".equals(uri.getScheme())||!DocumentsContract.isDocumentUri(m,uri))
                throw new IOException();
            // 仅当选择器返回了这次生成的唯一文件名且文件原本为空，失败后才可自动删除。
            boolean generated;
            try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
                generated=c!=null&&c.moveToFirst()&&name.equals(c.getString(0));
            }
            try(ParcelFileDescriptor fd=resolver.openFileDescriptor(uri,"rw")){
                if(fd==null||fd.getStatSize()!=0){
                    throw new Hub.Problem(0,"请选择本机新建的空文件，已有文件不会覆盖");
                }
                ours=generated;
                if(password==null)throw new Hub.Problem(0,"保存超时，请重新导出");
                try(OutputStream stream=new ParcelFileDescriptor.AutoCloseOutputStream(fd)){
                    hub.exportData(session,password,stream);
                    stream.flush();
                }
            }
        }catch(Exception e){
            boolean deleted=false;
            if(ours)try{deleted=DocumentsContract.deleteDocument(resolver,uri);}catch(Exception ignored){}
            String reason=e instanceof Hub.Problem?Hub.message(e):"导出未完成，请检查网络和存储权限";
            throw new Hub.Problem(0,reason+(deleted?"":"。如有残留文件请删除"));
        }
    }
}
