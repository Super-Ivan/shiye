// node tests/agent_instructions_ui.cjs。仅合成授权，无网络、无系统剪贴板访问。
const {chromium}=require("playwright");
const assert=require("node:assert/strict");
const path=require("node:path");

async function verify(browser,mode,origin,broken=false,management=false,unified=false){
  const page=await browser.newPage({viewport:{width:320,height:850},serviceWorkers:"block"});
  page.setDefaultTimeout(3000);
  const errors=[];
  page.on("pageerror",e=>errors.push(e.message));
  await page.addInitScript(()=>Object.defineProperty(navigator,"clipboard",{
    value:{writeText:async value=>{window.fixture=value}}
  }));
  const grant={agent:"robot",task:"daily",active:true,widget:false,id:"1".repeat(32),name:"ignored-title"};
  const changes=[];
  const stats={article_count:7,last_delivery:1700000000,overdue:true,remind_hours:48,source_enabled:true};
  const site={...stats,name:"站点 <x>",agent:"site",task:"daily",source_enabled:false,overdue:false};
  if(unified)Object.assign(site,{source_id:7,widget:true,last_delivery:1700000010});
  if(management)Object.assign(grant,stats,{state:"active",name:"个人 <x>"});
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
    const base={delivery_mode:mode,endpoint:origin+"/inbox/v1/submit"};
    if(file==="admin/grants"){
      if(management)return route.fulfill({json:{...base,management,delivery_controls:unified,grants:[grant],site_channels:[site]}});
      return route.fulfill({json:req.method()==="GET"?{...base,grants:[grant]}:
        {...base,...grant,key:"3".repeat(64),connection,kit_sha256:broken?"bad":"4".repeat(64)}});
    }
    if(file==="admin/site-channels/7"&&unified){
      const data=req.postDataJSON();
      changes.push(data);
      if(data.action==="widget_off")site.widget=false;
      if(data.action==="reminder")site.remind_hours=data.hours;
      return route.fulfill({json:site});
    }
    if(file==="admin/grants/"+grant.id&&management){
      const data=req.postDataJSON();
      changes.push(data);
      if(data.action==="reauthorize"&&changes.filter(d=>d.action==="reauthorize").length===1)
        return route.fulfill({status:409,json:{error:"duplicate_grant"}});
      grant.state=({pause:"paused",resume:"active",revoke:"revoked",reauthorize:"active"})[data.action]||grant.state;
      grant.active=grant.state==="active";
      grant.remind_hours=data.hours??grant.remind_hours;
      grant.overdue=grant.active&&grant.remind_hours>0;
      return route.fulfill({json:data.action==="reauthorize"?
        {...base,...grant,key:"5".repeat(64),connection,kit_sha256:"4".repeat(64)}:grant});
    }
    if(file==="admin/grants/"+grant.id&&req.postDataJSON().action==="revoke")
      return route.fulfill({json:{...grant,active:false}});
    return route.fulfill({json:{sources:[],items:[]}});
  });
  try{
    await page.goto("https://fixture.invalid/");
    await page.click("#grants summary");
    await page.getByText("撤销授权",{exact:true}).waitFor();
    if(management){
      const rows=page.locator("#grantList"),siteRows=page.locator("#grantChannels");
      assert.match(await rows.textContent(),/投递超期.*个人 <x>.*来源已启用.*7 篇.*2023.*48 小时提醒/);
      if(!unified)assert.match(await siteRows.textContent(),/站点 <x>.*来源已停用/);
      assert.equal(await page.locator("#grantSite button,#grants x").count(),0);
      assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
      async function submit(action,hours){
        await page.fill("#grantPassword","fixture");
        await page.click("#grantSubmit");
        await page.waitForFunction(()=>!document.getElementById("grantSubmit").disabled);
        assert.equal(await page.inputValue("#grantPassword"),"");
        assert.deepEqual(changes.at(-1),{action,password:"fixture",...(hours===undefined?{}:{hours})});
      }
      if(unified){
        const card=rows.locator("section").first();
        assert.match(await card.textContent(),/站点 <x>.*来源已停用/);
        assert.deepEqual(await card.locator("button").allTextContents(),["关闭桌面展示","设置提醒"]);
        await card.getByText("关闭桌面展示").click();
        await submit("widget_off");
        assert.match(await card.textContent(),/桌面不显示/);
        await card.getByText("设置提醒").click();
        await page.selectOption("#grantHours","24");
        await submit("reminder",24);
        assert.match(await card.textContent(),/24 小时提醒/);
        assert.equal(await page.locator("#grantConfig").textContent(),"");
        return;
      }
      const edit=text=>rows.getByText(text,{exact:true}).click();
      await edit("暂停投递");
      await submit("pause");
      assert.match(await rows.textContent(),/投递已暂停/);
      assert.doesNotMatch(await rows.textContent(),/投递超期|更换密钥/);
      for(const hours of [0,24,72,168,48]){
        await edit("设置提醒");
        assert.equal(await page.inputValue("#grantHours"),String(grant.remind_hours));
        await page.selectOption("#grantHours",String(hours));
        await submit("reminder",hours);
        assert.ok((await rows.textContent()).includes(hours?hours+" 小时提醒":"提醒已关闭"));
      }
      await edit("恢复投递");
      await submit("resume");
      assert.match(await rows.textContent(),/授权有效/);
      assert.equal(await page.textContent("#grantConfig"),"");
      await edit("暂停投递");
      await submit("pause");
      await edit("撤销授权");
      assert.match(await page.textContent("#grantWarning"),/个人 <x>.*永久失效.*历史.*暂停/);
      await submit("revoke");
      assert.deepEqual(await rows.locator("button").allTextContents(),["重新授权"]);
      await edit("重新授权");
      await submit("reauthorize");
      assert.match(await page.textContent("#grantNote"),/同一助手和任务已有授权/);
      assert.equal(await page.textContent("#grantConfig"),"");
      await submit("reauthorize");
      const profile=JSON.parse(await page.textContent("#grantConfig"));
      assert.equal(profile.grant,grant.id);
      assert.equal(profile.key,"5".repeat(64));
      assert.match(await rows.textContent(),/授权有效.*7 篇/);
      await page.click("#grants summary");
      await page.waitForFunction(()=>!document.getElementById("grantConfig").textContent);
      assert.equal(await siteRows.textContent(),"");
      assert.ok(!(await page.content()).includes(profile.key));
      return;
    }
    assert.doesNotMatch(await page.textContent("#grantList"),/暂停投递|设置提醒|重新授权/);
    assert.ok(await page.isHidden("#grantOverview"));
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
    await verify(browser,"lan","https://192.168.1.2:18443",false,true);
    await verify(browser,"lan","https://192.168.1.2:18443",false,true,true);
    for(const [mode,origin,broken] of [
      ["remote","https://cloud.example.org"],["lan","https://192.168.1.2:18443"],
      ["lan","http://10.0.0.2:18443"],[undefined,"https://192.168.1.2:18443"],
      ["unavailable","https://cloud.example.org"],["remote","https://cloud.example.org",true]
    ])await verify(browser,mode,origin,broken);
    console.log("Agent instructions UI OK");
  }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
