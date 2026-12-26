// node tests/source_health_ui.cjs，使用本机 Playwright Chromium，所有请求均由合成响应接管。
const {chromium}=require("playwright");
const assert=require("node:assert/strict");
const path=require("node:path");

async function check(browser,width,root,admin,filters=false){
  const page=await browser.newPage({viewport:{width,height:850},serviceWorkers:"block"});
  page.setDefaultTimeout(4000);
  const errors=[],requests=[],writes=[];
  const sources=[
    {kind:"bili_dynamic",name:"旧动态",id:1,count:3,enabled:false},
    {kind:"x",name:"示例",value:"example",id:2,count:1,enabled:true,label:"分组",version:5,
      ...(filters?{include_replies:true,include_reposts:false,x_partial:width===320}:{})}
  ];
  page.on("pageerror",e=>errors.push(e.message));
  const now=1800000000;
  const snapshot={now,rsshub:{healthy:true,memory_mb:72,limit_mb:256},platforms:[
    {label:"微博",failures:3,error:"<b>上游暂不可用</b>",auth:"请检查授权",last_success:now-300,avg_ms:426,next_retry:now+60},
    {label:"YouTube",failures:0,error:"",auth:"",last_success:now,avg_ms:280,next_retry:0},
    {label:"Telegram",failures:0,error:"",auth:"",last_success:0,avg_ms:0,next_retry:0},
    {kind:"x",label:"X",provider:root==="/"?"RSSHub":"FxEmbed",failures:0,error:"",auth:"公开访问",last_success:now,avg_ms:100,next_retry:0}
  ]};
  if(filters)snapshot.service={
    index:{failed_accounts:0,conflicts:0,hits:8,misses:2},samples:10,p95_ms:33,limited:0,failures:0,
    sqlite:"3.55.0",free_percent:52,last_bundle:now-10,threads:9,rss_mib:62,uptime_seconds:3710,
    queue:{running:2,limit:3,queued:4,accounts:3,hot_queued:1,oldest_wait_seconds:122},
    maintenance:{cycles:100,last_finished:now-15,duration_ms:26,errors:1,consecutive_failures:3}
  };
  let release;
  await page.route("**/*",async route=>{
    const req=route.request(),url=new URL(req.url());
    if(url.origin!=="https://hub.invalid"||!url.pathname.startsWith(root))return route.abort();
    const file=url.pathname.slice(root.length)||"index.html";
    if(["index.html","app.js","users.js","app.css"].includes(file))
      return route.fulfill({path:path.join(__dirname,"../server/web",file)});
    if(file==="admin/remember")return route.fulfill({json:{
      account:admin?"admin":"reader",owner:admin,session:"fixture",ttl:3600,split_admin:true,accounts_enabled:false
    }});
    if(file==="admin/source-health"){
      requests.push([req.method(),req.headers()["x-shiye-console"]]);
      const x=snapshot.platforms[3];
      if(requests.length===2)Object.assign(x,{path:root==="/"?"guest":"standard",partial:true,api_cooldown_until:now+300});
      if(requests.length===3)Object.assign(x,{provider:"FxEmbed",path:"with_replies",partial:false,api_cooldown_until:now});
      if(requests.length===4)return route.fulfill({json:{now,rsshub:{healthy:false,memory_mb:null,limit_mb:null},platforms:[]}});
      if(requests.length===5)return route.fulfill({status:404,json:{}});
      if(requests.length===6)await new Promise(resolve=>release=resolve);
      return route.fulfill({json:snapshot});
    }
    if(file==="api/v1/sources")return route.fulfill({json:{sources,...(filters?{supports_x_filters:true}:{})}});
    if(file.startsWith("admin/sources")&&req.method()==="POST"){
      const body=req.postDataJSON();
      writes.push([file,body]);
      if(file==="admin/sources/2/edit")Object.assign(sources[1],body);
      return route.fulfill({json:{id:3}});
    }
    return route.fulfill({json:{items:[]}});
  });
  await page.goto("https://hub.invalid"+root);
  await page.locator("#desk").waitFor();
  assert.equal(await page.locator("#sourceHealth").isVisible(),admin);
  assert.equal(requests.length,0);
  if(admin){
    await page.click("#sourceHealth summary");
    await page.getByText("连续失败 3 次").waitFor();
    const rows=page.locator("#healthRows");
    if(filters){
      assert.match(await rows.textContent(),/抓取中 2\/3.*排队 4.*最长已等待 122 秒/);
      assert.match(await rows.textContent(),/连续 3 轮维护异常/);
    }
    assert.deepEqual(requests,[["GET",root==="/" ? undefined : "1"]]);
    for(const text of ["72 MB","256 MB","<b>上游暂不可用</b>","请检查授权","426 ms","最近抓取成功","尚未抓取",
      "获取渠道 · "+snapshot.platforms[3].provider,"公开访问"])
      assert.ok((await rows.textContent()).includes(text),text);
    assert.equal(await rows.locator("b").count(),0);
    assert.doesNotMatch(await rows.textContent(),/部分结果|冷却至|with_replies|standard|guest/);
    await page.click("#refreshHealth");
    await rows.getByText(/部分结果/).first().waitFor();
    assert.match(await rows.textContent(),root==="/"?/RSSHub.*guest/:/FxEmbed.*standard/);
    assert.match(await rows.textContent(),/限流冷却至 .+\d+:\d+/);
    assert.ok(await page.locator("#sourceHealth").evaluate(el=>el.scrollWidth<=el.clientWidth));
    await page.click("#refreshHealth");
    await rows.getByText(/with_replies/).waitFor();
    assert.doesNotMatch(await rows.textContent(),/部分结果|冷却至|standard|guest/);
    await page.click("#refreshHealth");
    await page.getByText("暂无平台抓取记录。").waitFor();
    assert.match(await rows.textContent(),/不可用.*未知/);
    await page.click("#refreshHealth");
    await page.getByText(/当前 Hub 未提供/).waitFor();
    assert.equal(await rows.textContent(),"");
    const pending=page.waitForResponse(r=>r.url().endsWith("/source-health"));
    await page.click("#refreshHealth");
    await page.click("#exit");
    await page.locator("#login").waitFor();
    release();await pending;
    await page.waitForLoadState("networkidle");
    assert.equal(await rows.textContent(),"");
    assert.equal(await page.locator("#sourceHealth").isVisible(),false);
  }else{
    await page.click("#subscriptions summary");
    const warning=page.locator("#sourceRows").getByText("本次可能缺少回复或转发");
    await page.getByRole("button",{name:"恢复 旧动态"}).waitFor();
    assert.equal(await warning.count(),filters&&width===320?1:0);
    await page.getByRole("button",{name:"恢复 旧动态"}).click();
    await page.getByText("已恢复 旧动态").waitFor();
    assert.deepEqual(writes.shift(),["admin/sources/1",{enabled:true}]);
    assert.equal(await page.locator("#kind option[value=bili_dynamic]").count(),0);
    assert.equal(await page.locator("#kind option[value=bili_video]").count(),1);
    const editor=page.locator(".xEditor");
    assert.equal(await editor.count(),filters?1:0);
    if(filters){
      await editor.locator("summary").click();
      const replies=editor.getByLabel("包含回复"),reposts=editor.getByLabel("包含转帖");
      assert.ok(await replies.isChecked());
      assert.ok(!await reposts.isChecked());
      await replies.uncheck();await reposts.check();
      await editor.locator("button").click();
      await page.getByText("已保存 示例 的内容范围。").waitFor();
      assert.deepEqual(writes.shift(),["admin/sources/2/edit",{kind:"x",name:"示例",label:"分组",version:5,
        url:"example",include_replies:false,include_reposts:true}]);
      await editor.locator("summary").click();
      assert.ok(await reposts.isChecked());
      assert.ok(!await replies.isChecked());
    }
    for(const kind of filters?["x","x","bili_video"]:["x"]){
      await page.click("#showAdd");
      await page.selectOption("#kind",kind);
      const form=page.locator("#addSource");
      const payload={kind,name:"测试",url:kind==="x"?"sample":"123"};
      await page.fill("#sourceName",payload.name);await page.fill("#sourceAddress",payload.url);
      assert.equal(await form.getByText(/FxEmbed/).isVisible(),filters&&kind==="x");
      if(filters&&kind==="x"){
        assert.equal(await form.locator("input:checked").count(),0);
        if(writes.length)await form.getByLabel("包含回复").check();
        Object.assign(payload,{include_replies:!!writes.length,include_reposts:false});
      }
      assert.ok(await form.evaluate(el=>el.scrollWidth<=el.clientWidth));
      await form.locator("button").click();
      await page.getByText(/已添加 测试/).waitFor();
      assert.deepEqual(writes.at(-1),["admin/sources",payload]);
    }
  }
  assert.deepEqual(errors,[]);
  await page.close();
}
(async()=>{
  const browser=await chromium.launch();
  try{
    await check(browser,320,"/api/v1/console/",true);
    await check(browser,1280,"/",true);
    await check(browser,375,"/",false);
    await check(browser,320,"/",false,true);
    await check(browser,1280,"/",false,true);
    console.log("source health UI OK");
  }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
