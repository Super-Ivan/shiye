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
  const resources=[
    ["sources","启用订阅",100],
    ["items","入库文章",200000],
    ["mib","已用空间 (MiB)",4096],
    ["fetches","每小时抓取",3600]
  ];
  function quotaPanel(quota,save){
    const {used,limits,blocked,reset_at,total_sources,source_cap}=quota;
    const full=new Set(quota.full||[]),rows=resources.map(([key,name])=>[key,name,used[key],limits[key]]);
    if(Number.isInteger(total_sources)&&Number.isInteger(source_cap)){
      rows.splice(1,0,["total_sources","来源总名额",total_sources,source_cap]);
    }
    for(const [key,,count,cap] of rows)if(count>=cap)full.add(key);
    const panel=document.createElement(save?"details":"div");
    if(save){
      panel.className="limits";
      const summary=document.createElement("summary");
      summary.textContent=blocked||full.size?"查看与调整配额 · 已达上限":"查看与调整配额";
      if(blocked||full.size)summary.className="quotaWarning";
      panel.append(summary);
    }
    const grid=document.createElement("div");
    grid.className="quotaGrid";panel.append(grid);
    for(const [key,name,count,cap] of rows){
      const cell=document.createElement("div"),value=document.createElement("b"),bar=document.createElement("meter");
      cell.append(name,value,bar);
      value.textContent=count.toLocaleString("zh-CN")+" / "+cap.toLocaleString("zh-CN");
      bar.max=cap;bar.value=count;bar.setAttribute("aria-label",name);
      if(full.has(key))value.className="quotaWarning";
      grid.append(cell);
    }
    const note=document.createElement("p");
    note.textContent="暂停或归档可释放启用名额，仍占来源总名额。历史文章和收藏保留，空间按库内已用页计算。";
    panel.append(note);
    function warn(text){
      const message=document.createElement("p");message.className="quotaWarning";
      message.textContent=text;panel.append(message);
    }
    if(full.has("total_sources"))warn("来源总名额已满，无法增加新来源。可恢复已有来源，或先导出数据并联系管理员。");
    else if(full.has("sources"))warn("启用订阅已满。请暂停不用的订阅，或联系管理员调整。");
    if(full.has("items")||full.has("mib"))
      warn("文章或空间已满，新内容可能无法保存。请先导出数据，再联系管理员调整配额。");
    if(full.has("fetches")){
      const when=reset_at>Date.now()/1000?"，约 "+new Date(reset_at*1000).toLocaleTimeString("zh-CN")+" 开始释放抓取额度":"";
      warn("最近一小时抓取已达上限"+when+"。请稍后再试。");
    }
    if(blocked||full.size)note.textContent+="已保存的数据仍可阅读和导出。";
    if(save){
      const form=document.createElement("form"),inputs=document.createElement("div");
      const fields={},apply=document.createElement("button"),help=document.createElement("p");
      form.method="post";inputs.className="quotaGrid";
      help.textContent="降低配额不会删除已有内容，达到上限可能影响新增订阅和更新。";
      for(const [key,name,max] of resources){
        const label=document.createElement("label"),input=document.createElement("input");
        input.type="number";input.inputMode="numeric";input.min="1";input.max=max;
        input.required=true;input.name=key;input.value=limits[key];fields[key]=input;
        label.append(name,input);inputs.append(label);
      }
      apply.textContent="保存配额";
      form.append(help,inputs,apply);panel.append(form);
      form.onsubmit=save(()=>Object.fromEntries(resources.map(([key])=>[key,fields[key].valueAsNumber])));
    }
    return panel;
  }

  function hide(){
    clearTimeout(hideTimer);shown=null;
    result.hidden=true;code.textContent=message.textContent=byId("inviteReference").textContent="";
  }
  const networks=byId("httpNetworks"),rows=byId("httpList"),add=byId("httpNew");
  function clearNetworks(){
    networks.hidden=true;networks.open=false;rows.replaceChildren();
    byId("httpBase").textContent=byId("httpFeedback").textContent="";
    add.onsubmit=null;add.reset();
  }
  function networkEditor(config,api){
    if(!config){clearNetworks();return}
    const {base,networks:previous}=config,note=byId("httpFeedback");
    const start=generation;
    byId("httpBase").textContent=base;
    networks.hidden=false;rows.replaceChildren();add.reset();
    async function save(next){
      const fields=networks.querySelectorAll("button,input");
      for(const field of fields)field.disabled=true;
      note.textContent="正在保存…";
      try{
        const saved=await api("/admin/accounts/http-networks",{base,previous,networks:next});
        if(start!==generation)return;
        networkEditor(saved,api);note.textContent="已保存，新请求立即生效。";
      }catch(error){
        if(start===generation)note.textContent=error.message;
      }finally{for(const field of fields)field.disabled=false}
    }
    previous.forEach((value,i)=>{
      const form=document.createElement("form"),label=document.createElement("label");
      const input=document.createElement("input"),tools=document.createElement("div");
      const edit=document.createElement("button"),remove=document.createElement("button");
      form.method="post";label.append("附加网段 "+(i+1),input);input.required=true;
      input.maxLength=18;input.value=value;input.spellcheck=false;
      tools.className="sourceTools";edit.textContent="保存修改";
      remove.type="button";remove.className="danger";remove.textContent="移除";
      form.onsubmit=e=>{e.preventDefault();save(previous.map((v,n)=>n===i?input.value.trim():v))};
      remove.onclick=()=>{
        if(confirm("移除 "+value+"？该网段将无法再通过 HTTP 直连。"))save(previous.filter((_,n)=>n!==i));
      };
      tools.append(edit,remove);form.append(label,tools);rows.append(form);
    });
    add.onsubmit=e=>{e.preventDefault();save([...previous,byId("httpValue").value.trim()])};
  }
  const catalog=byId("discovery"),items=byId("discoveryList"),note=byId("discoveryNote");
  const saveCatalog=byId("discoverySave"),defaults=byId("discoveryDefault");
  function catalogEditor(config,api){
    if(!catalog)return;
    items.replaceChildren();note.textContent="";
    saveCatalog.onclick=defaults.onclick=null;
    saveCatalog.disabled=defaults.disabled=false;
    catalog.hidden=!config;
    if(!config){catalog.open=false;return}
    const {entries,ids,revision}=config,start=generation;
    const selected=()=>Array.from(items.querySelectorAll("input:checked"),input=>input.value);
    function changed(){
      note.textContent="已选 "+selected().length+" / "+entries.length+"，尚未保存。";
    }
    function draw(order){
      items.replaceChildren();
      const enabled=new Set(order),all=new Map(entries.map(entry=>[entry.id,entry]));
      for(const id of new Set([...order,...all.keys()])){
        const entry=all.get(id);
        if(!entry)continue;
        const row=document.createElement("div"),label=document.createElement("label");
        const input=document.createElement("input"),name=document.createElement("span"),meta=document.createElement("small");
        input.type="checkbox";input.checked=enabled.has(id);input.value=id;input.onchange=changed;
        name.textContent=entry.name;meta.textContent=entry.platform+" · "+entry.category;
        name.append(meta);label.append(input,name);row.append(label);
        for(const up of [true,false]){
          const button=document.createElement("button");
          button.type="button";button.textContent=up?"↑":"↓";
          button.setAttribute("aria-label",(up?"上移":"下移")+entry.name);
          button.onclick=()=>{
            const other=up?row.previousElementSibling:row.nextElementSibling;
            if(!other)return;
            items.insertBefore(up?row:other,up?other:row);
            button.focus();button.scrollIntoView({block:"nearest"});changed();
          };
          row.append(button);
        }
        items.append(row);
      }
    }
    draw(ids);
    defaults.onclick=()=>{draw(entries.map(entry=>entry.id));items.scrollTop=0;changed()};
    saveCatalog.onclick=async()=>{
      const next=selected();
      if(!next.length&&!confirm("清空公开目录？所有阅读账号的「发现」将不再展示来源。已有订阅不受影响。"))return;
      const controls=catalog.querySelectorAll("button,input");
      for(const field of controls)field.disabled=true;
      note.textContent="正在保存…";
      try{
        const saved=await api("/admin/accounts/discovery/catalog",{ids:next,revision});
        if(start!==generation)return;
        catalogEditor(saved,api);note.textContent="已保存，共展示 "+saved.ids.length+" 个来源。";
      }catch(error){
        if(start===generation)note.textContent=error.message;
      }finally{
        if(start===generation)for(const field of controls)field.disabled=false;
      }
    };
  }
  function reset(){
    catalogEditor();
    clearNetworks();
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

  function render({accounts,registration,invitations=[],http_networks,discovery},{api,refresh,showError}){
    const mode={closed:"已关闭自助注册",invite:"仅限邀请码注册",open:"开放注册"}[registration];
    if(!mode){reset();networkEditor(http_networks,api);catalogEditor(discovery,api);return}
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
    networkEditor(http_networks,api);
    catalogEditor(discovery,api);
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
  return {render,reset,formatUsage,quotaPanel};
})();

