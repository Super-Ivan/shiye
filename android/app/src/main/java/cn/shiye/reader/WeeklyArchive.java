package cn.shiye.reader;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

public final class WeeklyArchive extends ReaderActivity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<Integer> visible=new ArrayList<>();
    private final Map<Integer,String> titles=new LinkedHashMap<>();
    private EditText search;
    private BaseAdapter rows;
    private TextView status,typography;
    private int issue;

    static void open(Activity owner){
        owner.startActivity(new Intent(owner,WeeklyArchive.class));
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(!bindSession(state))return;
        issue=getIntent().getIntExtra("issue",0);
        if(issue<0||issue>99999){finish();return;}
        screen=box(false);screen.setBackgroundColor(PAPER);setContentView(screen);
        LinearLayout bar=header(issue==0?"往期周刊":"第 "+issue+" 期",true);
        if(issue>0){
            typography=action("Aa",()->{});
            typography.setEnabled(false);typography.setContentDescription("阅读排版");
            bar.addView(typography);
        }
        bar.addView(action(issue==0?"作者目录 ↗":"原版 ↗",()->Original.open(this,
                WeeklyIndex.SITE+(issue==0?"":"/blob/master/"+WeeklyIndex.file(issue)))));
        line(screen);
        if(issue==0){
            search=new EditText(this);
            search.setHint("搜索期号或标题");search.setSingleLine();search.setTextSize(16);
            pad(search,18,14);screen.addView(search);
        }
        status=text("",13,MUTED,false);pad(status,18,10);screen.addView(status);
        if(issue==0)setupList();
        load();
    }

    private void setupList(){
        ListView list=new ListView(this);list.setDivider(null);
        rows=new BaseAdapter(){
            public int getCount(){return visible.size();}
            public Integer getItem(int i){return visible.get(i);}
            public long getItemId(int i){return getItem(i);}
            public View getView(int pos,View reused,ViewGroup parent){
                int id=getItem(pos);
                LinearLayout row=box(false);pad(row,18,0);
                gap(row,14);row.addView(text("第 "+id+" 期",13,GREEN,true));gap(row,5);
                row.addView(text(titles.get(id),17,INK,true));gap(row,14);line(row);
                return row;
            }
        };
        list.setAdapter(rows);add(screen,list,MATCH,0,1);
        list.setOnItemClickListener((parent,v,pos,id)->
                startActivity(new Intent(this,WeeklyArchive.class).putExtra("issue",(int)id)));
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable s){filter();list.setSelection(0);}
        });
    }

    private void filter(){
        if(titles.isEmpty())return;
        String q=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        visible.clear();
        for(Map.Entry<Integer,String> e:titles.entrySet())
            if(("第 "+e.getKey()+" 期 "+e.getValue()).toLowerCase(Locale.ROOT).contains(q))visible.add(e.getKey());
        rows.notifyDataSetChanged();
        status.setText((visible.isEmpty()?"没有匹配的期刊":visible.size()+" 期")+"  ·  作者公开目录，按需阅读，不同步收藏和已读");
    }

    private void load(){
        status.setText("正在从作者的 GitHub 仓库读取…");status.setOnClickListener(null);
        worker.execute(()->{
            try{
                String data=WeeklyIndex.download(issue);
                Map<Integer,String> index=issue==0?WeeklyIndex.parse(data):null;
                if(index!=null&&index.isEmpty())throw new java.io.IOException();
                JSONObject article=issue==0?null:article(issue,data);
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    if(issue==0){titles.putAll(index);filter();return;}
                    status.setVisibility(View.GONE);
                    render(this,article,typography);
                });
            }catch(Exception ex){
                runOnUiThread(()->{
                    if(isDestroyed()||isFinishing())return;
                    status.setText("读取失败，点此重试，或从右上角打开作者页面");
                    status.setOnClickListener(v->load());
                });
            }
        });
    }
    static JSONObject article(int issue,String markdown) throws JSONException{
        return article(markdown,WeeklyIndex.issueUrl(issue),"第 "+issue+" 期");
    }
    static JSONObject article(String markdown,String base,String title) throws JSONException{
        WeeklyIndex.Page page=WeeklyIndex.parseArticle(markdown,base,title);
        JSONObject data=new JSONObject().put("title",page.title).put("body",page.text.toString());
        if(!page.parts.isEmpty()){
            JSONArray parts=new JSONArray();
            for(Map<String,Object> part:page.parts)parts.put(new JSONObject(part));
            data.put("layout",new JSONObject().put("parts",parts));
        }
        return data;
    }
    static void render(ReaderActivity owner,JSONObject data,TextView typography){
        ScrollView scroll=new ScrollView(owner);
        LinearLayout content=owner.box(false);owner.pad(content,22,18);scroll.addView(content);
        TextView title=owner.text(data.optString("title"),26,INK,true);
        title.setTextIsSelectable(true);content.addView(title);owner.gap(content,20);
        String raw=data.optString("body");
        if(raw.trim().isEmpty())raw="本期暂无文字，可打开原版阅读。";
        RichArticle article=new RichArticle(owner,data,scroll,raw,true);
        content.addView(article);
        owner.add(owner.screen,scroll,MATCH,0,1);
        scroll.setOnScrollChangeListener((View v,int x,int y,int oldX,int oldY)->article.visibleImages());
        article.render();
        typography.setEnabled(true);
        typography.setOnClickListener(v->ReadingStyle.panel(owner,article,scroll));
    }
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
}
