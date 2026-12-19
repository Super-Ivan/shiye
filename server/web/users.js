"use strict";
window.ShiyeUsers=(()=>{
  const byId=id=>document.getElementById(id);
  const overview=byId("userOverview"),panel=byId("invitePanel"),list=byId("inviteList");
  const create=byId("inviteNew"),result=byId("inviteResult"),code=byId("inviteCode"),message=byId("inviteMessage");
  const fields=["sources","items","devices","bytes"];
  let generation=0,shown=null,hideTimer,expiryTimer;

  function formatUsage(usage){
    if(!usage||!fields.every(key=>Number.isFinite(usage[key])))return "";
    const {sources,items,devices,bytes}=usage;
    const units=["B","KiB","MiB","GiB","TiB"];
    let size=bytes,i=0;
    while(size>=1024&&i<units.length-1){size/=1024;i++}
    return [sources+" 个订阅源",items+" 篇文章",devices+" 台设备","数据库 "+size.toLocaleString("zh-CN",{maximumFractionDigits:1})+" "+units[i]].join(" · ");
  }
  function hide(){
    clearTimeout(hideTimer);shown=null;
    result.hidden=true;code.textContent=message.textContent=byId("inviteReference").textContent="";
  }
  function reset(){
    generation++;
    clearTimeout(expiryTimer);hide();
    overview.hidden=panel.hidden=true;
    overview.replaceChildren();list.replaceChildren();
    create.onclick=null;create.disabled=false;
  }
  byId("inviteHide").onclick=hide;
  byId("inviteCopy").onclick=async()=>{
    const id=shown;
    if(id===null)return;
    try{
      if(navigator.clipboard)await navigator.clipboard.writeText(code.textContent);
      else{
        // 内网 HTTP 没有 Clipboard API，复制失败时保留选区供手动复制。
        code.focus();window.getSelection().selectAllChildren(code);
        if(!document.execCommand("copy"))throw Error();
      }
      if(id===shown)message.textContent="已复制邀请码。";
    }catch{
      if(id===shown)message.textContent="请选中上方邀请码，手动复制。";
    }
  };

  function render({accounts,registration,invitations=[]},{api,refresh,showError}){
    const mode={closed:"已关闭自助注册",invite:"仅限邀请码注册",open:"开放注册"}[registration];
    if(!mode){reset();return}
    const count=accounts.filter(a=>a.enabled).length;
    overview.textContent=mode+" · "+accounts.length+" 个阅读账号，已启用 "+count+" 个";
    if(accounts.length&&accounts.every(a=>a.usage)){
      const total={};
      for(const key of fields)total[key]=accounts.reduce((sum,a)=>sum+a.usage[key],0);
      const line=document.createElement("div");
      line.textContent=formatUsage(total);overview.append(line);
    }
    overview.hidden=false;
    const start=++generation;
    const allow=registration==="invite";
    byId("inviteCreate").hidden=!allow;
    create.disabled=false;
    create.onclick=allow?()=>update():null;

    async function update(id){
      if(start!==generation||create.disabled)return;
      const revoke=id!==undefined;
      if(revoke&&!confirm("撤销邀请 "+id+"？该邀请码将立即失效。"))return;
      for(const button of [create,...list.querySelectorAll("button")])button.disabled=true;
      try{
        const path="/admin/invitations"+(revoke?"/"+encodeURIComponent(id):"");
        const data=await api(path,revoke?{revoke:true}:{});
        if(start!==generation)return;
        if(revoke){
          invitations=invitations.filter(item=>item.id!==id);
        }else{
          hide();
          byId("inviteReference").textContent="邀请编号 "+data.id;
          shown=data.id;code.textContent=data.code;result.hidden=false;
          hideTimer=setTimeout(hide,60000);
          invitations=[{id:data.id,expires:data.expires},...invitations];
        }
        renderList();
        await refresh();
      }catch(err){if(start===generation)showError(err)}
      finally{
        if(start===generation)for(const button of [create,...list.querySelectorAll("button")])button.disabled=false;
      }
    }
    function renderList(){
      clearTimeout(expiryTimer);
      const now=Date.now();
      const active=invitations.filter(item=>item.expires*1000>now);
      if(!allow||!active.some(item=>item.id===shown))hide();
      panel.hidden=!allow&&!active.length;
      list.textContent=active.length?"":"暂无待使用的邀请。";
      for(const {id,expires} of active){
        const row=document.createElement("div"),label=document.createElement("span"),button=document.createElement("button");
        const when=new Date(expires*1000).toLocaleString("zh-CN",{dateStyle:"medium",timeStyle:"short"});
        label.textContent="邀请编号 "+id+" · "+when+" 到期";
        button.type="button";button.textContent="撤销邀请";
        button.setAttribute("aria-label","撤销邀请 "+id);
        button.onclick=()=>update(id);
        row.append(label,button);list.append(row);
      }
      if(active.length)expiryTimer=setTimeout(renderList,Math.min(...active.map(item=>item.expires*1000))-now);
    }
    renderList();
  }
  return {render,reset,formatUsage};
})();
