/* Original options UI connected to a process-owned backend. No ordinary-page injection. */
(()=>{
'use strict';
const config=self.__PQ_CONSOLE;delete self.__PQ_CONSOLE;
const started=performance.now();
const facts={revision:6,worker:false,backendReady:false,readyAttempts:0,readyReplies:0,phase:'connecting_backend',page:false,ports:0,replies:0,elements:0,errors:[],errorTotal:0,droppedFaults:0,faultGroups:[],unsupported:[],methods:[],errorApis:[],steps:[],faults:[],offscreen:null,
 secureContext:self.isSecureContext===true,randomUUID:typeof crypto.randomUUID==='function',randomValues:typeof crypto.getRandomValues==='function'};
Object.defineProperty(window,'pqExtensionConsole',{get:()=>JSON.stringify(facts)});
let frame=null,channel=null,closed=false,epoch=0;
const status=document.getElementById('status');
function sample(){facts.elapsedMs=Math.round(performance.now()-started);parent.postMessage({kind:'pqConsoleReport',facts},'*');}
function showStatus(text){if(status){status.hidden=false;status.textContent=text;}}
function observe(data){
 if(config.popup&&data.kind==='popupClose'){window.pqPopupClosed=true;window.pqPopupChanged?.();}
 if(config.popup&&data.kind==='popupSize'){window.pqPopupSize={width:data.width,height:data.height};window.pqPopupChanged?.();}
 const method=data.message?.method;if(facts.methods.length<64&&typeof method==='string'&&/^[A-Za-z_]{1,64}$/.test(method)&&!facts.methods.includes(method))facts.methods.push(method);
 if(data.kind==='pageLoaded')facts.page=true;
 if(data.kind==='pageDom'){facts.elements=Math.max(facts.elements,data.elements||0);if(facts.elements>0){facts.phase='page_content';facts.firstContentMs??=Math.round(performance.now()-started);}}
 if(data.kind==='portOpen')facts.ports++;
 if(data.kind==='error'&&facts.errors.length<32)facts.errors.push(String(data.code||'unknown').replace(/[^a-z_]/g,'').slice(0,48));
}
function openPage(){
 if(frame||closed)return;facts.phase='opening_page';
 frame=document.createElement('iframe');frame.title='原版扩展程序页面';frame.src=config.frame||'original-options.html#nav=dashboard';document.body.append(frame);
 if(status)status.hidden=true;
}
const connection=self.__PQ_CONNECT_SESSION({
 deliver(data){if(closed)return;if(data.kind==='portMessage'||data.kind==='response'&&!data.error)facts.replies++;channel?.postMessage(data);},
 status(value){
  if(value.reconnecting){facts.phase='backend_reconnecting';facts.transport='reconnecting';facts.transportAttempt=value.attempt;showStatus('正在恢复扩展后台连接…');sample();return;}
  if(value.failed){facts.phase='backend_disconnected';showStatus('扩展后台连接已断开，请重新打开控制台并导出日志。');sample();return;}
  facts.transport='connected';facts.transportAttempt=0;if(frame&&status)status.hidden=true;
  if(facts.phase==='backend_reconnecting')facts.phase=frame?(facts.elements>0?'page_content':'opening_page'):'connecting_backend';
  facts.backendId=value.backend;facts.backendBeats=value.beats;
  if(frame&&!value.alive){facts.phase='backend_unresponsive';showStatus('扩展后台暂未响应，请保持夸克在前台并导出日志。');sample();return;}
  const backend=value.facts||{};facts.worker=backend.worker===true;facts.readyAttempts=backend.readyAttempts||0;
  facts.offscreen=backend.offscreen||null;
  for(const key of ['steps','unsupported','faults','errors'])if(Array.isArray(backend[key]))facts[key]=backend[key];
  facts.errorTotal=Number(backend.errorTotal)||0;facts.droppedFaults=Number(backend.droppedFaults)||0;
  facts.faultGroups=Array.isArray(backend.faultGroups)?backend.faultGroups:[];
  if(!value.ready&&facts.faultGroups.some(fault=>fault.source==='background'&&fault.code==='background_import'||fault.code==='worker_load')){
   facts.phase='backend_failed';showStatus('扩展后台脚本加载失败，请导出模块日志。');sample();return;
  }
  if(value.ready&&!facts.backendReady){facts.backendReady=true;facts.readyReplies=1;facts.readyMs=Math.round(performance.now()-started);openPage();sample();}
  else if(!value.ready&&!frame){showStatus('正在等待原版后台完成初始化…');if(performance.now()-started>90000){facts.phase='readiness_timeout';showStatus('后台尚未就绪，请导出模块日志。');}}
 }
});delete self.__PQ_CONNECT_SESSION;
addEventListener('message',event=>{
 if(closed||!frame||event.source!==frame.contentWindow||event.origin!==location.origin||event.data?.nonce!==config.nonce)return;
 if(event.data?.kind==='pqExtensionPageClosed'){epoch++;channel?.close();channel=null;connection.reset();return;}
 if(event.data?.kind!=='pqExtensionReady'||channel)return;
 const version=++epoch,pair=new MessageChannel();channel=pair.port1;
 pair.port1.onmessage=event=>{if(version!==epoch||closed)return;const data=event.data;if(!data||data.pq!==1)return;observe(data);connection.send(data);};
 pair.port1.start();frame.contentWindow.postMessage({kind:'pqExtensionChannel',nonce:config.nonce},location.origin,[pair.port2]);
});
const timer=setInterval(sample,5000);
function close(){if(closed)return;closed=true;clearInterval(timer);connection.close();channel?.close();frame?.remove();}
addEventListener('pagehide',close,{once:true});
})();
