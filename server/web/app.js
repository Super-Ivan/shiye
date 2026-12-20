"use strict";
const $=s=>document.querySelector(s), modal=$("dialog");
const consoleRoot="/api/v1/console/";
const publicAdmin=location.pathname===consoleRoot;
const lanHttp=location.protocol==="http:";
const identityLabel=publicAdmin?"系统管理":"信息中心";
if(publicAdmin){
  document.title="拾页 · 系统管理";
  $("#identity").textContent=identityLabel;
  $("#login h1").textContent="登录系统管理";
  $("#login p").textContent="此入口仅供管理员使用。阅读和订阅请使用拾页 App。";
  $("#username").defaultValue="admin";
  $("#username").readOnly=true;
  $("#remember").defaultChecked=false;
  $("#login details").hidden=true;
  $("#adminIntro").textContent="查看来源健康，管理阅读账号、邀请和系统安全。";
  $("#connection").hidden=true;
}
// 外网管理与手机请求在同域使用不同路径，管理请求禁止跨域、重定向及其他业务路径。
function hubRequest(path,options){
  const headers=new Headers(options.headers);
  if(publicAdmin){
    const allowed=options.method==="POST"?
      /^\/admin\/(?:remember(?:\/(?:login|logout|password|revoke))?|accounts(?:\/[a-z][a-z0-9_]{2,23})?|invitations(?:\/[a-f0-9]{12})?)$/:
      /^\/admin\/(?:accounts|source-health|releases(?:\/[A-Za-z0-9][A-Za-z0-9_.-]{0,127})?)$/;
    if(lanHttp||!allowed.test(path)||path.includes(".."))throw Error("此操作不在管理范围内。");
    headers.set("X-Shiye-Console","1");
    path=consoleRoot+path.slice(1);
  }
  return fetch(path,{...options,headers,mode:"same-origin",credentials:"same-origin",redirect:"error",cache:"no-store"});
}
let appOrigin=location.origin;
// HTTP Cookie 与同一 IP 的其他端口共享，另用本源随机值绑定浏览器。
function browserHeaders(create=false){
  const headers={"Content-Type":"application/json"};
  if(lanHttp)try{
    const key="shiye-browser";
    let value=localStorage.getItem(key);
    if(create&&!/^[a-f0-9]{64}$/.test(value)){
      value=Array.from(crypto.getRandomValues(new Uint8Array(32)),v=>v.toString(16).padStart(2,"0")).join("");
      localStorage.setItem(key,value);
    }
    if(/^[a-f0-9]{64}$/.test(value))headers["X-Shiye-Browser"]=value;
  }catch{} // 隐私设置不允许持久存储时退回临时登录。
  return headers;
}
if(lanHttp)$("#remember").closest("label").nextElementSibling.textContent=
  "仅在可信内网的个人设备使用。此浏览器可记住 90 天，取消勾选仅登录本页 30 分钟。";
