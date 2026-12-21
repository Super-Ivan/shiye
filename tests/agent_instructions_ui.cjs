// node tests/agent_instructions_ui.cjs。仅合成授权，无网络、无系统剪贴板访问。
const {chromium}=require("playwright");
const assert=require("node:assert/strict");
const path=require("node:path");

async function verify(browser,mode,origin,broken=false){
  const page=await browser.newPage({viewport:{width:320,height:850},serviceWorkers:"block"});
  page.setDefaultTimeout(3000);
  const errors=[];
  page.on("pageerror",e=>errors.push(e.message));
  await page.addInitScript(()=>Object.defineProperty(navigator,"clipboard",{
    value:{writeText:async value=>{window.fixture=value}}
  }));
  const grant={agent:"robot",task:"daily",active:true,widget:false,id:"1".repeat(32),name:"ignored-title"};
  const plain=origin.startsWith("http://");
  const connection={format:"shiye-1",origin,certificate:plain?"":"QUJD",sha256:plain?"":"2".repeat(64),
    ...(mode==="remote"?{remote_origin:origin,remote_backup:"https://ignored.invalid"}:{})};
  await page.route("**/*",async route=>{
    const req=route.request(),url=new URL(req.url());
    if(url.origin!=="https://fixture.invalid")return route.abort();
    const file=url.pathname.slice(1)||"index.html";
    if(["index.html","users.js","app.js","app.css"].includes(file))
      return route.fulfill({path:path.join(__dirname,"../server/web",file)});
    if(file==="admin/remember")return route.fulfill({json:{
      session:"fixture",account:"reader",owner:false,split_admin:true,ttl:3600
    }});
    if(file==="admin/grants"){
      const base={delivery_mode:mode,endpoint:origin+"/inbox/v1/submit"};
      return route.fulfill({json:req.method()==="GET"?{...base,grants:[grant]}:
        {...base,...grant,key:"3".repeat(64),connection,kit_sha256:broken?"bad":"4".repeat(64)}});
    }
    if(file==="admin/grants/"+grant.id&&req.postDataJSON().action==="revoke")
      return route.fulfill({json:{...grant,active:false}});
    return route.fulfill({json:{sources:[],items:[]}});
  });
  try{
    await page.goto("https://fixture.invalid/");
    await page.click("#grants summary");
    await page.getByText("撤销授权",{exact:true}).waitFor();
    if(mode==="unavailable"){
      assert.ok(await page.isDisabled("#grantNew"));
      assert.equal(await page.getByText("更换密钥",{exact:true}).count(),0);
      await page.getByText("撤销授权",{exact:true}).click();
      await page.fill("#grantPassword","fixture");
      await page.click("#grantSubmit");
      await page.getByText(/已撤销/).waitFor();
      return;
    }
    await page.click("#grantNew");
    for(const [id,value] of Object.entries({Name:"ignored-title",Agent:"robot",Task:"daily",Password:"fixture"}))
      await page.fill("#grant"+id,value);
    await page.click("#grantSubmit");
    if(broken){
      await page.getByText(/投递配置与线路不匹配/).waitFor();
      assert.ok(await page.isHidden("#grantResult"));
      assert.equal(await page.textContent("#grantConfig"),"");
      return;
    }
    await page.locator("#grantResult").waitFor();
    assert.ok(await page.locator("#grantResult").evaluate(el=>el.scrollWidth<=el.clientWidth));
    await page.click("#grantCopy");
    const json=await page.evaluate(()=>window.fixture);
    assert.equal(JSON.parse(json).endpoint,origin+"/inbox/v1/submit");
    assert.equal(await page.isVisible("#grantAgentCopy"),!!mode);
    if(mode){
      await page.click("#grantAgentCopy");
      const text=await page.evaluate(()=>window.fixture);
      assert.ok(text.includes(origin+"/api/v1/agent-kit.zip")&&text.includes("4".repeat(64)));
      assert.ok(text.includes(json)&&text.includes("README.md")&&text.includes("sample.json"));
      assert.equal(text.includes("--remote"),mode==="remote");
      assert.equal(text.includes("明文 HTTP"),plain);
      assert.ok(!/ignored|github/i.test(text));
      await page.evaluate(()=>{navigator.clipboard.writeText=async()=>{throw new Error("denied")}});
      await page.click("#grantAgentCopy");
      await page.getByText(/已选中完整说明/).waitFor();
      assert.equal(await page.textContent("#grantConfig"),text);
    }
    await page.click("#grantHide");
    assert.equal(await page.textContent("#grantConfig"),"");
    assert.ok(await page.isHidden("#grantAgentCopy"));
  }finally{
    await page.close();
    assert.deepEqual(errors,[]);
  }
}
(async()=>{
  const browser=await chromium.launch();
  try{
    for(const [mode,origin,broken] of [
      ["remote","https://cloud.example.org"],["lan","https://192.168.1.2:18443"],
      ["lan","http://10.0.0.2:18443"],[undefined,"https://192.168.1.2:18443"],
      ["unavailable","https://cloud.example.org"],["remote","https://cloud.example.org",true]
    ])await verify(browser,mode,origin,broken);
    console.log("Agent instructions UI OK");
  }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
