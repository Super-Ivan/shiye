package cn.shiye.reader;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.PersistableBundle;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.*;
import android.view.WindowManager;
import android.widget.*;
import java.util.ArrayList;
import java.util.Locale;
import org.json.*;

/** 分享仅在同一个 Hub 内使用，分享码和预览不写入本地缓存。 */
final class SourceShare {
    private final Main m;
    private final String session;
    private final ArrayList<String> selectedLabels=new ArrayList<>();
    private boolean all;

    private SourceShare(Main main){
        m=main;
        session=m.hub.generation();
    }

    static void choose(Main m){new SourceShare(m).choose();}

    static void group(Main m,String label){
        SourceShare share=new SourceShare(m);
        share.selectedLabels.add(label);
        AlertDialog loading=share.show(new AlertDialog.Builder(m).setMessage("正在核对本组公开订阅…")
            .setNegativeButton("取消",null));
        JSONObject args=new JSONObject();
        m.async(()->m.hub.call("subscription-share","POST",args.put("action","inspect")
            .put("labels",new JSONArray(share.selectedLabels)),share.session),result->{
            if(!loading.isShowing())return;
            share.preview(result,args,true);
            loading.dismiss();
        },error->{
            if(!loading.isShowing())return;
            loading.dismiss();
            m.toast(Hub.message(error));
        });
    }

    static void receive(Main m){new SourceShare(m).enter();}

