(() => {
'use strict';
const probe=self.__PQ_PROBE;delete self.__PQ_PROBE;
const facts={revision:4,workerLoaded:false,ping:false,storageRoundTrip:false,workerRestart:false,storagePersisted:false,
 ports:false,portDisconnect:false,portIsolation:false,originalPage:false,originalPort:false,originalPortResponse:false,originalMessageResponse:false,originalElements:0,
 unsupported:[],errors:[],errorApis:[],steps:[],phase:'initial',done:false};
const requests=new Map();let serial=0,worker=null,epoch=0,startedRestart=false,portStarted=false,workerReceive=null,pageFrame=null,pageContext=null,pageChannel=null;
let pingFinished=false,storageFinished=false;
const router=self.__PQ_CREATE_ROUTER({id:probe.id,documentOrigin:location.origin,report:line=>{if(line.startsWith('PORT_OPEN'))facts.portOpens=(facts.portOpens||0)+1;}});
delete self.__PQ_CREATE_ROUTER;
const validKey=probe&&/^__purequark_runtime_probe_[a-f0-9-]{36}$/.test(probe.key);
Object.defineProperty(window,'pqRuntimeProbe',{get:()=>JSON.stringify(facts)});
function step(value){if(facts.steps.length<48)facts.steps.push({stage:value.stage,ok:value.ok===true,
 code:value.code||'none',http:value.http||0,requestId:value.requestId??-1,type:value.type||'none',
 hasKey:value.hasKey===true,actualType:value.actualType||'none'});}
function diagnosticEvent(name,supported=true){const listeners=new Set();return{addListener:fn=>listeners.add(fn),
 removeListener:fn=>listeners.delete(fn),hasListener:fn=>listeners.has(fn),hasListeners:()=>listeners.size>0,
 emit(...args){for(const fn of listeners){try{fn(...args);}catch(_){facts.errors.push('probe_listener');}}}};}
const probePorts=self.__PQ_CREATE_PORTS({emit:(kind,extra)=>probeReceive(Object.assign({pq:1,kind},extra)),
 event:diagnosticEvent,unsupported:()=>{},lastError:(_message,fn)=>fn(),id:probe.id});
const probeReceive=router.attach('diagnostic-page','page','_pq/probe.html',data=>setTimeout(()=>{
 if(data.kind.startsWith('port'))probePorts.receive(data);
 if(data.kind==='response'){const pending=requests.get(data.requestId);if(pending){requests.delete(data.requestId);clearTimeout(pending.timer);
  if(data.error)pending.reject(Error(data.error));else pending.resolve(data.value);}}
},0));
function send(message){return new Promise((resolve,reject)=>{
 const id=++serial,timer=setTimeout(()=>{requests.delete(id);reject(Error('probe_timeout'));},18000);
 requests.set(id,{resolve,reject,timer});probeReceive({pq:1,kind:'runtimeMessage',requestId:id,message});
});}
function finishInitial(){
 if(!pingFinished||!storageFinished||startedRestart)return;
 if(!facts.storageRoundTrip){facts.done=true;return;}
 startedRestart=true;facts.phase='restart';router.detach('background');worker.terminate();startWorker(true);
}
async function portCheck(){
 if(portStarted)return;portStarted=true;facts.phase='ports';
 let disconnects=0;
 try{
  // Diagnostic context uses the same Port engine as the original page, with its own host-issued sender.
  const port=probePorts.connect(undefined,{name:'purequark-port-check'});
   const response=new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(Error('port_timeout')),18000);
   port.onMessage.addListener(value=>{clearTimeout(timer);resolve(value);});});
  port.onDisconnect.addListener(()=>{disconnects++;});
  port.postMessage({method:'hints'});
  let result=await response;
  facts.ports=Array.isArray(result.hints);
  port.disconnect();port.disconnect();
  let throws=false;try{port.postMessage({});}catch(_){throws=true;}
  facts.portDisconnect=throws&&disconnects===0;
  step({stage:'port_original_hints',ok:facts.ports});
  step({stage:'port_local_disconnect',ok:facts.portDisconnect});
  // A port from an auxiliary context is disconnected when that context is removed.
  let auxiliary,remoteClosed=0;
  const receive=router.attach('diagnostic-aux','page','_pq/aux.html',data=>setTimeout(()=>auxiliary.receive(data),0));
  auxiliary=self.__PQ_CREATE_PORTS({emit:(kind,extra)=>receive(Object.assign({pq:1,kind},extra)),event:diagnosticEvent,
   unsupported:()=>{},lastError:(error,fn)=>fn()});
  const removed=auxiliary.connect(undefined,{name:'auxiliary'});
  removed.onDisconnect.addListener(()=>{remoteClosed++;});
  router.detach('background');
  await new Promise(resolve=>setTimeout(resolve,30));
  facts.portIsolation=remoteClosed===1;
  router.detach('diagnostic-aux');auxiliary.close();removed.disconnect();
  workerReceive=router.attach('background','background','background.html',data=>worker.postMessage(data));
  step({stage:'port_context_cleanup',ok:facts.portIsolation});
  }catch(error){facts.errors.push('port_probe');facts.portFailure=String(error.message).replace(/[^a-z_]/g,'').slice(0,48);}
 finally{openOriginal();}
}
function openOriginal(){
 facts.phase='original_page';
 pageContext='original-action';pageFrame=document.createElement('iframe');
 pageFrame.style.cssText='width:100%;height:360px;border:0;background:white';pageFrame.title='原版篡改猴页面诊断';
 pageFrame.src='original-action.html';document.body.appendChild(pageFrame);
 const timeout=setTimeout(()=>finishPage(),7000);
 function finishPage(){clearTimeout(timeout);if(facts.done)return;
  router.detach(pageContext);pageChannel?.close();pageChannel=null;pageFrame?.remove();pageFrame=null;router.close();worker?.terminate();facts.done=true;facts.phase='complete';}
 addEventListener('message',function ready(event){
  if(event.source!==pageFrame?.contentWindow||event.origin!==location.origin||
   event.data?.kind!=='pqExtensionReady'||event.data?.nonce!==probe.pageNonce)return;
  removeEventListener('message',ready);
  const channel=new MessageChannel();
  pageChannel=channel.port1;
  const receive=router.attach(pageContext,'page','action.html',data=>{
   if(data.kind==='portMessage')facts.originalPortResponse=true;
   if(data.kind==='response'&&!data.error&&data.value!==undefined)facts.originalMessageResponse=true;
   channel.port1.postMessage(data);
  });
  channel.port1.onmessage=event=>{
   const data=event.data;if(!data||data.pq!==1)return;
   if(data.kind==='pageLoaded')facts.originalPage=true;
   if(data.kind==='pageDom')facts.originalElements=Math.max(facts.originalElements,data.elements||0);
   if(data.kind==='portOpen')facts.originalPort=true;
   if(data.kind==='runtimeMessage'){facts.pageMessages=(facts.pageMessages||0)+1;}
   if(data.kind==='error'){if(facts.errors.length<40)facts.errors.push('page_'+data.code);}
   if(data.kind==='unsupported'&&!facts.unsupported.includes(data.api))facts.unsupported.push(data.api);
   receive(data);
  };channel.port1.start();
  pageFrame.contentWindow.postMessage({kind:'pqExtensionChannel',nonce:probe.pageNonce},location.origin,[channel.port2]);
 });
}
function startWorker(restarted){
 const current=++epoch;const target=new Worker('background.js');worker=target;
 workerReceive=router.attach('background','background','background.html',data=>target.postMessage(data));
 target.addEventListener('message',event=>{
  if(current!==epoch||facts.done)return;
  const value=event.data;if(!value||value.pq!==1)return;
  if(value.kind.startsWith('port')){facts.portTrace=facts.portTrace||[];if(facts.portTrace.length<16)facts.portTrace.push(value.kind);}
  if(['portOpen','portAccepted','portMessage','portDisconnect','runtimeMessage','messageResult'].includes(value.kind))workerReceive(value);
  switch(value.kind){
  case 'loaded':
   if(restarted){facts.workerRestart=true;target.postMessage({pq:1,kind:'storageResume',key:probe.key,expected:probe.expected});}
   else{
    facts.workerLoaded=true;facts.listeners=value.listeners;
    target.postMessage({pq:1,kind:'storageCheck',key:probe.key,expected:probe.expected});
    setTimeout(()=>send({method:'ping'}).then(result=>{facts.ping=!!(result&&result.pong);pingFinished=true;finishInitial();},()=>{
     facts.errors.push('ping_timeout');pingFinished=true;finishInitial();}),500);
   }break;
  case 'unsupported':if(!facts.unsupported.includes(value.api))facts.unsupported.push(value.api);break;
  case 'storageStep':step(value);break;
  case 'storageResult':facts.storageRoundTrip=value.ok===true;storageFinished=true;finishInitial();break;
  case 'storageResumeResult':facts.storagePersisted=value.ok===true;portCheck();break;
  case 'error':
   if(facts.errors.length<40)facts.errors.push(value.code);
   {const match=String(value.message||'').match(/Not implemented by PureQuark: ([A-Za-z.]{1,80})/);
    if(match&&!facts.errorApis.includes(match[1]))facts.errorApis.push(match[1]);}
   break;
  }
 });
 target.addEventListener('error',()=>{if(current===epoch){facts.errors.push('worker_load');facts.done=true;}});
}
if(validKey)startWorker(false);else{facts.errors.push('invalid_probe_config');facts.done=true;}
function close(){probePorts.close();router.close();pageChannel?.close();worker?.terminate();pageFrame?.remove();
 for(const pending of requests.values())clearTimeout(pending.timer);requests.clear();}
setTimeout(()=>{if(!facts.done){facts.errors.push('probe_timeout');facts.done=true;}close();},55000);
addEventListener('pagehide',close,{once:true});
})();
