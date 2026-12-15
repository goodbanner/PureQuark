/* Runs inside UC's isolated context. No Java interface or HTTP credential is exposed to the page. */
(config,registrations)=>{
'use strict';
if(window!==top||!/^https?:$/.test(location.protocol))return;
const slot=config.slot,previous=globalThis[slot];if(previous?.revision===config.revision&&previous.isAlive())return;
previous?.close(config.key);
const status=slot+'_status';let phase='bootstrap';
let restoreRuntime=()=>{};
const note=value=>Object.defineProperty(globalThis,status,{value:{revision:config.revision,...value},configurable:true});
try {
note({state:'initializing',phase});
const queue=[],pending=new Map(),ports=new Map(),listeners=new Set(),executed=new Set();
let alive=true,authorized=false,serial=0,started=0,completed=0,failed=0;
phase='random';
const bytes=crypto.getRandomValues(new Uint8Array(16)),documentId=Array.from(bytes,x=>x.toString(16).padStart(2,'0')).join('');
const initialURL=location.href;
function json(value){const text=JSON.stringify(value===undefined?null:value);if(text.length>1048576)throw Error('User script message too large');return JSON.parse(text);}
function emit(kind,extra={}){if(!alive)throw Error('User script document closed');if(queue.length>=128)throw Error('User script message queue full');queue.push({pq:1,kind,...extra});}
function event(){const listeners=new Set();return {addListener:fn=>listeners.add(fn),removeListener:fn=>listeners.delete(fn),hasListener:fn=>listeners.has(fn),hasListeners:()=>listeners.size>0,emit:(...args)=>{for(const fn of listeners)try{fn(...args);}catch(_){failed++;}}};}
const onMessage=event(),onConnect=event();
const chrome={runtime:{id:config.id,lastError:undefined,onMessage,onConnect,
 getURL:path=>'chrome-extension://'+config.id+'/'+String(path||'').replace(/^\//,''),
 getPlatformInfo:callback=>{const value={os:'android',arch:'arm64',nacl_arch:'arm'};if(callback)callback(value);else return Promise.resolve(value);}
}};
function callback(promise,fn){if(typeof fn!=='function')return promise;
 promise.then(value=>fn(value),error=>{chrome.runtime.lastError={message:error.message};try{fn();}finally{chrome.runtime.lastError=undefined;}});
}
chrome.runtime.sendMessage=(...args)=>{
 const done=typeof args.at(-1)==='function'?args.pop():undefined;
 if(typeof args[0]==='string'&&args.shift()!==config.id)return callback(Promise.reject(Error('External extension messaging unavailable')),done);
 if(!config.messaging)return callback(Promise.reject(Error('User script world messaging is disabled')),done);
 const message=json(args[0]);return callback(new Promise((resolve,reject)=>{
  const requestId=++serial,timer=setTimeout(()=>{pending.delete(requestId);reject(Error('User script message timed out'));},15000);
  pending.set(requestId,{resolve,reject,timer});emit('runtimeMessage',{requestId,message});
 }),done);
};
function end(id,error,notify){const item=ports.get(id);if(!item)return;ports.delete(id);clearTimeout(item.timer);item.closed=true;
 if(notify){chrome.runtime.lastError=error?{message:error}:undefined;try{item.port.onDisconnect.emit(item.port);}finally{chrome.runtime.lastError=undefined;}}}
function port(id,name,sender,outgoing){
 const item={closed:false,timer:0,port:{name,onMessage:event(),onDisconnect:event()}};
 if(sender)item.port.sender=sender;
 item.port.postMessage=message=>{if(item.closed)throw Error('Port disconnected');emit('portMessage',{portId:id,message:json(message)});};
 item.port.disconnect=()=>{if(item.closed)return;end(id,null,false);emit('portDisconnect',{portId:id});};
 ports.set(id,item);if(outgoing)item.timer=setTimeout(()=>{emit('portDisconnect',{portId:id});end(id,'Port connection timed out',true);},15000);
 return item.port;
}
chrome.runtime.connect=(id,info)=>{
 if(typeof id==='object'){info=id;id=undefined;}
 if(id!==undefined&&id!==config.id)throw Error('External extension connection unavailable');
 if(!config.messaging)throw Error('User script world messaging disabled');
 const name=info?.name??'';if(typeof name!=='string'||name.length>256)throw TypeError('Invalid port name');
 const key='user-port-'+documentId+'-'+(++serial),value=port(key,name,null,true);emit('portOpen',{portId:key,name});return value;
};
phase='runtime';
// U4 may expose a non-configurable window.chrome. Preserve it and install only our runtime.
const nativeChrome=globalThis.chrome;
if(nativeChrome&&(typeof nativeChrome==='object'||typeof nativeChrome==='function')){
 const descriptor=Object.getOwnPropertyDescriptor(nativeChrome,'runtime');
 Object.defineProperty(nativeChrome,'runtime',{value:chrome.runtime,writable:true,configurable:true});
 restoreRuntime=()=>{if(nativeChrome.runtime!==chrome.runtime)return;if(descriptor)Object.defineProperty(nativeChrome,'runtime',descriptor);else delete nativeChrome.runtime;};
}else{
 const descriptor=Object.getOwnPropertyDescriptor(globalThis,'chrome');
 Object.defineProperty(globalThis,'chrome',{value:chrome,writable:true,configurable:true});
 restoreRuntime=()=>{if(globalThis.chrome!==chrome)return;if(descriptor)Object.defineProperty(globalThis,'chrome',descriptor);else delete globalThis.chrome;};
}
function receive(data){
 if(!alive||!data||data.pq!==1)return;
 if(data.kind==='response'){const entry=pending.get(data.requestId);if(!entry)return;pending.delete(data.requestId);clearTimeout(entry.timer);if(data.error)entry.reject(Error(data.error));else entry.resolve(data.value);}
 else if(data.kind==='deliver'){
  let answered=false,waiting=false;const reply=value=>{if(answered)return;answered=true;emit('messageResult',{requestId:data.requestId,value:json(value)});};
  for(const fn of listeners){try{const result=fn(data.message,data.sender,reply);if(result===true)waiting=true;else if(result?.then){waiting=true;result.then(reply,()=>reply({error:'User script listener failed'}));}}catch(_){failed++;}}
  if(!answered&&!waiting)reply(undefined);
 }else if(data.kind==='portConnect'){
  if(!onConnect.hasListeners()){emit('portAccepted',{portId:data.portId,ok:false});return;}
  const value=port(data.portId,data.name,data.sender,false);onConnect.emit(value);emit('portAccepted',{portId:data.portId,ok:true});
 }else{const item=ports.get(data.portId);if(!item)return;
  if(data.kind==='portReady')clearTimeout(item.timer);
  if(data.kind==='portMessage')item.port.onMessage.emit(data.message,item.port);
  if(data.kind==='portClosed')end(data.portId,data.error,true);
 }
}
chrome.runtime.onMessage={addListener:fn=>listeners.add(fn),removeListener:fn=>listeners.delete(fn),hasListener:fn=>listeners.has(fn),hasListeners:()=>listeners.size>0};
function close(key){if(key!==config.key||!alive)return;alive=false;
 for(const request of pending.values()){clearTimeout(request.timer);request.reject(Error('User script document closed'));}pending.clear();
 for(const id of Array.from(ports.keys()))end(id,'User script document closed',true);
 queue.length=0;
 restoreRuntime();
}
phase='document';
const api={revision:config.revision,close,isAlive:()=>alive,
 exchange(key,expected,incoming){
  if(key!==config.key||!alive)return null;
  if(expected&&expected!==documentId)return {stale:true,document:documentId};
  for(const data of incoming||[])receive(data);
  return {document:documentId,url:location.href,initialURL,ready:document.readyState,messages:queue.splice(0,32),started,completed,failed,authorized};
 },
 authorize(key,expected=documentId){
  if(key!==config.key||expected!==documentId||!alive||authorized)return false;authorized=true;
  const run=registration=>{
   if(!alive||executed.has(registration.id))return;executed.add(registration.id);started++;
   try{registration.run();completed++;}catch(error){failed++;emit('userScriptFault',{type:/^[A-Za-z]+$/.test(error?.name)?error.name:'Error'});}
  };
  for(const registration of registrations){
   if(!registration.matches(initialURL))continue;
   if(registration.runAt==='document_start')run(registration);
   else if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',()=>registration.runAt==='document_idle'?setTimeout(()=>run(registration),0):run(registration),{once:true});
   else registration.runAt==='document_idle'?setTimeout(()=>run(registration),0):run(registration);
  }
  return true;
 }
};
Object.defineProperty(globalThis,slot,{value:api,configurable:true});
addEventListener('pagehide',()=>close(config.key),{once:true});
note({state:'ready',phase:'ready'});
}catch(error){restoreRuntime();note({state:'initialization_failed',phase,type:/^[A-Za-z]+$/.test(error?.name)?error.name:'Error'});} 
}
