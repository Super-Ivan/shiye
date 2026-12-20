// node tests/source_health_ui.cjs，使用本机 Playwright Chromium，所有请求均由合成响应接管。
const {chromium}=require("playwright");
const assert=require("node:assert/strict");
const path=require("node:path");

async function check(browser,width,root,admin){
  const page=await browser.newPage({viewport:{width,height:850},serviceWorkers:"block"});
  page.setDefaultTimeout(4000);
  const errors=[],requests=[];
  page.on("pageerror",e=>errors.push(e.message));
  const now=1800000000;
  const snapshot={now,rsshub:{healthy:true,memory_mb:72,limit_mb:256},platforms:[
    {label:"微博",failures:3,error:"<b>上游暂不可用</b>",auth:"请检查授权",last_success:now-300,avg_ms:426,next_retry:now+60},
    {label:"YouTube",failures:0,error:"",auth:"",last_success:now,avg_ms:280,next_retry:0},
    {label:"Telegram",failures:0,error:"",auth:"",last_success:0,avg_ms:0,next_retry:0}
  ]};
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
      if(requests.length===2)return route.fulfill({json:{now,rsshub:{healthy:false,memory_mb:null,limit_mb:null},platforms:[]}});
      if(requests.length===3)return route.fulfill({status:404,json:{}});
      if(requests.length===4)await new Promise(resolve=>release=resolve);
      return route.fulfill({json:snapshot});
    }
    return route.fulfill({json:{sources:[],items:[]}});
  });
  await page.goto("https://hub.invalid"+root);
  await page.locator("#desk").waitFor();
  assert.equal(await page.locator("#sourceHealth").isVisible(),admin);
  assert.equal(requests.length,0);
  if(admin){
    await page.click("#sourceHealth summary");
    await page.getByText("连续失败 3 次").waitFor();
    const rows=page.locator("#healthRows");
    assert.deepEqual(requests,[["GET",root==="/" ? undefined : "1"]]);
    for(const text of ["72 MB","256 MB","<b>上游暂不可用</b>","请检查授权","426 ms","最近抓取成功","尚未抓取"])
      assert.ok((await rows.textContent()).includes(text),text);
    assert.equal(await rows.locator("b").count(),0);
    assert.ok(await page.locator("#sourceHealth").evaluate(el=>el.scrollWidth<=el.clientWidth));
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
    console.log("source health UI OK");
  }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