let token="", cursor="", version=0, sources=[], timeout;
let account="",owner=false,adminOnly=false,privateReader=false,accountsEnabled=false,epoch=0,restoring,deadline=0;
const sessionEvents=window.BroadcastChannel?new BroadcastChannel(publicAdmin?"shiye-console":"shiye-session"):null;
if(sessionEvents)sessionEvents.onmessage=()=>{
  reset();
  $("#error").textContent="其他标签页已更改登录状态，请重新登录。";
};
window.addEventListener("pagehide",e=>{if(e.persisted)reset()});
let mode="all",submittedQuery="",detailRequest=0;
function selectMode(value){
  mode=value;
  for(const button of $("#readingFilters").children)button.setAttribute("aria-pressed",String(button.dataset.mode===mode));
}
const historyCursors=new Map();
function reset(){
  epoch++;restoring=null;
  account="";owner=adminOnly=privateReader=accountsEnabled=false;appOrigin=location.origin;document.body.hidden=false;
  $("#login").reset();$("#identity").textContent=identityLabel;
  window.ShiyeUsers.reset();deadline=0;
  window.ShiyeGrants.reset();
  clearProfile();$("#profile").open=false;$("#profile").hidden=$("#profileHint").hidden=true;
  $("#accounts").open=false;$("#accounts").hidden=$("#notes").hidden=$("#agentHelp").hidden=true;
  $("#sourceHealth").hidden=true;$("#sourceHealth").open=false;clearHealth();
  clearMemberForm();$("#memberList").replaceChildren();$("#memberMessage").textContent="";
  $("#adminHelp").open=false;
  historyCursors.clear();
  stopPairing();
  showSourceIssue(null);
  clearTimeout(timeout);
  $("#security").open=false;$("#changePassword").reset();$("#securityNote").textContent="";
  $("#retention").textContent="";
  selectMode("all");submittedQuery="";detailRequest++;
  $("#subscriptions").open=false;$("#sourceRows").replaceChildren();
  supportsXFilters=false;showSourceForm(false);sourceMessage("");sourceBusy(false);sourceRequest++;
  $("#devices").open=false;$("#devicesList").replaceChildren();
  $("#downloads").open=false;$("#files").replaceChildren();
  $("#connection").open=false;$("#fingerprint").textContent="";
  $("#notes").open=false;clearNotes(true);
  token="";version++;modal.close();$("#articles").replaceChildren();$("#source").replaceChildren();
  clearDialog();cursor=listStatus="";$("#more").hidden=true;
  sources=[];$("#query").value="";$("#status").textContent="";$("#desk").hidden=$("#exit").hidden=true;$("#login").hidden=false;
}
function rememberSession(data,expected){
  // 没有账号字段的旧版只支持管理员。续期时不能跟随同浏览器的新身份。
  const legacy=data.account===undefined&&data.owner===undefined;
  const name=legacy?"admin":data.account,isOwner=legacy||data.owner===true;
  const manager=isOwner&&data.split_admin===true;
  const personal=data.split_admin===true?!isOwner&&data.primary===true:isOwner;
  if(publicAdmin&&(legacy||name!=="admin"||!manager)){
    reset();throw Error("请使用系统管理员账号。");
  }
  if(!data.session||!name||(expected&&name!==expected)||
     (account&&(owner!==isOwner||adminOnly!==manager||privateReader!==personal))){
    reset();throw Error("账号已更换，请重新登录。");
  }
  account=name;owner=isOwner;adminOnly=manager;privateReader=personal;
  $("#identity").textContent=account+(owner?" · 管理员":"");
  accountsEnabled=data.accounts_enabled===true;
  $("#exit").textContent=accountsEnabled&&!publicAdmin?"退出 / 切换":"退出";
  $("#profile").hidden=owner;
  $("#grants").hidden=owner||data.split_admin!==true;
  $("#accounts").hidden=!owner||!accountsEnabled;
  $("#sourceHealth").hidden=!owner;
  $("#deskTitle").textContent=adminOnly?"系统管理":"我的订阅";
  $("#adminIntro").hidden=!adminOnly;
  for(const id of ["pair","subscriptions","devices","readerHelp","readingContent","pairEffect"])
    $("#"+id).hidden=adminOnly;
  $("#backupHelp").hidden=!owner;
  $("#agentHelp").hidden=$("#notes").hidden=!privateReader;
  $("#newPassword").placeholder=owner?"6 至 256 个字符":"8 至 128 个字符";
  token=data.session;
  if(lanHttp)appOrigin=data.app_origin;
  if(lanHttp&&!data.remember){
    $("#retention").textContent="临时登录 30 分钟。自动登录需允许此站点保存数据。";
    deadline=Date.now()+data.ttl*1000;
    clearTimeout(timeout);
    timeout=setTimeout(reset,data.ttl*1000);
    return;
  }
  $("#retention").textContent=data.remember?"已记住此设备，90 天内使用可自动续期。":"临时登录，本次最长 4 小时。";
  clearTimeout(timeout);
  timeout=setTimeout(()=>{if(!document.hidden)restore().catch(showError)},Math.min(1200000,Math.max(1000,data.ttl*1000-60000)));
}
async function restore(){
  if(lanHttp&&(deadline||!browserHeaders()["X-Shiye-Browser"]))return false;
  if(restoring)return restoring;
  const active=token,start=epoch;
  restoring=(async()=>{
    const response=await hubRequest("/admin/remember",{method:"POST",headers:browserHeaders(),body:"{}",redirect:"error"});
    if(!response.ok)throw Error("无法验证登录状态");
    const data=await response.json();
    if(start!==epoch||active!==token)return false;
    if(!data.session){if(active)reset();return false}
    rememberSession(data,account);
    return true;
  })().catch(err=>{
    if(start===epoch)reset();
    throw err;
  }).finally(()=>{if(start===epoch)restoring=null});
  return restoring;
}
async function api(path,data,retry=true){
  const healthRead=path==="/admin/source-health"&&!data;
  if(adminOnly&&!healthRead&&!/^\/admin\/(remember|accounts|invitations|connection|releases)(\/|$)/.test(path))
    throw Error("请切换到阅读账号。");
  const active=token,start=epoch,headers=path.startsWith("/admin/remember/")?
    browserHeaders(path.endsWith("/login")&&data?.remember):{"Content-Type":"application/json"};
  function checkSession(){
    if(start!==epoch||active!==token)throw Error("会话已更换");
  }
  if(token)headers.Authorization="Admin "+token;
  const r=await hubRequest(path,{method:data?"POST":"GET",headers,body:JSON.stringify(data),redirect:"error"});
  checkSession();
  if(r.status===401){
    if(!active)throw Error("账号或密码不正确");
    if(retry&&await restore()&&start===epoch){
      if(data)throw Error("会话已续期，请核对后重新操作。");
      return api(path,undefined,false);
    }
    if(start===epoch)reset();
    throw Error("登录已过期，请重新登录");
  }
  if(!r.ok&&path.startsWith("/admin/")){
    const reason=await r.json().catch(()=>({}));
    checkSession();
    if(healthRead)throw Object.assign(Error("读取来源状态失败"),{status:r.status});
    if(path.startsWith("/admin/grants")){
      if(r.status===403)throw Object.assign(Error("个人投递暂不可用。"),{status:403});
      const hint={invalid_input:"请核对助手标识、任务标识与栏目名称，或重新展开个人投递。",
        duplicate_grant:"已有该任务的授权，请核对列表。",grant_limit:"投递授权已达上限。"}[reason.error];
      if(hint)throw Error(hint);
    }
    if(reason.error==="quota_exceeded"){
      const detail={sources:"启用订阅已满，可先暂停其他来源。",total_sources:"总来源已满。归档仍占名额，可恢复已有来源。",
        items:"文章数量已满，请导出后联系管理员。",mib:"数据库空间已满，请导出后联系管理员。",
        fetches:"最近一小时抓取次数已满，请稍后再试。"};
      throw Object.assign(Error((detail[reason.resource]||"已达到个人资源配额。")+"详见「个人数据与配额」。"),{status:r.status});
    }
    const message={wrong_current:"当前口令不正确",new_password:"请检查新口令长度，不能与原口令相同或包含首尾空格",
      account_closed:"此账号已注销或恢复期限已过，请重新打开「管理用户」确认。",
      distinct_password:"阅读密码不能与管理密码相同。请使用独立密码。",
      account_changed:"账号状态已变化，本次未修改密码。请重新打开「管理用户」核对后再操作。",
      invite_limit:"待使用的邀请已满，请先撤销旧邀请。",invite_missing:"邀请已使用或失效，请重新打开管理用户。",
      duplicate_account:"此账号已存在，请更换账号名。",account_limit:"已达到可创建的账号上限。",
      duplicate:"此来源已存在，请在列表中查看或恢复。",
      source_limit:"来源总名额已满。暂停或归档仍会占用名额。",limit:"来源总名额已满。暂停或归档仍会占用名额。",
      invalid_input:path.startsWith("/admin/accounts")?"请检查账号和密码格式，或重新打开「管理用户」确认账号状态。":"请检查来源类型、名称和地址或账号格式。",feed_unavailable:"暂时无法读取该来源，请检查地址或稍后重试。",
      unsupported_history:"只支持启用中的 HTTPS 订阅。",
      stale:"订阅源已更改，请刷新状态后再编辑。",
      stale_history:"来源已改变或补取进度已过期，请重新开始。",
      backoff:"该来源正在等待重试，最早可在 "+sourceTime(reason.due)+" 更新。",
      slow_down:path==="/admin/refresh"?"已有更新任务或距上次手动更新不足 30 秒，请稍后重试。":
        path==="/admin/profile/export"?"导出繁忙或操作过于频繁，请稍后再试。":"操作过于频繁，请稍后再试。"};
    if(message[reason.error])throw Object.assign(Error(message[reason.error]),{status:r.status});
  }
  if(r.status===429)throw Error("尝试过于频繁，请一分钟后再试");
  if(!r.ok)throw Error("读取失败，请稍后再试");
  if(path==="/admin/profile/export"){
    if(r.headers.get("Content-Type")?.split(";")[0]!=="application/zip")throw Error("导出文件类型不正确");
    const blob=await r.blob();
    checkSession();
    // 导出过程中撤权会提前结束流。服务端生成的 ZIP 无注释，末尾必须有完整的目录结束记录。
    const footer=new Uint8Array(await blob.slice(-22).arrayBuffer());
    checkSession();
    if(footer.length!==22||new DataView(footer.buffer).getUint32(0,true)!==0x06054b50)
      throw Error("文件传输未完成，请检查登录状态后重新导出。");
    return blob;
  }
  const result=await r.json();
  checkSession();
  return result;
}
function showError(err){$("#error").textContent=err.message;$("#error").scrollIntoView()}
function run(fn){return async e=>{
  e.preventDefault();$("#error").textContent="";
  try{await fn()}catch(err){showError(err)}
}}
function display(meta,title,body,url){
  $("#relatedReports").replaceChildren();
  stopPairing();
  $("#readingActions").hidden=true;
  $("#withdraw").hidden=true;
  $("#meta").textContent=meta;$("h2").textContent=title;$("article").textContent=body;
  const original=$("dialog a");
  original.hidden=!url?.startsWith("https://");if(!original.hidden)original.href=url;
  modal.showModal();modal.scrollTop=0;
}
function clearDialog(){
  if(modal.open)return;
  $("#relatedReports").replaceChildren();
  stopPairing();
  detailRequest++;
  $("#readingActions").hidden=true;
  $("#markRead").onclick=$("#star").onclick=$("#withdraw").onclick=null;
  $("h2").textContent=$("article").textContent=$("#meta").textContent=$("#saveStatus").textContent="";
  $("dialog a").removeAttribute("href");
}
modal.onclose=clearDialog;
$("#close").onclick=()=>modal.close();
async function enterDesk(){
  $("#login").hidden=true;$("#desk").hidden=$("#exit").hidden=false;
  if(!publicAdmin)showProfileLink();
  if(adminOnly)$("#accounts").open=accountsEnabled;
  else await reloadSources();
}
$("#login").onsubmit=run(async()=>{
  const username=$("#username").value.trim();
  if(!username)throw Error("请填写账号。");
  if(publicAdmin&&username!=="admin")throw Error("请使用系统管理员账号。");
  const password=$("#password").value;$("#password").value="";
  const login=$("#login button");login.disabled=true;
  try{
    rememberSession(await api("/admin/remember/login",{username,password,remember:$("#remember").checked}),username);
    sessionEvents?.postMessage("changed");
    await enterDesk();
  }finally{login.disabled=false}
});
$("#changePassword").onsubmit=run(async()=>{
  const current=$("#currentPassword").value,password=$("#newPassword").value,confirmation=$("#confirmPassword").value;
  const note=$("#securityNote");
  const min=owner?6:8,max=owner?256:128;
  if(Array.from(password).length<min||Array.from(password).length>max||password.trim()!==password){note.textContent="请输入 "+min+" 至 "+max+" 个字符，首尾不要留空格。";return}
  if(password!==confirmation){note.textContent="两次输入的新口令不一致。";return}
  const button=$("#changePassword button");button.disabled=true;
  try{
    await api("/admin/remember/password",{current,password,confirmation});
    sessionEvents?.postMessage("changed");reset();$("#error").textContent="口令已修改，请用新口令登录。";
  }catch(e){if(token)note.textContent=e.message;else throw e}
  finally{button.disabled=false;$("#changePassword").reset()}
});
$("#revokeBrowsers").onclick=run(async()=>{
  if(!confirm("退出此账号的所有浏览器，包括当前浏览器？"+(adminOnly?"":"已配对的拾页 App 会保留。")))return;
  await api("/admin/remember/revoke",{});
  sessionEvents?.postMessage("changed");reset();$("#error").textContent="所有浏览器已退出。";
});
let healthRequest=0;
function clearHealth(){
  healthRequest++;
  $("#refreshHealth").disabled=false;
  $("#healthRows").replaceChildren();
  $("#healthNote").textContent="";
}
function renderHealth({rsshub,platforms,now}){
  const rows=document.createDocumentFragment();
  function add(parent,tag,value="",style=""){
    const node=document.createElement(tag);
    node.textContent=value;node.className=style;parent.append(node);return node;
  }
  function row(title,state,style){
    const section=add(rows,"section");
    add(add(section,"h3",title),"span",state,style);
    return section;
  }
  const hub=row("RSSHub",rsshub.healthy?"可用":"不可用",rsshub.healthy?"":"warning");
  const mb=n=>Number.isFinite(n)?n+" MB":"未知";
  add(hub,"p","内存占用 "+mb(rsshub.memory_mb)+" · 上限 "+mb(rsshub.limit_mb));
  if(!platforms.length)add(hub,"p","暂无平台抓取记录。");
  for(const p of platforms){
    const partial=p.kind==="x"&&p.partial===true;
    const state=p.failures?"连续失败 "+p.failures+" 次":partial?"仅获取部分结果":p.last_success?"最近抓取成功":"尚未抓取";
    const section=row(p.label,state,p.failures||partial?"warning":p.last_success?"":"pending");
    const metrics=add(section,"dl");
    function metric(label,value){
      const pair=add(metrics,"div");
      add(pair,"dt",label);add(pair,"dd",value);
    }
    metric("上次成功",sourceTime(p.last_success));
    metric("平均耗时",p.avg_ms>0?Math.round(p.avg_ms)+" ms":"尚无记录");
    metric("下次重试",p.next_retry?sourceTime(p.next_retry):"无安排");
    if(p.error)add(section,"p",p.error,"warning");
    if(p.provider){
      const path=p.kind!=="x"?"":p.path==="with_replies"?"含回复（with_replies）":
        p.path==="standard"?"标准（standard）":p.path==="guest"?"访客（guest）":"";
      add(section,"p","最近成功的获取渠道 · "+p.provider+(path?" / "+path:""));
    }
    if(partial)add(section,"p","上次成功时可能缺少回复或转发。","warning");
    if(p.kind==="x"&&p.api_cooldown_until>now)
      add(section,"p","FxEmbed 接口限流冷却至 "+sourceTime(p.api_cooldown_until),"warning");
    if(p.auth)add(section,"p",p.auth);
  }
  $("#healthRows").replaceChildren(rows);
  $("#healthNote").textContent="更新于 "+sourceTime(now)+" · 本次 Hub 启动以来的汇总";
}
async function loadHealth(){
  clearHealth();
  if(!owner||!$("#sourceHealth").open)return;
  const request=healthRequest,note=$("#healthNote");
  $("#refreshHealth").disabled=true;note.textContent="正在读取来源状态…";
  try{
    const data=await api("/admin/source-health");
    if(request===healthRequest)renderHealth(data);
  }catch(e){
    if(request===healthRequest)note.textContent=e.status===404?"当前 Hub 未提供来源健康，请升级后再试。":"读取来源状态失败，请稍后刷新。";
  }finally{
    if(request===healthRequest)$("#refreshHealth").disabled=false;
  }
}
$("#sourceHealth").ontoggle=loadHealth;
$("#refreshHealth").onclick=loadHealth;

