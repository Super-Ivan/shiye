const {chromium}=require("playwright");
const assert=require("node:assert/strict");
const path=require("node:path");

(async()=>{
  const browser=await chromium.launch();
  try{
    const page=await browser.newPage({viewport:{width:360,height:800},serviceWorkers:"block"});
    page.setDefaultTimeout(4000);
    const errors=[],requests=[];
    page.on("pageerror",e=>errors.push(e.message));
    let accept=false,dialogs=0,stale=false;
    page.on("dialog",dialog=>{dialogs++;return accept?dialog.accept():dialog.dismiss()});
    let discovery={entries:["a","b","c"].map(id=>({
      id,name:id==="a"?"<img src=x>":id,category:"示例",platform:"RSS"
    })),ids:["c","a"],revision:"0"};
    await page.route("**/*",async route=>{
      const req=route.request(),url=new URL(req.url());
      if(url.origin!=="https://fixture.invalid")return route.abort();
      const file=url.pathname.slice(1)||"index.html";
      if(["index.html","users.js","app.js","app.css"].includes(file))
        return route.fulfill({path:path.join(__dirname,"../server/web",file)});
      if(file==="admin/remember")return route.fulfill({json:{
        session:"fixture",account:"admin",owner:true,split_admin:true,accounts_enabled:true,ttl:3600
      }});
      if(file==="admin/accounts")return route.fulfill({json:{accounts:[],registration:"closed",discovery}});
      if(file==="admin/accounts/discovery/catalog"&&req.method()==="POST"){
        requests.push(req.postDataJSON());
        if(stale)return route.fulfill({status:409,json:{error:"stale_catalog"}});
        discovery={...discovery,ids:requests.at(-1).ids,revision:String(requests.length)};
        return route.fulfill({json:discovery});
      }
      return route.fulfill({json:{sources:[],items:[],files:[]}});
    });
    await page.goto("https://fixture.invalid/");
    await page.click("#discovery > summary");
    const inputs=page.locator("#discoveryList input");
    const state=()=>inputs.evaluateAll(nodes=>nodes.map(n=>[n.value,n.checked]));
    const save=()=>page.click("#discoverySave");
    assert.deepEqual(await state(),[["c",true],["a",true],["b",false]]);
    assert.equal(await page.locator("#discoveryList img").count(),0);
    await page.getByText("<img src=x>").waitFor();
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    await page.getByRole("button",{name:"下移c"}).click();
    await inputs.last().check();
    await save();
    await page.getByText(/已保存，共展示 3/).waitFor();
    assert.deepEqual(requests,[{ids:["a","c","b"],revision:"0"}]);
    for(const input of await inputs.all())await input.uncheck();
    await save();
    assert.equal(dialogs,1);
    assert.equal(requests.length,1);
    accept=true;
    await save();
    await page.getByText(/已保存，共展示 0/).waitFor();
    assert.deepEqual(requests[1],{ids:[],revision:"1"});
    await page.getByRole("button",{name:"上移b"}).click();
    await page.click("#discoveryDefault");
    assert.deepEqual(await state(),[["a",true],["b",true],["c",true]]);
    stale=true;
    await save();
    await page.getByText(/公开目录已更新/).waitFor();
    assert.deepEqual(requests[2],{ids:["a","b","c"],revision:"2"});
    discovery=undefined;
    await page.click("#accounts > summary");
    await inputs.first().waitFor({state:"detached"});
    await page.click("#accounts > summary");
    await page.waitForSelector("#userOverview");
    assert(await page.locator("#discovery").isHidden());
    assert.equal(await inputs.count(),0);
    assert.deepEqual(errors,[]);
    console.log("Discovery UI OK");
  }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