// 授权页面只保留可公开给当前用户的行数据。密钥只存在于本次返回和限时展示节点。
window.ShiyeGrants=(()=>{
  const el=id=>document.getElementById(id);
  const panel=el("grants"),form=el("grantForm"),result=el("grantResult"),config=el("grantConfig");
  const list=el("grantList"),note=el("grantNote"),create=el("grantNew"),fields=el("grantFields");
  let generation=0,timer,selected,endpoint="",connection,api;
  let available=false,management=false,deliveryControls=false,instructions="",profileText="";
  const actions={
    create:["创建授权","仅将投递配置交给可信助手。改密、停用或注销账号会撤销授权。"],
    rotate:["更换密钥","旧密钥立即失效。请将新配置交给助手，并核对桌面展示开关。"],
    pause:["暂停投递","暂停接收新投递，保留历史和密钥。恢复后可继续使用原密钥。暂停期间未送达的批次需在发送端复核。"],
    resume:["恢复投递","助手可继续使用原密钥。暂停期间未送达的批次需在发送端复核。如密钥已泄露，请撤销授权。"],
    reauthorize:["重新授权","为原栏目签发新密钥，保留历史文章。旧密钥永久失效，请在发送端更新配置并复核未送达的批次。"],
    reminder:["设置提醒","超过所选时间没有收到新文章，此页会显示超期提醒。"],
    revoke:["撤销授权","立即停止此任务的新投递并关闭桌面展示。已有文章保留，离线副本不会被远程删除。"],
    widget_on:["允许桌面展示","桌面组件会展示此任务的私人标题或简讯，旁人可能看到。"],
    widget_off:["关闭桌面展示","不影响接收新投递。已下载的副本可能保留至设备下次同步。"]
  };
  function message(text="",error=false){
    note.setAttribute("role",error?"alert":"status");note.textContent=text;
  }
  function hide(){
    clearTimeout(timer);result.hidden=true;config.textContent="";profileText="";
    connection=null;instructions="";el("grantAgentCopy").hidden=el("grantHub").hidden=true;
  }
  function cancel(){
    form.hidden=true;form.reset();selected=null;
    el("grantTitle").textContent=el("grantWarning").textContent="";
  }
  function clear(){
    generation++;hide();cancel();message();
    endpoint="";available=management=false;create.disabled=true;list.replaceChildren();el("grantRoutes").textContent="";
    el("grantOverview").hidden=el("grantSite").hidden=true;el("grantChannels").replaceChildren();
  }
  function reset(){clear();panel.open=false;panel.hidden=true}
  function edit(action,row,section){
    hide();cancel();message();
    const adding=action==="create";
    selected={action,id:row?.id,siteId:row?.siteId,section};
    fields.hidden=!adding;
    for(const input of fields.querySelectorAll("input"))input.disabled=!adding;
    el("grantTitle").textContent=adding?"新建个人栏目":row.name+" · "+row.agent+" / "+row.task;
    el("grantWarning").textContent=actions[action][1];
    if(action==="reauthorize"&&deliveryControls)el("grantWarning").textContent+=" 恢复原桌面设置，曾允许展示时历史标题也可能显示。";
    if(action==="revoke"&&management)el("grantWarning").textContent=
      "撤销「"+row.name+"」后，当前密钥永久失效，助手无法继续投递，桌面展示关闭。历史文章和离线副本保留。若只是临时停收，建议暂停投递。";
    el("grantReminder").hidden=action!=="reminder";
    if(action==="reminder")el("grantHours").value=String(row.remind_hours??48);
    el("grantSubmit").textContent=actions[action][0];
    form.hidden=false;
    el(adding?"grantName":action==="reminder"?"grantHours":"grantPassword").focus();
  }
  function render({id,name,agent,task,active,widget,state,remind_hours,article_count,last_delivery,overdue,source_enabled,source_id},site=false){
    const section=document.createElement("section"),title=document.createElement("b");
    const meta=document.createElement("small"),tools=document.createElement("div");
    title.textContent=name;
    const siteId=site&&deliveryControls&&Number.isSafeInteger(source_id)&&source_id>0?source_id:null;
    const details=[(site?"站点 · ":"个人 · ")+agent+" / "+task];
    if(siteId)details.push(widget?"可在桌面显示":"桌面不显示");
    const status=management?state:active?"active":"revoked";
    if(!site){
      if(status==="revoked")details.push("已撤销");
      else{
        if(management)details.push(status==="paused"?"投递已暂停":"授权有效");
        details.push(widget?"可在桌面显示":"桌面不显示");
      }
    }
    if(management&&(site||last_delivery||article_count||!source_enabled))
      details.push(source_enabled?"来源已启用":"来源已停用");
    meta.textContent=details.join(" · ");
    section.append(title,meta);
    if(management){
      if(overdue){
        const warning=document.createElement("b");
        warning.className="overdue";warning.textContent="投递超期";section.prepend(warning);
      }
      const stats=document.createElement("small");
      stats.textContent=article_count+" 篇 · "+(last_delivery?
        "上次收到 "+new Date(last_delivery*1000).toLocaleString("zh-CN",{hour12:false}):"暂无收件时间");
      if(site||status!=="revoked")stats.textContent+=" · "+(remind_hours?remind_hours+" 小时提醒":"提醒已关闭");
      section.append(stats);
    }
    if(site&&!siteId)return section;
    const controls=[];
    if(site)controls.push(widget?"widget_off":"widget_on","reminder");
    else if(status==="active"){
      if(management)controls.push("pause");
      controls.push(widget?"widget_off":"widget_on");
      if(available)controls.push("rotate");
    }else if(status==="paused"){
      controls.push("resume");
      if(deliveryControls)controls.push(widget?"widget_off":"widget_on");
    }
    else if(status==="revoked"&&management&&available)controls.push("reauthorize");
    if(!site&&(status==="active"||status==="paused")){
      if(management)controls.push("reminder");
      controls.push("revoke");
    }
    if(controls.length){
      tools.className="sourceTools";
      for(const action of controls){
        const button=document.createElement("button");
        button.textContent=actions[action][0];
        if(action==="revoke")button.className="danger";
        button.onclick=()=>edit(action,{id,siteId,name,agent,task,remind_hours},section);tools.append(button);
      }
      section.append(tools);
    }
    return section;
  }
  function busy(value){
    create.disabled=value||!available;
    for(const button of panel.querySelectorAll("#grantList button,#grantForm button"))button.disabled=value;
  }
  // 复制配置后转到别的页面，避免再回本页时凭据仍然可见。
  document.addEventListener("visibilitychange",()=>{
    if(document.hidden){hide();el("grantPassword").value=""}
  });
  panel.ontoggle=async()=>{
    clear();
    if(panel.hidden||!panel.open)return;
    const id=generation;
    message("正在读取授权…");
    try{
      const data=await api("/admin/grants");
      if(id!==generation||!panel.open)return;
      endpoint=data.endpoint;
      available=data.delivery_mode!=="unavailable";
      management=data.management===true;
      el("grantOverview").hidden=!management;
      deliveryControls=management&&data.delivery_controls===true;
      if(management&&!deliveryControls&&data.site_channels?.length){
        el("grantChannels").replaceChildren(...data.site_channels.map(row=>render(row,true)));
        el("grantSite").hidden=false;
      }
      el("grantRoutes").textContent=!available?"当前线路无法投递，暂不能签发新密钥。已有授权仍可撤销。":
        data.delivery_mode==="remote"||(!data.delivery_mode&&data.remote_origin)?
        "本站支持加密公网投递。请将配置私下交给可信助手。":
        "本次生成内网投递地址，请将配置私下交给能连接该地址的助手。";
      const cards=data.grants.map(row=>({row,site:false}));
      if(deliveryControls)for(const row of data.site_channels||[])cards.push({row,site:true});
      cards.sort((a,b)=>(b.row.last_delivery||0)-(a.row.last_delivery||0));
      list.replaceChildren(...cards.map(({row,site})=>render(row,site)));
      message(cards.length?"":"还没有投递授权。");
      busy(false);
    }catch(e){
      if(id!==generation)return;
      if(e.status===403){reset();return}
      message(e.message,true);
    }
  };
  function prepareGrant(row){
    const {id:grant,agent,task,key,kit_sha256:digest,delivery_mode:mode,connection:c}=row;
    const profile=JSON.stringify({kind:"shiye-personal-v1",endpoint,grant,agent,task,key});
    if(!endpoint||!key)throw Error("未取得完整配置，请重新展开列表并更换密钥。");
    if(mode===undefined){
      // 旧站点没有本站工具包，仍支持手动保存原有配置。
      if(c?.format==="shiye-1"&&c.origin+"/inbox/v1/submit"===endpoint&&c.certificate&&c.sha256)
        connection={format:c.format,origin:c.origin,certificate:c.certificate,sha256:c.sha256,
                    remote_origin:c.remote_origin,remote_backup:c.remote_backup};
    }else{
      const invalid=Error("投递配置与线路不匹配，请核对站点后更换密钥。");
      const remote=mode==="remote",hex=/^[a-f0-9]{64}$/;
      if(!c||c.format!=="shiye-1"||row.endpoint!==c.origin+"/inbox/v1/submit"||
          ![grant,key,digest].every(v=>typeof v==="string")||
          !hex.test(digest)||!hex.test(key)||!/^[a-f0-9]{32}$/.test(grant)||
          ![agent,task].every(v=>typeof v==="string"&&/^[a-z][a-z0-9_-]{0,47}$/.test(v)))throw invalid;
      let site;
      try{site=new URL(c.origin)}catch{throw invalid}
      const plain=site.protocol==="http:";
      if((site.origin!==c.origin&&!(mode==="lan"&&c.origin===site.origin+(plain?":80":":443")))||
          site.port==="0"||(!plain&&site.protocol!=="https:"))throw invalid;
      if(remote){
        if(plain||c.remote_origin!==c.origin||site.hostname.length>253||
           !/^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/.test(site.hostname))throw invalid;
      }else if(mode!=="lan"||c.remote_origin||!/^(?:10\.|172\.(?:1[6-9]|2\d|3[01])\.|192\.168\.|127\.0\.0\.1$)/.test(site.hostname)||
               !/^\d+\.\d+\.\d+\.\d+$/.test(site.hostname))throw invalid;
      if(plain&&(c.certificate||c.sha256))throw invalid;
      if(!plain&&(typeof c.certificate!=="string"||!/^[A-Za-z0-9+/]+={0,2}$/.test(c.certificate)||
          typeof c.sha256!=="string"||!hex.test(c.sha256)))throw invalid;
      connection={format:c.format,origin:c.origin,certificate:plain?"":c.certificate,sha256:plain?"":c.sha256};
      if(remote)connection.remote_origin=c.origin;
      const folder="../shiye-private/"+grant+"/";
      const trust=plain?"只在可信内网使用明文 HTTP。":remote?"":"用 hub.json 中的 certificate（Base64 DER）核验证书。";
      instructions="请用 Python 3.11+ 接入拾页个人投递。保存以下配置到 "+folder+
        "，仅本人可读写（Linux 文件权限 600），不要公开或转发密钥。\ngrant.json\n"+profile+
        "\nhub.json\n"+JSON.stringify(connection)+"\n下载本站工具包 "+c.origin+
        "/api/v1/agent-kit.zip ，不携带密钥或登录信息，不跟随重定向。"+trust+
        "解压前核对 ZIP 的 SHA-256 为 "+digest+"，不符即停止。解压后在工具目录阅读 README.md。\n"+
        "按 sample.json 在配置目录生成 report.json，agent_id="+agent+"，task_id="+task+
        "。每批使用唯一 batch_id，重试不改原批次。先用虚构内容试投并反馈回执。\n"+
        (remote?"公网使用 --remote，实际请求 "+c.origin+"/api/v1/deliver，勿直接向公网提交明文。\n":"")+
        "python -B agent_sender.py "+(remote?"--remote ":"")+"--personal-profile "+folder+"grant.json --hub-config "+
        folder+"hub.json --queue "+folder+"daily.sqlite --input "+folder+"report.json";
    }
    config.textContent=profile;profileText=profile;
    el("grantHub").hidden=!connection;
    el("grantAgentCopy").hidden=!instructions;
  }
  form.onsubmit=async event=>{
    event.preventDefault();
    if(!selected||panel.hidden||!panel.open||el("grantSubmit").disabled)return;
    const id=generation,{action,id:key,siteId,section}=selected,adding=action==="create";
    const password=el("grantPassword").value;
    el("grantPassword").value="";
    const data=adding?{agent:el("grantAgent").value.trim(),task:el("grantTask").value.trim(),
      name:el("grantName").value.trim(),password}:{action,password};
    if(action==="reminder")data.hours=Number(el("grantHours").value);
    if(adding&&(!data.name||![data.agent,data.task].every(value=>/^[a-z][a-z0-9_-]{0,47}$/.test(value)))){
      message("请输入栏目名称和有效的助手、任务标识。",true);return;
    }
    busy(true);message("正在保存…");
    try{
      const row=await api(siteId?"/admin/site-channels/"+siteId:"/admin/grants"+(adding?"":"/"+encodeURIComponent(key)),data);
      if(id!==generation||!panel.open)return;
      cancel();
      const node=render(row,!!siteId);
      if(section)section.replaceWith(node);else list.prepend(node);
      message("已保存。");
      if(adding||action==="rotate"||action==="reauthorize"){
        endpoint=row.endpoint||endpoint;
        prepareGrant(row);
        if(document.hidden){hide();message("已保存。如需新配置，请更换密钥。");return}
        result.hidden=false;timer=setTimeout(hide,60000);
        el(instructions?"grantAgentCopy":"grantCopy").focus();
      }
    }catch(e){if(id===generation)message(e.message,true)}
    finally{if(id===generation)busy(false)}
  };
  create.onclick=()=>edit("create");
  el("grantCancel").onclick=()=>{cancel();message()};
  el("grantHide").onclick=()=>{hide();message()};
  el("grantHub").onclick=()=>{
    if(!connection||result.hidden)return;
    const a=document.createElement("a");
    const url=URL.createObjectURL(new Blob([JSON.stringify(connection)],{type:"application/json"}));
    a.href=url;a.download="hub.json";a.click();
    setTimeout(()=>URL.revokeObjectURL(url),60000);
  };
  async function copy(value){
    const saved=config.textContent,id=generation;
    let manual=false;
    if(result.hidden||!value)return;
    try{
      if(navigator.clipboard)await navigator.clipboard.writeText(value);
      else{
        config.textContent=value;
        config.focus();window.getSelection().selectAllChildren(config);
        if(!document.execCommand("copy"))throw Error();
      }
      if(id===generation&&!result.hidden&&(config.textContent===saved||config.textContent===value))
        message(value===instructions?"已复制接入说明和投递配置。":"已复制投递配置。");
    }catch{
      if(id===generation&&!result.hidden&&value===instructions){
        manual=true;config.textContent=value;config.focus();window.getSelection().selectAllChildren(config);
        message("已选中完整说明，请手动复制。",true);
      }else if(id===generation&&!result.hidden)message("复制失败，请手动保存配置。",true);
    }finally{
      if(!manual&&!result.hidden&&config.textContent===value)config.textContent=saved;
    }
  }
  el("grantCopy").onclick=()=>copy(profileText);
  el("grantAgentCopy").onclick=()=>copy(instructions);
  return {reset,bind:client=>{api=client}};
})();