let profileRequest=0;
function clearProfile(){
  profileRequest++;
  $("#profileTools").hidden=$("#closeAccount").hidden=true;
  $("#closeAccount").open=false;
  $("#profileUsage").replaceChildren();
  for(const form of $("#profile").querySelectorAll("form"))form.reset();
  for(const note of $("#profile").querySelectorAll("[role]"))note.textContent="";
  for(const button of $("#profileTools").querySelectorAll("button"))button.disabled=false;
}
function showProfileLink(){
  const requested=!publicAdmin&&location.hash==="#profile"&&!!token;
  $("#profileHint").hidden=!requested||!owner;
  if(!requested)return;
  const panel=owner?$("#profileHint"):$("#profile");
  if(!owner)panel.open=true;
  panel.scrollIntoView({block:"start"});
}
window.addEventListener("hashchange",showProfileLink);
$("#profile").ontoggle=async()=>{
  clearProfile();
  if(!$("#profile").open||!token||owner)return;
  const id=profileRequest,note=$("#profileNote");
  note.textContent="正在获取个人用量…";
  try{
    const data=await api("/admin/profile");
    if(id!==profileRequest||!$("#profile").open)return;
    if(data.username!==account||typeof data.primary!=="boolean")throw Error("账号已更换，请重新登录。");
    note.textContent="当前账号 "+account+" · "+window.ShiyeUsers.formatUsage(data.usage);
    if(data.quota)$("#profileUsage").append(window.ShiyeUsers.quotaPanel(data.quota));
    $("#closeAccount").hidden=data.primary;
    $("#profileTools").hidden=false;
  }catch(err){if(id===profileRequest)note.textContent=err.message}
};
$("#closeAccount").ontoggle=()=>{
  if(!$("#closeAccount").open){
    $("#closeForm").reset();$("#closeStatus").textContent="";
  }
};
function personalAction(close){
  return async event=>{
    event.preventDefault();
    if(!token||owner||$("#profileTools").hidden||!$("#profile").open)return;
    const id=profileRequest,start=epoch,username=account;
    const note=$(close?"#closeStatus":"#exportStatus");
    const input=$(close?"#closePassword":"#exportPassword"),password=input.value;
    input.value="";note.textContent="";note.setAttribute("role","alert");
    if(close){
      if($("#closeAccount").hidden||!$("#closeAccount").open)return;
      if($("#closeUsername").value!==username){note.textContent="请输入当前账号 "+username+"。";return}
      if(!confirm("确定注销 "+username+" 并退出所有设备？7 天内可联系管理员恢复。"))return;
    }
    const buttons=$("#profileTools").querySelectorAll("button");
    if([...buttons].some(button=>button.disabled))return;
    for(const button of buttons)button.disabled=true;
    note.setAttribute("role","status");note.textContent=close?"正在提交…":"正在打包…";
    try{
      if(close){
        await api("/admin/profile/close",{username,password});
        if(start!==epoch)return;
        sessionEvents?.postMessage("changed");reset();
        $("#error").textContent="已提交注销，所有设备已退出。如需恢复，请在 7 天内联系管理员。";
      }else{
        const archive=await api("/admin/profile/export",{password});
        if(id!==profileRequest||!$("#profile").open)return;
        const a=document.createElement("a"),url=URL.createObjectURL(archive);
        a.href=url;a.download="shiye-data.zip";a.click();
        setTimeout(()=>URL.revokeObjectURL(url),60000);
        note.textContent="已开始下载，请妥善保管文件。";
      }
    }catch(err){
      if(id===profileRequest){note.setAttribute("role","alert");note.textContent=err.message}
      else if(start===epoch)showError(err);
      else if(!token)$("#error").textContent="登录状态有变，请重新登录后核对结果。";
    }finally{
      if(id===profileRequest)for(const button of buttons)button.disabled=false;
    }
  };
}
$("#exportForm").onsubmit=personalAction(false);
$("#closeForm").onsubmit=personalAction(true);

