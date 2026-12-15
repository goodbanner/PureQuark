/* Manual session broker: identities are assigned by the host, never copied from message payloads. */
self.__PQ_CREATE_ROUTER=({id,documentOrigin,report=()=>{}})=>{
 const contexts=new Map(),links=new Map(),messages=new Map();let sequence=0;
 const origin='chrome-extension://'+id;
 // Keep IDs cryptographically random without depending on secure-context-only randomUUID.
 function uniqueId(){
  if(typeof crypto.randomUUID==='function')return crypto.randomUUID();
  const bytes=crypto.getRandomValues(new Uint8Array(16));bytes[6]=(bytes[6]&15)|64;bytes[8]=(bytes[8]&63)|128;
  const hex=Array.from(bytes,value=>value.toString(16).padStart(2,'0')).join('');
  return hex.slice(0,8)+'-'+hex.slice(8,12)+'-'+hex.slice(12,16)+'-'+hex.slice(16,20)+'-'+hex.slice(20);
 }
 function clone(value){const text=JSON.stringify(value===undefined?null:value);if(text===undefined||new TextEncoder().encode(text).length>1048576)throw TypeError('Message too large');return JSON.parse(text);}
 function send(context,data){try{context.send(Object.assign({pq:1},data));return true;}catch(_){return false;}}
 function close(link,who,error){
  if(!links.delete(link.key))return;
  for(const end of [link.a,link.b])if(end.context!==who)send(end.context,{kind:'portClosed',portId:end.id,error});
  report('PORT_CLOSED reason='+(error?'context_closed':'disconnect'));
 }
 function linkFor(context,portId){for(const link of links.values())if((link.a.context===context&&link.a.id===portId)||(link.b.context===context&&link.b.id===portId))return link;}
 function others(context,message){
  if(message?.target==='offscreen')return Array.from(contexts.values()).filter(x=>x!==context&&x.role==='offscreen');
  return Array.from(contexts.values()).filter(x=>x!==context&&(context.role==='background'?x.role==='page':x.role==='background'));
 }
 function detach(contextId){
  const context=contexts.get(contextId);if(!context)return;contexts.delete(contextId);
  for(const link of Array.from(links.values()))if(link.a.context===context||link.b.context===context)close(link,null,'Extension context closed');
  for(const [key,pending]of messages)if(pending.source===context||pending.target===context){messages.delete(key);clearTimeout(pending.timer);
   if(pending.source!==context)send(pending.source,{kind:'response',requestId:pending.id,error:'Extension context closed'});}
 }
 function attach(contextId,role,path,deliver,hostSender){
  const user=role==='userscript',documentPath=String(path).split(/[?#]/)[0];
  if(!['background','page','offscreen','userscript'].includes(role)||!/^[a-zA-Z0-9-]{1,80}$/.test(contextId)||
   (!user&&(!(role==='background'?/^[a-zA-Z0-9_/-]+\.(?:js|html)$/:/^[a-zA-Z0-9_/-]+\.html$/).test(documentPath)||path.length>8192||path.startsWith('/')||documentPath.split('/').some(x=>x==='..'||x==='.'||x===''))))throw Error('Invalid host context');
  if(user&&(!hostSender||!Number.isInteger(hostSender.tab?.id)||hostSender.frameId!==0||!/^[a-f0-9]{32}$/.test(hostSender.documentId)||!/^https?:/.test(hostSender.url)))throw Error('Invalid user script sender');
  detach(contextId);
  const context={id:contextId,role,path,send:deliver,sender:user?clone({id,...hostSender}):{id,url:origin+'/'+path,origin:documentOrigin||origin,documentId:contextId,frameId:0,documentLifecycle:'active'}};
  contexts.set(contextId,context);
  return data=>{
   if(contexts.get(contextId)!==context||!data||data.pq!==1)return;
   if(data.kind==='portOpen'){
    if(typeof data.portId!=='string'||data.portId.length>80||typeof data.name!=='string'||data.name.length>256)return;
    if(linkFor(context,data.portId))return;
    const target=others(context,data.message)[0];
    if(!target||links.size>=64){send(context,{kind:'portClosed',portId:data.portId,error:'Could not establish connection. Receiving end does not exist.'});return;}
    const key=uniqueId(),link={key,a:{context,id:data.portId},b:{context:target,id:key}};links.set(key,link);
    if(!send(target,{kind:'portConnect',portId:key,name:data.name,sender:clone(context.sender),userScript:context.role==='userscript'}))close(link,null,'Extension context closed');
    else report('PORT_OPEN sender='+context.role+' receiver='+target.role);
   }else if(data.kind==='portAccepted'){
    const link=linkFor(context,data.portId);if(!link||link.b.context!==context)return;
    if(data.ok===true)send(link.a.context,{kind:'portReady',portId:link.a.id});
    else close(link,null,'Could not establish connection. Receiving end does not exist.');
   }else if(data.kind==='portMessage'){
    const link=linkFor(context,data.portId);if(!link)return;
    const target=link.a.context===context?link.b:link.a;
    try{if(!send(target.context,{kind:'portMessage',portId:target.id,message:clone(data.message)}))close(link,null,'Extension context closed');}
    catch(_){close(link,null,'Invalid Port message');}
   }else if(data.kind==='portDisconnect'){
    const link=linkFor(context,data.portId);if(link)close(link,context,null);
   }else if(data.kind==='runtimeMessage'){
    const target=others(context,data.message)[0];
    if(!target||messages.size>=64){send(context,{kind:'response',requestId:data.requestId,error:'No receiving extension context'});return;}
    const key='router-'+(++sequence),pending={source:context,target,id:data.requestId,timer:null};
    const longPoll=data.message?.target==='offscreen'&&data.message?.method==='offscreen'&&data.message?.request?.action==='port';
    if(!longPoll)pending.timer=setTimeout(()=>{if(messages.delete(key))send(context,{kind:'response',requestId:data.requestId,error:'Extension message timed out'});},18000);
    messages.set(key,pending);
    try{send(target,{kind:'deliver',requestId:key,message:clone(data.message),sender:clone(context.sender),userScript:context.role==='userscript'});}catch(_){messages.delete(key);clearTimeout(pending.timer);send(context,{kind:'response',requestId:data.requestId,error:'Invalid message'});}
   }else if(data.kind==='messageResult'){
    const pending=messages.get(data.requestId);if(!pending||pending.target!==context)return;
    messages.delete(data.requestId);clearTimeout(pending.timer);send(pending.source,{kind:'response',requestId:pending.id,value:data.value,error:data.error});
   }
  };
 }
 return {attach,detach,contexts:()=>Array.from(contexts.values(),value=>({
   contextId:value.id,contextType:value.role==='background'?'BACKGROUND':value.role==='offscreen'?'OFFSCREEN_DOCUMENT':'TAB',
   documentId:value.id,documentUrl:origin+'/'+value.path,documentOrigin:origin,tabId:-1,windowId:-1,frameId:-1,incognito:false
  })).filter(value=>value.contextId!=='backend-readiness'&&contexts.get(value.contextId)?.role!=='userscript'),
  hasPort:(contextId,portId)=>!!linkFor(contexts.get(contextId),portId),
  close(){for(const key of Array.from(contexts.keys()))detach(key);}};
};
