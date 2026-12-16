"use strict";
const $=s=>document.querySelector(s);
let key="",items=[],version=0,expiry,offset=0,current=null,renew;
function forgetArticle(){
  current=null;
  for(const id of ["#source","article h1","#copy"])$(id).replaceChildren();
  $("#origin").removeAttribute("href");$("#origin").hidden=true;
  $("article").hidden=true;
}
function clear(message=""){
  ++version;key="";items=[];clearTimeout(expiry);clearTimeout(renew);
  for(const id of ["#key","#search"])$(id).value="";
  forgetArticle();$("#rows").replaceChildren();$("#status").textContent=message;
  $("#entry").hidden=false;$("#exit").hidden=$("#refresh").hidden=$("#feed").hidden=true;
}
async function read(id="",background=false){
  if(!key)return;
  const v=++version;
  try{
    if(!background)$("#status").textContent="正在读取…";
    const started=performance.now();
    const response=await fetch("/api/v1/items"+(id?"/"+id:""),{
      headers:{Authorization:"Bearer "+key},credentials:"omit",redirect:"error",cache:"no-store",
      signal:AbortSignal.timeout?.(10000)});
    if(v!==version)return;
    if(!response.ok){clear(response.status===401?"阅读口令无效或已撤销":"暂时无法读取，请稍后再试");return}
    const data=await response.json();
    if(v!==version)return;
    $("#status").textContent="";
    if(!id){
      const remaining=Math.min(900000,data.ttl*1000)-(performance.now()-started);
      if(!(remaining>0)){clear("阅读快照已过期，请重新进入");return}
      clearTimeout(expiry);clearTimeout(renew);
      expiry=setTimeout(()=>clear("阅读授权或快照已过期，请重新进入"),remaining);
      renew=setTimeout(()=>read("",true),Math.min(30000,Math.max(3000,remaining/2)));
      items=data.items;$("#entry").hidden=true;$("#exit").hidden=$("#refresh").hidden=false;
      if(current){
        const match=items.find(item=>item.id===current.id);
        if(match&&match.revision===current.revision){
          $("#source").textContent=meta(match);return;
        }
        forgetArticle();$("#feed").hidden=false;draw();
        $("#status").textContent=match?"内容有更新，请重新打开":"此文已不在当前阅读范围内";
        return;
      }
      $("#feed").hidden=false;draw();return;
    }
    offset=window.scrollY;current=data;
    $("#feed").hidden=true;$("article").hidden=false;
    $("#source").textContent=meta(data);$("article h1").textContent=data.title;$("#copy").textContent=data.body;
    $("#origin").hidden=!data.url?.startsWith("https://");
    if(!$("#origin").hidden)$("#origin").href=data.url;
    window.scrollTo(0,0);
  }catch{if(v===version)clear("连接中断，请稍后重试")}
}
function meta(item){return item.source_name+" · "+new Date(item.published*1000).toLocaleString("zh-CN")}
function draw(){
  const term=$("#search").value.trim().toLowerCase();
  const rows=$("#rows");rows.replaceChildren();
  for(const item of items){
    if(!(item.title+" "+item.source_name).toLowerCase().includes(term))continue;
    const row=document.createElement("button"),info=document.createElement("small"),title=document.createElement("b");
    info.textContent=meta(item);title.textContent=item.title;
    row.append(info,title);row.onclick=()=>read(item.id);rows.append(row);
  }
  $("#status").textContent=rows.children.length+" 篇简讯";
}
$("#search").oninput=draw;
$("#open").onclick=()=>{key=$("#key").value.trim();$("#key").value="";if(key)read();else clear("请输入阅读口令")};
$("#key").onkeydown=e=>{if(e.key==="Enter")$("#open").click()};
$("#exit").onclick=()=>clear();
$("#refresh").onclick=()=>read();
$("#back").onclick=()=>{forgetArticle();$("#feed").hidden=false;draw();window.scrollTo(0,offset)};
document.addEventListener("visibilitychange",()=>{if(!document.hidden&&key)read("",true)});
window.addEventListener("pagehide",()=>clear());