let initialPassword=false,restoringAccount=false;
function clearMemberForm(){
  initialPassword=false;restoringAccount=false;
  $("#memberForm").reset();
  $("#memberName").readOnly=false;
  $("#nameHint").hidden=false;
  $("#accountHint").textContent="每个阅读账号有独立的订阅、设备和阅读记录。";
  $("#saveMember").textContent="创建用户";
  $("#cancelReset").hidden=true;
}
function editPassword(username,initial,recover=false){
  clearMemberForm();
  initialPassword=initial;restoringAccount=recover;
  $("#memberName").value=username;$("#memberName").readOnly=true;
  $("#nameHint").hidden=true;
  $("#saveMember").textContent=recover?"确认恢复":initial?"设置阅读密码":"确认重置";
  $("#cancelReset").hidden=false;
  $("#accountHint").textContent=recover?"请先核实用户身份，再为此账号设置新密码。旧设备需要重新登录。":initial?
    "首次使用，请为主阅读账号设置独立密码。原订阅、阅读记录和手机配对都会保留。":
    "重置会退出此账号的所有浏览器，并撤销其手机配对和个人投递授权。";
}
$("#cancelReset").onclick=()=>{clearMemberForm();$("#memberMessage").textContent=""};
function renderMembers(accounts,firstLoad){
  const list=$("#memberList");
  list.textContent=accounts.length?"":"还没有阅读账号。";
  for(const {username,enabled,primary,needs_password,usage,quota,closure} of accounts){
    const initial=primary===true&&needs_password===true;
    const box=document.createElement("section"),title=document.createElement("b"),actions=document.createElement("div");
    const edit=document.createElement("button"),toggle=document.createElement("button");
    title.textContent=username+(primary?" · 主阅读账号":"")+(initial?" · 待设密码":enabled?" · 已启用":" · 已停用");
    actions.className="sourceTools";
    if(closure){
      const expired=closure.purged||closure.expires*1000<=Date.now();
      title.textContent=username+(closure.purged?" · 已清理":expired?" · 已过恢复期":" · 注销中");
      box.append(title);list.append(box);
      if(!expired){
        const until=document.createElement("small");
        until.textContent="可恢复至 "+new Date(closure.expires*1000).toLocaleString("zh-CN");
        edit.textContent="恢复账号";
        edit.onclick=()=>{editPassword(username,false,true);$("#memberPassword").focus()};
        box.append(until,edit);
      }
      continue;
    }
    edit.textContent=initial?"设置密码":"重置密码";
    edit.onclick=()=>{
      $("#memberMessage").textContent="";
      editPassword(username,initial);
      $("#memberPassword").focus();
    };
    actions.append(edit);box.append(title);
    if(usage){
      const line=document.createElement("small");
      line.textContent=window.ShiyeUsers.formatUsage(usage);box.append(line);
    }
    box.append(actions);list.append(box);
    if(primary){
      if(firstLoad&&initial&&$("#accounts").open)editPassword(username,true);
      continue;
    }
    toggle.textContent=enabled?"停用":"启用";
    toggle.onclick=memberTask(async()=>{
      if(enabled&&!confirm("停用 "+username+" 并退出其所有浏览器、撤销全部配对和投递授权？订阅和阅读记录会保留。"))return;
      await api("/admin/accounts/"+encodeURIComponent(username),{enabled:!enabled});
      return (enabled?"已停用 ":"已启用 ")+username;
    });
    actions.append(toggle);
    if(quota)box.append(window.ShiyeUsers.quotaPanel(quota,read=>memberTask(async()=>{
      const limits=read();
      if(Object.keys(limits).some(key=>limits[key]<quota.used[key])&&
           !confirm("配额低于 "+username+" 的当前用量，可能暂停部分更新。仍要保存？"))return;
      await api("/admin/accounts/"+encodeURIComponent(username),{limits});
      return username+" 的配额已更新。";
    })));
  }
}
function memberTask(change,firstLoad=!change){
  return async event=>{
    event.preventDefault();
    if($("#accounts").hidden||!$("#accounts").open||$("#saveMember").disabled)return;
    const start=epoch,note=$("#memberMessage");
    const fields=$("#accounts").querySelectorAll("button,input");
    for(const field of fields)field.disabled=true;
    note.textContent="";note.setAttribute("role","status");
    try{
      if(change){
        const result=await change();
        if(!result||start!==epoch)return;
        note.textContent=result;clearMemberForm();
      }
      $("#memberList").replaceChildren();
      const data=await api("/admin/accounts");
      if(start!==epoch||!$("#accounts").open)return;
      renderMembers(data.accounts,firstLoad);
      window.ShiyeUsers.render(data,{api,refresh:()=>memberTask(null,false)({preventDefault(){}}),showError});
    }catch(err){
      if(start===epoch){
        note.setAttribute("role","alert");note.textContent+=(note.textContent?"。":"")+err.message;
      }
    }finally{for(const field of fields)field.disabled=false}
  };
}
$("#accounts").ontoggle=e=>{
  if($("#accounts").open)return memberTask()(e);
  window.ShiyeUsers.reset();clearMemberForm();
};
$("#memberForm").onsubmit=memberTask(async()=>{
  const name=$("#memberName"),username=name.value,password=$("#memberPassword").value;
  if(username==="admin")throw Error("admin 是管理员账号，请换一个名称。");
  if(password.trim()!==password||[...password].length<8||[...password].length>128)
    throw Error("请输入 8 至 128 个字符，首尾不要留空格。");
  const updating=name.readOnly,initial=initialPassword;
  if(restoringAccount){
    if(!confirm("已核实用户身份，确定恢复 "+username+" 并设置新密码？"))return;
    $("#memberPassword").value="";
    await api("/admin/accounts/"+encodeURIComponent(username),{restore:true,password});
    return "已恢复 "+username+"，请使用新密码登录。";
  }
  if(updating&&!initial&&!confirm("重置 "+username+" 的密码并退出其所有浏览器、撤销全部配对和投递授权？"))return;
  $("#memberPassword").value="";
  if(initial){
    await api("/admin/accounts/"+encodeURIComponent(username),{password,initial:true});
    return "已设置 "+username+" 的阅读密码。原配对已保留。"+
      (publicAdmin?"请在 App 登录。":"点「退出 / 切换」后用 "+username+" 登录。");
  }
  if(updating)await api("/admin/accounts/"+encodeURIComponent(username),{password});
  else await api("/admin/accounts",{username,password});
  return updating?"已重置 "+username+" 的密码，手机请重新登录或配对。":"已创建 "+username;
});
function populateSources({sources:rows,supports_x_filters},selected){
  supportsXFilters=supports_x_filters===true;
  $("#newXFilters").hidden=!supportsXFilters||$("#kind").value!=="x";
  renderSources(rows);
  sources=rows.filter(s=>s.enabled);
  $("#source").replaceChildren();
  $("#source").add(new Option("全部来源",""));
  for(const s of sources)$("#source").add(new Option(s.name+" · "+s.count+(s.failures?(s.count?" (缓存)":" (更新失败)"):""),s.id));
  $("#source").value=sources.some(s=>String(s.id)===String(selected))?String(selected):"";
}
async function reloadSources(selected=""){
  const request=++sourceRequest,result=await api("/api/v1/sources");
  if(request!==sourceRequest)return;
  populateSources(result,selected);
  await load();
  return result.sources;
}
$("#exit").onclick=run(async()=>{
  const switching=accountsEnabled,start=epoch;
  $("#exit").disabled=true;
  try{
    // 等待续期完成再退出，避免稍后到达的续期响应重新写入 Cookie。
    if(!deadline&&(switching||restoring)&&(!await restore()||start!==epoch))return;
    await api("/admin/remember/logout",{},false);
    sessionEvents?.postMessage("changed");
    reset();
    if(switching)location.reload();
  }catch(e){
    reset();throw Error("退出未确认，请联网后重试或清除此站点数据。");
  }finally{$("#exit").disabled=false}
});
function mobileGrant(box,device,remote){
  const selected=remote.grants[device.id]||[];
  const panel=document.createElement("details"),summary=document.createElement("summary");
  const granted=Object.prototype.hasOwnProperty.call(remote.grants,device.id);
  const pending=!granted&&remote.paired_roam&&!remote.blocked?.includes(device.id);
  const follow=remote.following?.includes(device.id)===true;
  const quick=document.createElement("button"),note=document.createElement("p");
  quick.className="primary grantAll";
  const signedIn=remote.account_devices?.includes(device.id)===true;
  quick.textContent=signedIn?(follow?"已跟随账号":"跟随账号"):(follow?"已同步全部订阅":"同步全部订阅");
  quick.disabled=follow;
  note.textContent=follow?"新订阅会自动同步，暂停后不再展示。":"开通后自动同步现有和新增的订阅，不含笔记和私人投递。";
  if(signedIn)note.textContent=follow?"账号登录 · 新版 App 可在外阅读本账号的文章、日报和笔记。":"选择跟随账号后，可在外阅读本账号的文章、日报和笔记。";
  if(granted&&!signedIn)note.textContent+=" 请在内网打开 App 同步。";
  if(pending&&!signedIn)note.textContent="新版拾页连接内网后自动跟随全部订阅，无需勾选。旧版可点上方按钮开通。";
  box.append(quick,note);
  summary.textContent=(follow&&signedIn?"远程阅读 · 跟随账号":selected.length?"远程阅读 · 已选 "+selected.length+" 个订阅":
    granted?"远程阅读 · 授权保留，暂无可读订阅":pending?"远程阅读 · 待设备同步":"远程阅读 · 未授权")+
    (granted||pending?" · 自定义或关闭":" · 自定义");
  panel.append(summary);
  const hint=document.createElement("p");
  hint.textContent="允许这台手机通过 "+remote.direct+(remote.backup?" 及 "+remote.backup:"")+
    " 阅读所选订阅、同步已读和收藏。保存后请在内网打开 App 同步，凭据有效 90 天，在内网可自动续期。暂停订阅会暂时隐藏内容，恢复后可继续阅读。";
  if(signedIn)hint.textContent="如改用自定义范围，仅可在外阅读勾选的普通订阅，不包括私人日报和笔记。修改后需在内网更新连接配置。";
  panel.append(hint);
  for(const source of remote.sources){
    const row=document.createElement("label"),input=document.createElement("input");
    row.className="keep";input.type="checkbox";input.value=String(source.id);
    input.checked=selected.includes(source.id);
    row.append(input,document.createTextNode(source.name));panel.append(row);
  }
  async function save(ids,remove=false){
    if(!remove&&!ids.length)throw Error("请先勾选允许远程阅读的订阅。");
    if(ids.length>100)throw Error("每台设备最多可授权 100 个订阅。");
    const action=remove?"仅关闭远程阅读，保留内网配对":
      "允许远程阅读 "+ids.length+" 个订阅并同步已读和收藏"+(granted?"，替换原授权和凭据":"");
    if(!confirm(action+"？\n设备编号 "+device.id+(remove?"":"\n自定义范围不会自动增加订阅。请在内网打开 App 同步。")))return;
    const buttons=box.querySelectorAll("button:enabled");
    for(const button of buttons)button.disabled=true;
    try{
      await api("/admin/devices/"+device.id,{mobile_sources:ids});
      await devices();
    }finally{
      for(const button of buttons)button.disabled=false;
    }
  }
  quick.onclick=run(async()=>{
    if(!confirm("允许这台手机在外阅读所有当前和今后新增的订阅，并同步已读和收藏？\n设备编号 "+device.id+
                (signedIn?"。包括本账号的私人日报和笔记，仅应授权自己的设备。":"。不含笔记和私人投递。")+(granted?"会替换原有范围。":"")))return;
    quick.disabled=true;
    try{
      await api("/admin/devices/"+device.id,{mobile_follow:true});
      await devices();
    }finally{quick.disabled=follow;}
  });
  for(const remove of [false,true]){
    if(remove&&!granted&&!pending)continue;
    const button=document.createElement("button");
    button.textContent=remove?"关闭远程阅读":"保存远程授权";
    if(remove)button.className="danger";
    button.onclick=run(()=>save(remove?[]:[...panel.querySelectorAll("input:checked")].map(e=>Number(e.value)),remove));
    panel.append(button);
  }
  box.append(panel);
}
async function devices(){
  const start=epoch,list=$("#devicesList");
  list.textContent="正在读取…";
  const result=await api("/admin/devices");
  if(!token||epoch!==start)return;
  list.textContent=result.devices.length?"":"尚无已配对设备";
  for(const d of result.devices){
    const box=document.createElement("section"),title=document.createElement("b"),desc=document.createElement("p");
    title.textContent=d.name||"未命名设备";
    desc.textContent="编号 "+d.id+" · 配对于 "+new Date(d.created*1000).toLocaleString("zh-CN");
    box.append(title,desc);
    for(const label of ["改名","撤销授权"]){
      const button=document.createElement("button");
      button.textContent=label;
      if(label==="撤销授权")button.className="danger";
      button.onclick=run(async()=>{
        let change;
        if(label==="改名"){
          const name=prompt("输入设备备注，最多 32 字",d.name)?.trim();
          if(!name)return;
          if([...name].length>32)throw Error("设备备注最多 32 字");
          change={name};
        }else{
          if(!confirm("撤销 "+title.textContent+"（"+d.id+"）的授权？此设备需要重新登录或配对。"))return;
          change={revoke:true};
        }
        await api("/admin/devices/"+d.id,change);
        await devices();
      });
      box.append(button);
    }
    if(result.remote)mobileGrant(box,d,result.remote);
    list.append(box);
  }
}
$("#devices").ontoggle=run(async()=>{if($("#devices").open)await devices()});
$("#reloadDevices").onclick=run(devices);
$("#exportServer").onclick=run(async()=>{
  const start=epoch,config=await api("/admin/connection");
  if(!token||epoch!==start)return;
  if(!appOrigin?.startsWith("https://"))throw Error("无法确认手机连接地址");
  config.origin=appOrigin;
  $("#fingerprint").textContent=config.origin+" · SHA-256 "+config.sha256;
  const link=document.createElement("a");
  const url=URL.createObjectURL(new Blob([JSON.stringify(config)],{type:"application/json"}));
  link.href=url;link.download="Shiye-server.json";link.click();
  setTimeout(()=>URL.revokeObjectURL(url),60000);
});
$("#downloads").ontoggle=run(async()=>{
  if(!$("#downloads").open)return;
  const start=epoch,list=$("#files");
  list.textContent="正在读取…";
  const result=await api("/admin/releases");
  if(epoch!==start)return;
  list.textContent=result.files.length?"":"当前没有安装包";
  for(const file of result.files){
    const box=document.createElement("section"),title=document.createElement("b"),
      desc=document.createElement("p"),button=document.createElement("button");
    title.textContent=file.label;
    desc.textContent=file.name+" · SHA-256 "+file.sha256;
    const label="下载 · "+(file.size<1048576?Math.ceil(file.size/1024)+" KB":(file.size/1048576).toFixed(1)+" MB");
    button.textContent=label;
    button.onclick=run(async()=>{
      if(epoch!==start)return;
      button.disabled=true;button.textContent="正在下载…";
      try{
        const r=await hubRequest("/admin/releases/"+encodeURIComponent(file.name),{
          headers:{Authorization:"Admin "+token},redirect:"error"});
        if(epoch!==start)return;
        if(r.status===401){reset();throw Error("登录已过期，请重新登录")}
        if(!r.ok)throw Error("请刷新安装包列表");
        const blob=await r.blob();
        if(epoch!==start)return;
        if(blob.size!==file.size)throw Error("文件大小不符，请刷新后重试");
        if(window.crypto?.subtle){
          const sum=await crypto.subtle.digest("SHA-256",await blob.arrayBuffer());
          const hex=Array.from(new Uint8Array(sum),b=>b.toString(16).padStart(2,"0")).join("");
          if(hex!==file.sha256)throw Error("校验失败，请刷新后重试");
        }
        if(epoch!==start)return;
        const a=document.createElement("a"),url=URL.createObjectURL(blob);
        a.href=url;a.download=file.name;a.click();setTimeout(()=>URL.revokeObjectURL(url),60000);
      }finally{button.disabled=false;button.textContent=label}
    });
    box.append(title,desc,button);list.append(box);
  }
});
let pairing=null;
function stopPairing(){
  if(pairing){clearInterval(pairing.timer);$("h2").textContent=""}
  pairing=null;
  modal.classList.remove("pairing");
  $("#pairInfo").hidden=true;
  $("#pairNotice").textContent=$("#pairTime").textContent="";
}
function finishPairing(message){
  stopPairing();
  $("h2").textContent="配对码已失效";
  $("article").textContent=message;
}
function tickPairing(){
  const p=pairing;
  if(!p||!modal.open)return;
  const seconds=Math.ceil((p.deadline-Date.now())/1000);
  if(seconds<=0){finishPairing("已到有效期。如需连接，请关闭后重新发码。");return}
  $("#pairTime").textContent="剩余 "+Math.floor(seconds/60)+" 分 "+String(seconds%60).padStart(2,"0")+" 秒";
  if(!document.hidden&&!p.pending&&Date.now()>=p.next)refreshPairing("status");
}
async function refreshPairing(action){
  const p=pairing;
  if(!p||!modal.open)return;
  const cancel=action==="cancel",request=++p.request;
  p.pending=true;
  if(cancel)$("#cancelCode").disabled=true;
  const started=Date.now();
  try{
    const r=await api("/admin/code/"+action,{ticket:p.ticket});
    if(pairing!==p||request!==p.request||!modal.open)return;
    if(!r.remaining){
      finishPairing(r.cancelled?"已取消本次配对码。已连接的设备不受影响。":
        "此码已使用、已替换或已失效。请在「管理已配对设备」核对手机。如需重试，请重新发码。");
      return;
    }
    p.deadline=Math.min(p.deadline,started+r.remaining*1000);
    $("#pairNotice").textContent="";
  }catch{
    if(pairing===p&&request===p.request)$("#pairNotice").textContent=cancel?
      "未能确认取消结果，请检查连接后重试。":"暂时无法核对配对码状态，正在重试。";
  }finally{
    if(pairing===p&&request===p.request){
      p.pending=false;p.next=Date.now()+5000;
      $("#cancelCode").disabled=false;
      tickPairing();
    }
  }
}
$("#cancelCode").onclick=()=>refreshPairing("cancel");
document.addEventListener("visibilitychange",()=>{
  if(pairing&&!document.hidden){pairing.next=0;tickPairing()}
});
$("#pair").onclick=run(async()=>{
  if(!confirm("生成新码后旧码失效。启用自动同步的 Hub 会让新配对设备在外阅读当前和新增订阅。请只给可信设备配对。继续吗？"))return;
  const session=token,started=Date.now();
  $("#pair").disabled=true;
  try{
    const r=await api("/admin/code",{});
    if(token!==session)return;
    display("手机配对",r.code,"预配置版请核对预填地址，输入上方 8 位数字。手动配置时填 "+appOrigin+"。仅限一次，请勿转发。关闭窗口不会取消配对码。");
    modal.classList.add("pairing");
    $("#pairInfo").hidden=false;
    $("#cancelCode").disabled=false;
    pairing={ticket:r.ticket,deadline:started+600000,next:0,request:0,timer:setInterval(tickPairing,1000)};
    tickPairing();
  }finally{$("#pair").disabled=false}
});
function rowState(row,meta,item){
  row.dataset.read=String(item.read);
  row.querySelector("small").textContent=(item.starred?"★ 已收藏 · ":"")+(item.read?"已读":"未读")+" · "+meta;
  row.hidden=(mode==="starred"&&!item.starred)||(mode==="unread"&&item.read);
}
function readingActions(row,meta,item,id,request){
  const read=$("#markRead"),star=$("#star"),msg=$("#saveStatus");
  function draw(){
    rowState(row,meta,item);
    read.textContent=item.read?"标为未读":"标为已读";
    star.textContent=item.starred?"取消收藏":"加入收藏";
    star.setAttribute("aria-pressed",String(item.starred));
    read.disabled=star.disabled=false;
  }
  draw();msg.textContent="";$("#readingActions").hidden=false;
  async function change(key){
    read.disabled=star.disabled=true;msg.textContent="正在保存…";
    try{
      const result=await api("/admin/items/"+item.id+"/state",{[key]:!item[key]});
      if(id!==version)return;
      Object.assign(item,result);
      rowState(row,meta,item);
      if(!$("#articles button:not([hidden])"))$("#status").textContent=cursor?"本页已无匹配内容，可继续加载":"没有找到内容";
      else if(!row.hidden)$("#status").textContent=listStatus;
      if(request!==detailRequest||!modal.open)return;
      draw();msg.textContent="已保存到拾页";
    }catch(err){
      if(request!==detailRequest||!modal.open)return;
      msg.textContent="未确认保存，请关闭后重新打开核对。";
    }
  }
  read.onclick=()=>change("read");star.onclick=()=>change("starred");
}
function platformLink(box,s){
  if(!s.platform_url?.startsWith("https://"))return;
  const link=document.createElement("a");
  link.href=s.platform_url;link.target="_blank";link.rel="noopener noreferrer";
  link.textContent="查看原平台 ↗";box.append(link);
}
function retryLabel(s){
  const due=s.next_retry??s.due;
  if(s.quota_blocked)return due?"配额已满，最早 "+sourceTime(due)+" 可重试":"请先检查账号配额";
  if(s.automatic===false)return "未启用定时抓取，请手动刷新";
  return due>Date.now()/1000?"最早 "+sourceTime(due)+" 重试":"等待自动重试";
}
function showSourceIssue(s){
  const box=$("#sourceIssue");
  box.replaceChildren();
  box.hidden=(!s?.failures&&s?.status!=="pending")||s?.manual_import;
  if(box.hidden)return;
  const title=document.createElement("b"),note=document.createElement("p");
  title.textContent=s.name+(s.status==="pending"?" · 待验证":" · 连续 "+s.failures+" 次更新失败");
  note.textContent=(s.last_success?"上次成功 "+sourceTime(s.last_success):"尚未更新成功")+"。"+retryLabel(s)+"。";
  box.append(title,note);
  platformLink(box,s);
}
let listStatus="";
async function load(more=false){
  if(!more){version++;detailRequest++;cursor="";submittedQuery=$("#query").value.trim();$("#articles").replaceChildren();showSourceIssue(null);$("#status").textContent=""}
  const id=version, source=$("#source").value, s=sources.find(x=>String(x.id)===source);
  $("#more").hidden=true;
  const params=new URLSearchParams({source,q:submittedQuery,cursor,filter:mode});
  let page;
  try{page=await api("/api/v1/items?"+params)}
  catch(err){if(id===version)$("#more").hidden=!cursor;throw err}
  if(id!==version)return;
  const status=page.source_status||s;
  showSourceIssue(status);
  listStatus=status?.failures?"当前显示缓存":s?s.name:mode==="starred"?"收藏包含已暂停来源的文章":sources.length+" 个订阅源 · "+sources.filter(x=>x.failures).length+" 个更新失败";
  $("#status").textContent=page.items.length||$("#articles button:not([hidden])")?listStatus:"没有找到内容";
  for(const item of page.items){
    const row=document.createElement("button"), meta=item.source_name+"   ·   "+(item.published?new Date(item.published*1000).toLocaleString("zh-CN"):"日期不详");
    for(const [tag,value] of [["small",meta],["h3",item.title],["p",item.excerpt]]){
      const el=document.createElement(tag);el.textContent=value;row.append(el);
    }
    rowState(row,meta,item);
    row.onclick=run(async()=>{
      const request=++detailRequest;
      const article=await api("/api/v1/items/"+item.id);
      if(id!==version||request!==detailRequest||modal.open)return;
      display(meta,article.title,article.body,article.url);
        for(const report of privateReader?article.reports||[]:[]){
          const block=document.createElement("details"),summary=document.createElement("summary"),body=document.createElement("div");
          summary.textContent="所属日报 · "+report.title;
          block.append(summary,body);$("#relatedReports").append(block);
          block.ontoggle=async()=>{
            if(!block.open||block.dataset.busy)return;
            block.dataset.busy="1";body.textContent="读取日报…";
            try{
              const full=await api("/api/v1/reports/"+report.id);
              if(!modal.open||request!==detailRequest)return;
              const note=document.createElement("p");
              note.textContent=full.markdown;body.replaceChildren(note);
              for(const entry of full.items){
                const link=document.createElement("details"),heading=document.createElement("summary"),text=document.createElement("p");
                heading.textContent=entry.title+(entry.revision!==entry.batch_revision?"（已更新）":"");
                link.append(heading,text);body.append(link);
                link.ontoggle=async()=>{
                  if(!link.open||request!==detailRequest)return;
                  try{
                    const current=await api("/api/v1/items/"+entry.id);
                    if(request===detailRequest&&modal.open)text.textContent=current.body;
                  }catch{text.textContent="暂时无法读取，请重新展开。"}
                };
              }
            }catch{body.textContent="暂时无法读取，请重新展开。";delete block.dataset.busy}
          };
        }
      readingActions(row,meta,article,id,request);
      if(privateReader&&sources.some(s=>s.id===article.source&&s.url.startsWith("local:manual:"))){
        const withdraw=$("#withdraw");
        withdraw.hidden=false;
        withdraw.onclick=run(async()=>{
          if(!confirm("从拾页撤下《"+article.title+"》？所有设备将无法再从服务器读取此文。不会删除原文件、离线副本或备份。"))return;
          modal.close();
          await api("/admin/notes/"+article.id+"/withdraw",{confirm:true,revision:article.revision});
          clearNotes(true);
          await reloadSources($("#source").value);
        });
      }
    });
    $("#articles").append(row);
  }
  cursor=page.next;$("#more").hidden=!cursor;
  // 定时任务可能在页面打开后恢复。只补读 Hub 的来源信息，不再抓取外站。
  if(s&&status.enabled&&!working&&["last_success","failures","due","error"].some(k=>status[k]!==s[k])){
    const request=sourceRequest,latest=await api("/api/v1/sources");
    if(id===version&&request===sourceRequest&&!working&&latest.sources.some(x=>x.id===s.id&&x.enabled))
      populateSources(latest,source);
  }
}
$("#search").onsubmit=$("#source").onchange=run(()=>load());
for(const button of $("#readingFilters").children)button.onclick=run(()=>{
  selectMode(button.dataset.mode);return load();
});
$("#more").onclick=run(()=>load(true));

