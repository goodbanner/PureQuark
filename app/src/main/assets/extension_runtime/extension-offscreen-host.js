/* One real DOM document owned by the persistent backend, independent of visible consoles. */
(()=>{
'use strict';
self.__PQ_CREATE_OFFSCREEN=({config,router,observe,request,changed})=>{
 let current=null,closed=false;
 const origin=new URL(config.base).origin,extensionOrigin='chrome-extension://'+config.id;
 function pathOf(value){
  if(typeof value!=='string')throw TypeError('Offscreen URL must be a package HTML path');
  if(value.startsWith(extensionOrigin+'/'))value=value.slice(extensionOrigin.length+1);
  if(!/^[A-Za-z0-9_-]+(?:\/[A-Za-z0-9_-]+)*\.html$/.test(value))throw Error('Invalid offscreen package path');
  return value;
 }
 function state(){changed({active:current?.ready===true,creating:!!current&&!current.ready,created:count,closed:closedCount,binary:binaryCount});}
 let count=0,closedCount=0,binaryCount=0;
 state();
 function destroy(reason='Offscreen document closed'){
  const item=current;if(!item)return;current=null;clearTimeout(item.timer);
  router.detach(item.id);item.channel?.close();item.frame.remove();item.reject?.(Error(reason));closedCount++;state();
 }
 async function create(parameters){
  if(closed)throw Error('Extension backend closed');
  if(!config.offscreenPermission)throw Error('Missing offscreen permission');
  if(current)throw Error('Only one offscreen document may exist');
  if(!parameters||!Array.isArray(parameters.reasons)||!parameters.reasons.length||
   parameters.reasons.some(reason=>!['DOM_PARSER','BLOBS'].includes(reason)))throw Error('Unsupported offscreen reason: only DOM_PARSER and BLOBS are available');
  if(typeof parameters.justification!=='string'||!parameters.justification.trim()||parameters.justification.length>1024)throw Error('Invalid offscreen justification');
  const path=pathOf(parameters.url),frame=document.createElement('iframe'),id='offscreen-'+(++count);
  frame.hidden=true;frame.title='扩展离屏文档';
  const item={id,path,frame,channel:null,ready:false,receive:null,reject:null,timer:0};current=item;
  const result=new Promise((resolve,reject)=>{item.resolve=resolve;item.reject=reject;});
  item.timer=setTimeout(()=>{if(current===item)destroy('Offscreen document did not become ready');},10000);
  frame.src=config.base+'_pq/offscreen/'+path;
  (document.body||document.documentElement).append(frame);state();
  return result;
 }
 function accept(event){
  const item=current;if(closed||!item||event.source!==item.frame.contentWindow||event.origin!==origin||event.data?.nonce!==config.offscreenNonce)return;
  if(event.data.kind==='pqExtensionPageClosed'){destroy();return;}
  if(event.data.kind!=='pqExtensionReady'||item.channel)return;
  const pair=new MessageChannel();item.channel=pair.port1;
  item.receive=router.attach(item.id,'offscreen',item.path,data=>pair.port1.postMessage(data));
  pair.port1.onmessage=event=>{
   if(current!==item)return;const data=event.data;if(!data||data.pq!==1)return;
   observe(data,'offscreen');
   if(data.kind==='offscreenReady'){
    if(!data.ok){destroy('Offscreen document failed to load');return;}
    item.ready=true;clearTimeout(item.timer);item.resolve();item.reject=null;state();
   }else if(data.kind==='hostRequest')request(data,value=>{if(current===item)pair.port1.postMessage(value);});
   else item.receive(data);
  };
  pair.port1.start();item.frame.contentWindow.postMessage({kind:'pqExtensionChannel',nonce:config.offscreenNonce},origin,[pair.port2]);
 }
 addEventListener('message',accept);
 return {
  async request(operation,parameters){
   if(operation==='offscreen.create')return create(parameters);
   if(operation==='offscreen.close'){if(!current)throw Error('No current offscreen document');destroy();return;}
   if(operation==='offscreen.has')return current?.ready===true;
   if(operation==='offscreen.clients')return current?.ready?[{id:current.id,url:extensionOrigin+'/'+current.path}]:[];
   throw Error('Unknown offscreen operation');
  },
  post(data,ports){
   if(!current?.ready||data.contextId!==current.id){for(const port of ports){port.postMessage({error:'Offscreen document closed'});port.close();}return false;}
   try{current.channel.postMessage({pq:1,kind:'offscreenClientMessage',message:data.message},ports);binaryCount++;state();return true;}
   catch(_){for(const port of ports){try{port.postMessage({error:'Offscreen transfer failed'});port.close();}catch(_){/* Already transferred. */}}return false;}
  },
  close(){if(closed)return;closed=true;removeEventListener('message',accept);destroy('Extension backend closed');}
 };
};
})();