    private AlertDialog show(AlertDialog.Builder builder){
        AlertDialog dialog=builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d->{if(m.sessionDialog==dialog)m.sessionDialog=null;});
        m.sessionDialog=dialog;
        dialog.show();
        return dialog;
    }

    private void send(AlertDialog dialog,String action,JSONObject args,Main.Done done){
        if(!session.equals(m.hub.generation())){dialog.dismiss();return;}
        dialog.setCancelable(false);
        for(int id:new int[]{-1,-2,-3})dialog.getButton(id).setEnabled(false);
        m.async(()->{
            if("create".equals(action))args.put("short_code",true);
            JSONObject result=m.hub.call("subscription-share","POST",args.put("action",action),session);
            if("import".equals(action))Shelf.changed(m.hub,session,"sources",args);
            return result;
        },result->{
            dialog.dismiss();
            done.accept(result);
        },error->{
            dialog.setCancelable(true);
            for(int id:new int[]{-1,-2,-3})dialog.getButton(id).setEnabled(true);
            String message=Hub.message(error);
            if(error instanceof Hub.Problem p)message=switch(p.status){
                case 503 -> "暂时无法核对分享，请稍后重试";
                case 410 -> "分享码无效、已过期或已撤销，请核对是否在同一台 Hub";
                case 412 -> "订阅列表已变化，请返回重新预览";
                case 404 -> "当前 Hub 暂不支持分享订阅";
                case 429 -> "操作过于频繁或账号配额不足，请稍后重试或检查用量";
                default -> message;
            };
            m.toast(message);
        });
    }

    private void choose(){
        ArrayList<String> labels=new ArrayList<>(m.sourceLabels);
        labels.add(0,"");
        ArrayList<String> options=new ArrayList<>();
        options.add("全部公开订阅");
        options.add("未分类");
        for(String label:m.sourceLabels)options.add("分组 · "+label);
        String[] choices=options.toArray(new String[0]);
        boolean[] checked=new boolean[choices.length];
        checked[0]=all;
        for(int i=1;i<checked.length;i++)checked[i]=selectedLabels.contains(labels.get(i-1));
        AlertDialog dialog=show(new AlertDialog.Builder(m).setTitle("分享全部或选择分组")
            .setMultiChoiceItems(choices,checked,(d,i,value)->{
                checked[i]=value;
                if(value)for(int j=0;j<checked.length;j++){
                    if(j!=i&&(i==0||j==0)){
                        checked[j]=false;
                        ((AlertDialog)d).getListView().setItemChecked(j,false);
                    }
                }
            })
            .setNegativeButton("取消",null).setPositiveButton("预览",null)
            .setNeutralButton("撤销旧码",null));
        dialog.getButton(-1).setOnClickListener(v->{
            selectedLabels.clear();all=checked[0];
            for(int i=1;i<checked.length;i++)if(checked[i])selectedLabels.add(labels.get(i-1));
            if(!all&&selectedLabels.isEmpty()){m.toast("请选择分享范围");return;}
            JSONObject args=new JSONObject();
            try{if(!all)args.put("labels",new JSONArray(selectedLabels));}
            catch(JSONException e){return;}
            send(dialog,"inspect",args,result->preview(result,args,true));
        });
        dialog.getButton(-3).setOnClickListener(v->revoke(dialog));
    }

    private void revoke(AlertDialog dialog){
        send(dialog,"revoke",new JSONObject(),r->m.toast("已撤销当前账号的分享码"));
    }

    private void enter(){
        LinearLayout form=m.box(false);m.pad(form,22,12);
        form.addView(m.text("仅支持同一台 Hub。8 位码不分大小写，也可粘贴旧版 32 位码。预览后再确认导入。",14,Main.MUTED,false));
        EditText input=m.edit("输入或粘贴分享码");
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        form.addView(input);
        AlertDialog dialog=show(new AlertDialog.Builder(m).setTitle("用分享码导入").setView(form)
            .setNegativeButton("取消",null).setPositiveButton("预览",null));
        dialog.getButton(-1).setOnClickListener(v->{
            String code=input.getText().toString().replaceAll("^[\\s\\p{Z}]+|[\\s\\p{Z}]+$","");
            if(!code.matches("[A-Za-z0-9_-]{32}")){
                code=code.replaceAll("[\\s\\p{Z}_‐‑–—－-]","");
                if(!code.matches("(?i)[ABCDEFGHJKMNPQRSTUVWXYZ2-9]{8}")){
                    input.setError("请输入 8 位分享码，或粘贴完整的旧版 32 位码");return;
                }
                code=code.toUpperCase(Locale.ROOT);
            }
            JSONObject args=new JSONObject();
            try{args.put("code",code);}catch(JSONException e){return;}
            send(dialog,"preview",args,result->preview(result,args,false));
        });
    }

    private void preview(JSONObject result,JSONObject args,boolean sending) throws JSONException {
        JSONArray links=result.getJSONArray("links");
        int count=links.length();
        String note=sending?"仅分享下列公开地址，不含分组、别名和阅读记录。请逐项核对，确认没有私人地址。已跳过 "
            +result.getInt("skipped")+" 条不支持的订阅。生成新码后旧码失效。"
            :"已跳过 "+result.getInt("duplicates")+" 条已有或曾删除的订阅。请确认信任这些地址。导入后放入未分类，等待后台验证。";
        StringBuilder text=new StringBuilder(note);
        for(int i=0;i<count;i++)text.append("\n\n").append(links.getString(i));
        AlertDialog.Builder builder=new AlertDialog.Builder(m).setMessage(text)
            .setTitle((sending?"即将分享 ":"可导入 ")+count+" 条订阅").setNegativeButton("返回",null);
        if(count>0)builder.setPositiveButton(sending?"生成分享码":"确认导入",null);
        AlertDialog dialog=show(builder);
        dialog.getButton(-2).setOnClickListener(v->{dialog.dismiss();if(sending)choose();else enter();});
        args.put("revision",result.getString("revision"));
        if(count>0)dialog.getButton(-1).setOnClickListener(v->send(dialog,sending?"create":"import",args,r->{
            if(sending)display(r.getString("code"));
            else m.afterShareImport(r);
        }));
    }

    private void display(String code){
        SpannableString message=new SpannableString(code+"\n\n"+(code.length()==8?"不分大小写，请用新版拾页接收。":"")
                +"同一台 Hub 上 30 分钟内有效，重启后失效。撤销不会移除他人已导入的订阅。");
        if(code.length()==8){
            for(Object style:new Object[]{new TypefaceSpan("monospace"),new RelativeSizeSpan(1.5f),
                    new ForegroundColorSpan(Main.GREEN),new StyleSpan(android.graphics.Typeface.BOLD)})
                message.setSpan(style,0,8,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        AlertDialog dialog=show(new AlertDialog.Builder(m).setTitle("分享码已生成")
            .setMessage(message)
            .setNegativeButton("关闭",null).setNeutralButton("撤销",null).setPositiveButton("复制分享码",null));
        dialog.getButton(-3).setOnClickListener(v->revoke(dialog));
        dialog.getButton(-1).setOnClickListener(v->{
            try{
                ClipData clip=ClipData.newPlainText("拾页分享码",code);
                PersistableBundle extra=new PersistableBundle();
                extra.putBoolean("android.content.extra.IS_SENSITIVE",true);
                clip.getDescription().setExtras(extra);
                m.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
                m.toast("已复制分享码");
            }catch(RuntimeException denied){m.toast("无法访问剪贴板");}
        });
    }
}