let noteProof="",noteVersion=0,batch=null;
function impact(){
  if(!batch)return "";
  const replace=$("#replaceNotes").checked;
  const left=replace?0:batch.omitted;
  const text=batch.summary+"。"+(replace?"撤下 ":"另保留 ")+batch.omitted+
    " 篇，导入后此来源共 "+(batch.size+left)+" 篇可读。";
  $("#impact").textContent=text;
  $("#confirmNotes").textContent=replace?"确认导入并撤下 "+batch.omitted+" 篇":"确认导入";
  return text;
}
$("#replaceNotes").onchange=impact;
function clearNotes(dropFile=false){
  noteProof="";noteVersion++;
  batch=null;$("#impact").textContent="";
  $("#omitted").hidden=true;$("#omitted").open=false;
  $("#omitted summary").textContent=$("#omitted p").textContent="";
  if(dropFile)$("#noteFile").value="";
  $("#previewNotes").disabled=!$("#noteFile").files.length;
  $("#replaceBox").hidden=$("#confirmNotes").hidden=true;
  $("#replaceNotes").checked=false;
  $("#noteList").replaceChildren();$("#noteMessage").textContent="";
}
$("#noteFile").onchange=()=>clearNotes();
$("#notes").ontoggle=()=>{if(!$("#notes").open)clearNotes(true)};
async function uploadNotes(apply){
  if(!privateReader)return;
  const file=$("#noteFile").files[0],msg=$("#noteMessage");
  if(!file)return;
  if(file.size>2000000){msg.textContent="文件过大，请分批导出，每批不超过 2,000,000 字节。";return}
  const replace=$("#replaceNotes").checked;
  if(apply&&(!noteProof||!batch||!confirm(impact()+"\n"+(replace?"撤下后离线副本和备份可能继续保留。\n":"")+"确认让全部配对设备阅读导入的内容？")))return;
  const headers={"Content-Type":"application/xml",Authorization:"Admin "+token};
  if(apply){headers["X-Preview"]=noteProof;headers["X-Import-Mode"]=replace?"replace":"merge"}
  clearNotes();
  const current=noteVersion;
  $("#previewNotes").disabled=true;
  msg.textContent=apply?"正在导入…":"正在核对版本和正文…";
  try{
    const res=await hubRequest("/admin/notes/"+(apply?"apply":"preview"),{
      method:"POST",headers,body:file,redirect:"error"});
    const result=await res.json();
    if(current!==noteVersion)return;
    if(res.status===401){reset();return}
    if(!res.ok){
      msg.textContent=({quota_exceeded:"订阅更新达到账号上限，请查看个人配额。",disabled:"此来源已暂停，请在「管理订阅源」中恢复。",limit:"来源数量已达上限。",
        stale_revision:"文件含旧版或同版本不同内容，请重新导出。",preview_changed:"预览已过期或内容已变化，请重新预览。"
      })[result.error]||"无法读取文件。请使用 FeedBridge 的手动 RSS 快照，最多 50 篇。";
      return;
    }
    if(apply){
      clearNotes(true);
      msg.textContent="已写入 "+result.changed+" 篇，撤下 "+result.hidden+" 篇。";
      selectMode("all");
      $("#query").value="";
      await reloadSources(result.id);
      return;
    }
    noteProof=result.proof;
    const counts=new Map();
    for(const item of result.changes)counts.set(item.action,(counts.get(item.action)||0)+1);
    batch={size:result.changes.length,omitted:result.omitted.length,
      summary:[...counts].map(([action,n])=>action+" "+n+" 篇").join("，")};
    msg.textContent=result.name+" · 本批 "+result.changes.length+" 篇。展开标题核对正文，10 分钟内确认。";
    for(const item of result.changes){
      const box=document.createElement("details"),title=document.createElement("summary"),body=document.createElement("p");
      title.textContent=item.action+" · 第 "+item.revision+" 版 · "+item.title;
      body.textContent=item.body;box.append(title,body);$("#noteList").append(box);
    }
    if(result.omitted.length){
      $("#omitted summary").textContent="查看本批未选中的 "+batch.omitted+" 篇旧笔记";
      $("#omitted p").textContent=result.omitted.join("\n");
      $("#omitted").hidden=$("#replaceBox").hidden=false;
    }
    impact();
    $("#confirmNotes").hidden=false;
  }catch(e){
    if(current===noteVersion)msg.textContent="未能确认结果，请重新加载来源并核对后再试。";
  }finally{
    if(current===noteVersion)$("#previewNotes").disabled=false;
  }
}
$("#previewNotes").onclick=()=>uploadNotes(false);
$("#confirmNotes").onclick=()=>uploadNotes(true);

