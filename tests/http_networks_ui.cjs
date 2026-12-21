const {chromium}=require("playwright");
const assert=require("node:assert/strict");
const path=require("node:path");

(async()=>{
  const browser=await chromium.launch();
  try{
    const page=await browser.newPage({viewport:{width:360,height:800},serviceWorkers:"block"});
    page.setDefaultTimeout(4000);
    const errors=[];
    page.on("pageerror",e=>errors.push(e.message));
    page.on("dialog",dialog=>dialog.accept());
    let conf={base:"192.168.10.0/24",networks:[]};
    await page.route("**/*",async route=>{
      const req=route.request(),url=new URL(req.url());
      if(url.origin!=="https://fixture.invalid")return route.abort();
      const file=url.pathname.slice(1)||"index.html";
      if(["index.html","users.js","app.js","app.css"].includes(file))
        return route.fulfill({path:path.join(__dirname,"../server/web",file)});
      if(file==="admin/remember")return route.fulfill({json:{
        session:"fixture",account:"admin",owner:true,split_admin:true,accounts_enabled:true,ttl:3600
      }});
      if(file==="admin/accounts")return route.fulfill({json:{
        accounts:[],registration:"closed",http_networks:conf
      }});
      if(file==="admin/accounts/http-networks"){
        const {base,previous,networks}=req.postDataJSON();
        assert.deepEqual({base,networks:previous},conf);
        if(networks.includes("0.0.0.0/0"))return route.fulfill({status:400,json:{error:"invalid_networks"}});
        conf={base,networks};
        return route.fulfill({json:conf});
      }
      return route.fulfill({json:{sources:[],items:[],files:[]}});
    });
    await page.goto("https://fixture.invalid/");
    await page.click("#httpNetworks > summary");
    await page.fill("#httpValue","0.0.0.0/0");
    await page.click("#httpNew button");
    await page.getByText(/请核对私网/).waitFor();
    await page.fill("#httpValue","192.168.12.0/24");
    await page.click("#httpNew button");
    await page.waitForSelector("#httpList input");
    assert.deepEqual(conf.networks,["192.168.12.0/24"]);
    await page.fill("#httpList input","192.168.13.0/24");
    await page.getByText("保存修改",{exact:true}).click();
    await page.waitForFunction(()=>document.querySelector("#httpList input")?.value==="192.168.13.0/24" && !document.querySelector("#httpList input").disabled);
    assert.deepEqual(conf.networks,["192.168.13.0/24"]);
    await page.click("#httpList button.danger");
    await page.waitForSelector("#httpList input",{state:"detached"});
    assert.deepEqual(conf.networks,[]);
    assert.deepEqual(errors,[]);
    console.log("HTTP networks UI OK");
  }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
