/* Process-owned broker document. Dedicated Worker, not an MV3 Service Worker. */
(()=>{
'use strict';
const config=self.__PQ_BACKEND;delete self.__PQ_BACKEND;
const router=self.__PQ_CREATE_ROUTER({id:config.id,documentOrigin:location.origin});delete self.__PQ_CREATE_ROUTER;
const diagnostics=self.__PQ_CREATE_DIAGNOSTICS();delete self.__PQ_CREATE_DIAGNOSTICS;
const worker=new Worker(config.base+'_pq/background.js'),clients=new Map(),outgoing=[],started=performance.now();
let closed=false,timer=0,probeTimer=0,ready=false,readyRequest=0,sequence=-1,failures=0,rpcSequence=0,pending=null;
let waking=false;
function wake(){
 if(closed||waking||!pending?.wait)return;
 waking=true;fetch(config.base+'_pq/session',{method:'POST',headers:{'Content-Type':'application/json'},
  body:JSON.stringify({op:'wake',key:config.key})}).catch(()=>{}).finally(()=>{waking=false;});
}
const facts={worker:false,readyAttempts:0,steps:[],unsupported:[],errors:[],faults:[]};
const receiveWorker=router.attach('background','background',config.background||'_pq-empty.js',data=>worker.postMessage(data));
const offscreen=self.__PQ_CREATE_OFFSCREEN({config,router,observe,request:hostRequest,changed:value=>{facts.offscreen=value;}});delete self.__PQ_CREATE_OFFSCREEN;
async function hostRequest(data,reply,background=false){
 try{
  let value;
  if(data.operation==='runtime.contexts'){
   const filter=data.parameters||{},allowed=['contextTypes','contextIds','documentIds','documentOrigins','documentUrls','tabIds','windowIds','frameIds','incognito'];
   if(Object.keys(filter).some(key=>!allowed.includes(key)))throw Error('Unsupported runtime context filter');
   value=router.contexts().filter(context=>Object.entries(filter).every(([key,values])=>{
    if(key==='incognito')return context.incognito===values;
    if(!Array.isArray(values))throw TypeError('Context filters must be arrays');
    const property={contextTypes:'contextType',contextIds:'contextId',documentIds:'documentId',documentOrigins:'documentOrigin',documentUrls:'documentUrl',tabIds:'tabId',windowIds:'windowId',frameIds:'frameId'}[key];
    return values.includes(context[property]);
   }));
  }else if(data.operation?.startsWith('tabs.')||data.operation?.startsWith('declarativeNetRequest.')||data.operation?.startsWith('action.')){
   if(!background&&data.operation.startsWith('declarativeNetRequest.'))throw Error('Navigation rules are owned by the extension background');
   const response=await fetch(config.base+'_pq/session',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({op:'browser',key:config.key,method:data.operation,argument:data.parameters||{}})});
   const result=await response.json();if(!response.ok||!result.ok)throw Error(result.error||'Browser operation failed');value=result.value;
  }else if(data.operation?.startsWith('userScripts.')){
   if(!background)throw Error('User script registration is owned by the background');
   const response=await fetch(config.base+'_pq/session',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({op:'userScripts',key:config.key,method:data.operation.slice(12),argument:data.parameters})});
   const result=await response.json();if(!response.ok||!result.ok)throw Error(result.error||'User script registration failed');value=result.value;
  }else{if(!background)throw Error('Offscreen lifecycle is owned by the background');value=await offscreen.request(data.operation,data.parameters);}
  reply({pq:1,kind:'response',requestId:data.requestId,value});
 }catch(error){reply({pq:1,kind:'response',requestId:data.requestId,error:String(error.message||'Host operation failed')});}
}
function observe(data,source='background'){
 if(data.kind==='lifecycleDelivered')facts.lifecycleDelivered=true;
 if(data.kind==='runtimeStep'&&/^[a-z_]{1,48}$/.test(data.stage)&&facts.steps.length<24&&!facts.steps.includes(data.stage))facts.steps.push(data.stage);
 if(data.kind==='unsupported'&&/^[A-Za-z.]{1,80}$/.test(data.api)&&facts.unsupported.length<80&&!facts.unsupported.includes(data.api))facts.unsupported.push(data.api);
 if(data.kind==='error')diagnostics.add(data,source);
 if(data.kind==='error'&&facts.errors.length<32){facts.errors.push(String(data.code||'unknown').replace(/[^a-z_]/g,'').slice(0,48));
  if(facts.faults.length<24)facts.faults.push({source,code:String(data.code||'unknown').replace(/[^a-z_]/g,'').slice(0,48),type:/^[A-Za-z]{1,48}$/.test(data.type)?data.type:'Error',line:Number(data.line)||0,column:Number(data.column)||0});}
}
const receiveProbe=router.attach('backend-readiness','page',config.probePage||'options.html',data=>{
 if(data.kind!=='response'||data.requestId!==readyRequest||closed)return;readyRequest=0;
 if(!data.error&&data.value?.pong===true){ready=true;facts.readyMs=Math.round(performance.now()-started);router.detach('backend-readiness');wake();}
 else probeTimer=setTimeout(probe,2000);
});
function probe(){if(closed||ready||readyRequest)return;if(!config.readinessMessage){ready=true;facts.readyMs=Math.round(performance.now()-started);router.detach('backend-readiness');wake();return;}readyRequest=++facts.readyAttempts;receiveProbe({pq:1,kind:'runtimeMessage',requestId:readyRequest,message:config.readinessMessage});}
worker.addEventListener('message',event=>{
 const data=event.data;if(closed||!data||data.pq!==1)return;
 if(data.kind==='hostRequest'){hostRequest(data,value=>worker.postMessage(value),true);return;}
 if(data.kind==='offscreenClientPost'){offscreen.post(data,event.ports);return;}
 observe(data);receiveWorker(data);if(data.kind==='loaded'){facts.worker=true;probe();}
});
worker.addEventListener('error',event=>{observe({kind:'error',...diagnostics.describe(event.error,'worker_load')},'host');ready=false;});
async function exchange(){
 if(closed)return;
 if(!pending)pending={op:'host',sequence:++rpcSequence,key:config.key,wait:true,ready,facts:{...facts,...diagnostics.snapshot()},deliveries:outgoing.splice(0,64),tabSequence:sequence};
 const controller=new AbortController(),timeout=setTimeout(()=>controller.abort(),5000);
 try{
  const response=await fetch(config.base+'_pq/session',{method:'POST',headers:{'Content-Type':'application/json'},signal:controller.signal,
   body:JSON.stringify(pending)});
  const result=await response.json();if(!response.ok||!result.ok)throw Error('Session rejected');pending=null;failures=0;
  if(result.tabs){sequence=result.tabs.sequence;worker.postMessage({pq:1,kind:'hostTabs',snapshot:result.tabs});}
  for(const item of result.messages||[]){
   const id=item.context;
   if(item.kind==='browserEvent')worker.postMessage({pq:1,kind:'browserEvent',name:item.name,details:item.details});
   else if(item.kind==='attach'||item.kind==='attachUser'){
    const sender=item.kind==='attachUser'?{tab:{id:item.tab,windowId:1,url:item.url,incognito:false},url:item.url,origin:new URL(item.url).origin,documentId:item.document,frameId:0,documentLifecycle:'active'}:null;
    clients.set(id,router.attach(id,sender?'userscript':'page',sender?'':item.path,data=>{if(outgoing.length>=256){close();return;}outgoing.push({context:id,data});wake();},sender));
   }
   else if(item.kind==='detach'){router.detach(id);clients.delete(id);}
   else if(item.kind==='message'){
    if(item.data?.kind==='userScriptFault'){facts.userScriptFailures=(facts.userScriptFailures||0)+1;continue;}
    if(item.data?.kind==='error')observe(item.data,'page');
    if(item.data?.kind==='hostRequest')hostRequest(item.data,data=>{if(clients.has(id)&&outgoing.length<256){outgoing.push({context:id,data});wake();}});
    else clients.get(id)?.(item.data);
   }
  }
 }catch(_){if(++failures>=10){close();return;}}
 finally{clearTimeout(timeout);}
 if(!closed){if(failures)timer=setTimeout(exchange,500);else exchange();}
}
function close(){if(closed)return;closed=true;pending=null;clearTimeout(timer);clearTimeout(probeTimer);offscreen.close();router.close();worker.terminate();clients.clear();outgoing.length=0;}
window.pqCloseBackground=close;addEventListener('pagehide',close,{once:true});exchange();
})();