let sourceRequest=0,working=false,supportsXFilters=false;
function sourceTime(at){
  return at?new Date(at*1000).toLocaleString("zh-CN",{month:"numeric",day:"numeric",hour:"2-digit",minute:"2-digit"}):"尚无记录";
}
function sourceMessage(text,failed=false){
  $("#sourceMessage").setAttribute("role",failed?"alert":"status");
  $("#sourceMessage").textContent=text;
}
function sourceBusy(value){
  working=value;
  for(const field of $("#subscriptions").querySelectorAll("button,input,select"))field.disabled=value;
}
function sourceTask(fn){
  return async event=>{
    event.preventDefault();
    if(working||!token)return;
    const active=token,start=epoch;
    sourceBusy(true);sourceMessage("");
    try{await fn(active)}
    catch(err){if(epoch===start){sourceMessage(err.message,true);$("#sourceMessage").scrollIntoView({block:"nearest"})}}
    finally{if(epoch===start)sourceBusy(false)}
  };
}
async function fetchHistory(s,active){
  let cursor=historyCursors.get(s.id)||"",added=0,pages=0,limit=false,error="";
  historyCursors.delete(s.id);
  try{
    do{
      sourceMessage(cursor?"正在补取 "+s.name+" 第 "+(pages+1)+" 页…":"正在检查 "+s.name+" 的历史分页…");
      const result=await api("/admin/history",{source:s.id,cursor});
      if(active!==token)return;
      if(cursor&&!result.skipped)pages++;
      cursor=result.cursor;added+=result.added;limit=result.limit;
      if(cursor&&pages<5)await new Promise(resolve=>setTimeout(resolve,800));
    }while(cursor&&pages<5&&active===token);
    if(active!==token)return;
    if(cursor)historyCursors.set(s.id,cursor);
  }catch(e){
    error=e.message;
    if(cursor&&active===token&&(e.status===429||e.status===422)){
      historyCursors.set(s.id,cursor);
      error+=" 已保留本页进度，请稍后继续。";
    }
  }
  if(active!==token||!await reloadSources($("#source").value)||active!==token)return;
  const summary=s.name+" · 本次读取 "+pages+" 页，新增 "+added+" 篇。";
  sourceMessage(error?summary+error:limit?summary+"已达到本次补取上限。":
    cursor?summary+"10 分钟内可继续补取。":!pages?"该源未提供可用的同站历史分页。":summary+"本次补取结束。",!!error);
  $("#sourceMessage").scrollIntoView({block:"nearest"});
}
function xOptions(source={}){
  const fields=$("#xFilterOptions").content.firstElementChild.cloneNode(true);
  for(const input of fields.querySelectorAll("input")){
    input.checked=source[input.name]===true;
    input.disabled=working;
  }
  return fields;
}
function xValues(fields){
  return {include_replies:fields.querySelector("[name=include_replies]").checked,
          include_reposts:fields.querySelector("[name=include_reposts]").checked};
}
const newXOptions=xOptions();
$("#newXFilters").append(newXOptions);
function xEditor(s){
  const panel=document.createElement("details"),summary=document.createElement("summary");
  const fields=xOptions(s),save=document.createElement("button");
  panel.className="xEditor";
  summary.textContent="编辑 X 内容范围";
  save.textContent="保存范围";save.disabled=working;
  save.onclick=sourceTask(async active=>{
    await api("/admin/sources/"+s.id+"/edit",{
      kind:"x",url:s.value,name:s.name,label:s.label,version:s.version,...xValues(fields)
    });
    if(active!==token)return;
    await reloadSources($("#source").value);
    if(active===token)sourceMessage("已保存 "+s.name+" 的内容范围。");
  });
  panel.append(summary,fields,save);
  return panel;
}
function renderSources(rows){
  const list=$("#sourceRows");
  list.replaceChildren();
  for(const s of rows){
    const box=document.createElement("section"),info=document.createElement("div"),tools=document.createElement("div");
    box.dataset.id=s.id;
    tools.className="sourceTools";
    const title=document.createElement("b"),desc=document.createElement("p");
    title.textContent=s.name+" · "+s.count+" 篇";
    const state=!s.enabled?"已暂停":s.category==="agent"?"任务投递":s.manual_import?"手动导入":s.status==="pending"?"待验证":s.failures?"更新失败":"已订阅";
    desc.textContent=state+" · "+(s.status==="pending"?retryLabel(s):s.last_success?"上次成功 "+sourceTime(s.last_success):"尚未更新");
    info.append(title,desc);
    if(s.kind==="x"&&s.x_partial===true){
      const warning=document.createElement("p");
      warning.className="issue";warning.textContent="本次可能缺少回复或转发";
      info.append(warning);
    }
    if(s.failures&&s.enabled&&!s.manual_import){
      const issue=document.createElement("p");
      issue.className="issue";
      issue.textContent="连续失败 "+s.failures+" 次（"+s.error+"），"+retryLabel(s)+(s.count?"。已保留缓存。":"。暂无缓存。");
      info.append(issue);
      platformLink(info,s);
    }
    function action(label,fn){
      const button=document.createElement("button");
      button.textContent=label;button.disabled=working;button.onclick=sourceTask(fn);
      button.setAttribute("aria-label",label+" "+s.name);tools.append(button);
    }
    if(s.enabled&&s.kind==="rss"&&!s.archived)
      action(historyCursors.has(s.id)?"继续补取":"补取往期",active=>fetchHistory(s,active));
    if(s.enabled&&!s.manual_import&&s.category!=="agent")action("更新",async active=>{
      sourceMessage("正在更新 "+s.name+"…");
      let result=await api("/admin/refresh",{source:s.id});
      for(let i=0;i<20&&result.running;i++){
        await new Promise(resolve=>setTimeout(resolve,1000));
        if(active!==token)return;
        result=await api("/admin/sync");
      }
      if(active!==token)return;
      const rows=await reloadSources($("#source").value);
      if(active!==token||!rows)return;
      const current=rows.find(row=>row.id===s.id);
      if(result.running||!current)sourceMessage("后台仍在更新，请稍后刷新状态。");
      else if(current.failures)sourceMessage(s.name+" 更新失败，最早 "+sourceTime(current.due)+" 重试。",true);
      else sourceMessage(s.name+" 已更新，共 "+current.count+" 篇。");
      $("#sourceMessage").scrollIntoView({block:"nearest"});
    });
    action(s.enabled?"暂停":"恢复",async active=>{
      if(s.enabled&&!confirm("暂停「"+s.name+"」？所有配对设备都会生效，保留原有内容和收藏。"))return;
      await api("/admin/sources/"+s.id,{enabled:!s.enabled});
      if(active!==token)return;
      await reloadSources($("#source").value);
      if(active===token)sourceMessage((s.enabled?"已暂停 ":"已恢复 ")+s.name);
    });
    box.append(info,tools);
    if(supportsXFilters&&s.kind==="x"&&!s.read_only&&!s.archived)box.append(xEditor(s));
    list.append(box);
  }
}
function sourceKind(){
  const kind=$("#kind").value,address=$("#sourceAddress");
  const hint={rss:"公开订阅地址",youtube:"频道 ID（UC 开头）",bili_video:"用户 UID",weibo:"用户 UID",telegram:"公开频道用户名",x:"公开用户名"};
  $("#newXFilters").hidden=!supportsXFilters||kind!=="x";
  $("#addressLabel").textContent=hint[kind];
  address.type=kind==="rss"?"url":"text";address.value="";
  address.placeholder=kind==="rss"?"https://…":hint[kind];
}
function showSourceForm(show){
  $("#addSource").hidden=!show;$("#showAdd").setAttribute("aria-expanded",String(show));
  $("#showAdd").textContent=show?"取消添加":"添加订阅";
  if(!show){$("#addSource").reset();sourceKind()}
}
$("#kind").onchange=sourceKind;
$("#showAdd").onclick=()=>{showSourceForm($("#addSource").hidden);sourceMessage("")};
$("#checkSources").onclick=sourceTask(async active=>{
  await reloadSources($("#source").value);
  if(token===active)sourceMessage("已读取 NAS 上的最新状态。");
});
$("#addSource").onsubmit=sourceTask(async active=>{
  const name=$("#sourceName").value.trim(),url=$("#sourceAddress").value.trim(),kind=$("#kind").value;
  if(!name||!url)throw Error("请填写名称和来源。");
  sourceMessage("正在验证 "+name+"…");
  const filters=kind==="x"&&supportsXFilters?xValues(newXOptions):{};
  const result=await api("/admin/sources",{kind,name,url,...filters});
  if(token!==active)return;
  showSourceForm(false);$("#query").value="";selectMode("all");
  await reloadSources(result.id);
  if(active===token)sourceMessage("已添加 "+name+"，下方已切换到该来源。");
});

window.ShiyeGrants.bind(api);
document.addEventListener("visibilitychange",async()=>{
  if(!token)return;
  // 后台标签可能错过切换通知。核对同一身份后才重新展示。
  if(document.hidden){document.body.hidden=true;return}
  try{
    if(!deadline)await restore();
    else if(Date.now()>=deadline)reset();
  }catch(err){showError(err)}
  finally{if(!document.hidden)document.body.hidden=false}
});
(async()=>{
  const button=$("#login button");button.disabled=true;
  try{if(await restore())await enterDesk()}
  catch(e){$("#error").textContent=e.message}
  finally{button.disabled=false}
})();
