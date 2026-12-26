package cn.shiye.reader;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

/** 只有在预览页按下确认后才把选中的地址交给 Hub。 */
public final class FeedImport extends ReaderActivity {
    static final String OPEN_FILE="openFile";
    static final int PICK=117;
    String session,text="",override="";
    RssBatch batch;
    final List<String> labels=new ArrayList<>();
    final List<CheckBox> checks=new ArrayList<>();
    int chosen;
    TextView confirm,selectAll;
    TextView progress;
    AutoCompleteTextView group;
    volatile boolean stop;
    boolean importing,previewing,busy;
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(!bindSession(state))return;
        session=hub.generation();
        if(session.isEmpty()){finish();return;}
        input();
        if(state==null&&getIntent().getBooleanExtra(OPEN_FILE,false))pickFile();
    }
    @Override protected void onDestroy(){stop=true;super.onDestroy();}
    @Override public void onBackPressed(){
        if(importing){cancelBatch();return;}
        if(previewing){override=group.getText().toString();input();}
        else finish();
    }
    void cancelBatch(){
        stop=true;
        toast("当前一条处理完后停止");
    }
    LinearLayout page(String title){
        progress=null;
        screen=box(false);screen.setBackgroundColor(PAPER);
        setContentView(screen);header(title,true);line(screen);
        ScrollView scroll=new ScrollView(this);
        LinearLayout body=box(false);pad(body,18,14);scroll.addView(body);add(screen,scroll,MATCH,0,1);
        return body;
    }
    void footer(TextView button){
        LinearLayout bar=box(false);pad(bar,16,10);bar.addView(button);line(screen);screen.addView(bar);
    }
    void pickFile(){
        if(busy)return;
        try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),PICK);}
        catch(android.content.ActivityNotFoundException e){toast("找不到文件选择器，请直接粘贴");}
    }
    void input(){
        previewing=false;
        LinearLayout body=page("批量导入 RSS");
        body.addView(text("粘贴订阅地址",18,INK,true));gap(body,6);
        body.addView(text("每行一条公开 HTTPS 地址，可在地址前加名称和空格。也可以直接粘贴 OPML。",14,MUTED,false));
        gap(body,12);
        EditText field=new EditText(this);
        field.setTextColor(INK);field.setHintTextColor(MUTED);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setGravity(Gravity.TOP|Gravity.START);field.setTextSize(15);
        field.setHint("https://example.org/feed.xml\n科技周刊 https://example.org/rss");
        field.setBackground(round(0xffedf2ef,12));pad(field,12,12);
        field.setText(text);field.setMinLines(6);field.setMaxLines(12);
        body.addView(field);gap(body,12);
        body.addView(text("先预览，再勾选导入。请勿粘贴带私密令牌或登录信息的地址。",13,MUTED,false));
        gap(body,20);line(body);gap(body,14);
        TextView pick=action("选择 OPML 或 TXT 文件",this::pickFile);
        pick.setBackground(round(MINT,12));body.addView(pick);gap(body,8);
        body.addView(text("仅在本机解析 UTF-8 文件，最多 1 MB。保留最内层文件夹作为分组。",13,MUTED,false));
        footer(primary("预览订阅",()->{
            if(busy)return;
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(field.getWindowToken(),0);
            text=field.getText().toString();
            preview(null);
        }));
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=PICK||result!=RESULT_OK||data==null||data.getData()==null||busy)return;
        Uri file=data.getData();
        if(!"content".equals(file.getScheme())){toast("请选择本机文件");return;}
        preview(file);
    }
    void preview(Uri file){preview(file,false);}
    void preview(Uri file,boolean retry){
        busy=true;
        if(progress!=null)screen.removeView(progress);
        progress=text("正在核对已有订阅…",14,GREEN,true);progress.setGravity(Gravity.CENTER);pad(progress,4,10);
        screen.addView(progress,1);
        hub.execute(()->{
            try{
                String raw=text;
                if(file!=null)try(InputStream in=getContentResolver().openInputStream(file)){
                    raw=RssBatch.read(in);
                }
                if(!session.equals(hub.generation()))throw new IOException();
                JSONObject catalog=hub.get("sources");
                if(Hub.remoteResult(catalog)&&!catalog.optBoolean("manage"))
                    throw new Hub.Problem(403,"此设备仅可阅读，请使用完整账号登录后导入订阅");
                JSONArray sources=catalog.getJSONArray("sources");
                RssBatch list=retry?batch.retry(sources):RssBatch.parse(raw,sources);
                String original=raw;
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    busy=false;
                    if(!session.equals(hub.generation())){finish();return;}
                    text=original;batch=list;
                    labels.clear();
                    JSONArray groups=catalog.optJSONArray("groups");
                    if(groups!=null)for(int i=0;i<groups.length();i++)labels.add(groups.optString(i));
                    review();
                });
            }catch(Exception ex){
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    busy=false;progress.setTextColor(RED);
                    progress.setText(ex instanceof IllegalArgumentException?ex.getMessage():
                        ex instanceof Hub.Problem?Hub.message(ex):"无法读取，请检查网络、文件权限和 UTF-8 编码");
                });
            }
        });
    }
    void review(){
        previewing=true;checks.clear();chosen=0;
        LinearLayout body=page("预览订阅");
        body.addView(text("可添加 "+batch.eligible+" 条  ·  跳过 "+(batch.rows.size()-batch.eligible)+" 条",18,INK,true));
        gap(body,6);
        body.addView(text("Hub 还可添加 "+batch.capacity+" 个来源。重复、停用和归档的来源保持原状。",13,MUTED,false));
        gap(body,12);
        group=SourceEditor.categories(this,override,labels);
        group.setHint("统一分组（留空沿用原分组）");
        body.addView(group);
        Map<TextView,String> destinations=new LinkedHashMap<>();
        selectAll=action("全选",()->{
            boolean enable=chosen<Math.min(batch.capacity,batch.eligible);
            for(CheckBox b:checks)b.setChecked(false);
            if(enable)for(CheckBox b:checks){if(chosen>=batch.capacity)break;b.setChecked(true);}
        });
        body.addView(selectAll);
        confirm=primary("",this::submit);footer(confirm);
        for(RssBatch.Entry row:batch.rows){
            line(body);
            LinearLayout item=box(true);pad(item,0,10);
            LinearLayout desc=box(false);
            desc.addView(text(row.name,16,row.skip.isEmpty()?INK:MUTED,true));gap(desc,4);
            String note=row.skip.isEmpty()?(row.folder.isEmpty()?"未分组":row.folder):row.skip;
            TextView destination=text(note,13,row.skip.isEmpty()?GREEN:MUTED,false);
            desc.addView(destination);
            if(row.skip.isEmpty())destinations.put(destination,note);
            if(!row.url.isEmpty()){
                String address=row.url.split("\\?",2)[0]+(row.url.contains("?")?"?…":"");
                desc.addView(text(address,12,MUTED,false));
            }
            fill(item,desc);
            if(row.skip.isEmpty()){
                CheckBox b=new CheckBox(this);checks.add(b);
                b.setContentDescription("导入 "+row.name);b.setChecked(row.checked);if(row.checked)chosen++;
                b.setOnCheckedChangeListener((v,yes)->{
                    if(yes&&chosen>=batch.capacity){
                        b.setChecked(false);toast("已达 Hub 的 100 个来源上限");return;
                    }
                    row.checked=yes;chosen+=yes?1:-1;counts();
                });
                add(item,b,dp(48),dp(48),0);
                item.setOnClickListener(v->b.toggle());
            }
            body.addView(item);
        }
        group.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable value){
                String label=value.toString().trim();
                destinations.forEach((v,original)->v.setText(label.isEmpty()?original:label));
            }
        });
        if(!override.isEmpty())group.setText(override,false);
        counts();
    }
    void counts(){
        boolean any=chosen>0;
        confirm.setText(any?"确认导入 "+chosen+" 条":"返回修改");
        selectAll.setText(chosen==Math.min(batch.capacity,batch.eligible)?"取消全选":"全选");
        selectAll.setVisibility(batch.eligible==0||batch.capacity==0?View.GONE:View.VISIBLE);
    }
    void submit(){
        if(chosen==0){onBackPressed();return;}
        override=group.getText().toString().trim();
        if(override.codePointCount(0,override.length())>30){group.setError("分组名最多 30 字");return;}
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(group.getWindowToken(),0);
        previewing=false;importing=true;stop=false;
        LinearLayout body=page("正在导入");
        TextView info=text("准备验证订阅…",17,INK,true);body.addView(info);gap(body,16);
        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(chosen);body.addView(bar);gap(body,16);
        body.addView(text("Hub 正在逐条读取。停止后保留已经添加的来源。",14,MUTED,false));
        footer(action("停止后续导入",this::cancelBatch));
        setResult(RESULT_OK);
        hub.execute(()->{
            int index=0;
            try{
                for(RssBatch.Entry row:batch.rows){
                    if(!row.checked)continue;
                    if(stop||!session.equals(hub.generation()))break;
                    int n=++index;
                    runOnUiThread(()->{bar.setProgress(n-1);info.setText(n+" / "+chosen+"   "+row.name);});
                    try{
                        hub.importRss(session,new JSONObject().put("kind","rss").put("url",row.url)
                            .put("name",row.name).put("label",override.isEmpty()?row.folder:override));
                        row.result="已添加";
                    }catch(Hub.Problem error){
                        row.result=Hub.message(error);
                        if(error.status==401||error.status==429||error.status>=500)break;
                    }catch(Exception error){row.result="连接中断，请重新预览核对";break;}
                }
            }finally{
                Shelf.changed(hub,session,"sources",new JSONObject());
                runOnUiThread(()->{if(!isDestroyed()&&!isFinishing())summary();});
            }
        });
    }
    void summary(){
        importing=false;
        if(!session.equals(hub.generation())){finish();return;}
        int added=0,failed=0,skipped=0;
        for(RssBatch.Entry row:batch.rows){
            if(!row.checked||row.result.isEmpty())skipped++;
            else if("已添加".equals(row.result))added++;
            else failed++;
        }
        LinearLayout body=page("导入结果");
        body.addView(text("已添加 "+added+" 条",22,GREEN,true));gap(body,8);
        body.addView(text("失败 "+failed+" 条  ·  跳过 "+skipped+" 条",15,MUTED,false));
        boolean pending=false;
        for(RssBatch.Entry row:batch.rows)if(row.checked&&!"已添加".equals(row.result)){
            pending=true;
            gap(body,14);body.addView(text(row.name,16,INK,true));
            body.addView(text(row.result.isEmpty()?"未执行":row.result,14,RED,false));
        }
        if(pending){
            gap(body,18);
            body.addView(action("重新核对未完成项",()->{
                if(!busy)preview(null,true);
            }));
        }
        footer(primary("完成",this::finish));
    }
}
