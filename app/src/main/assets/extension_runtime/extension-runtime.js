/* Manual compatibility host. No Chrome extension service is implied by this worker. */
(() => {
'use strict';
const config=self.__PQ_CONFIG;delete self.__PQ_CONFIG;
const unsupported=new Set();
const manifest=config.manifest,base=config.base;
const extensionOrigin='chrome-extension://'+config.id;
const pending=new Map();let serial=0;
const pageTransport=self.__PQ_PAGE_TRANSPORT;delete self.__PQ_PAGE_TRANSPORT;
const nativeImport=config.worker?self.importScripts.bind(self):null;
function report(kind,extra={}){const data=Object.assign({pq:1,kind},extra);if(config.worker)self.postMessage(data);else pageTransport.send(data);}
const diagnostics=config.console?self.__PQ_CREATE_DIAGNOSTICS():null;delete self.__PQ_CREATE_DIAGNOSTICS;
function reportFault(error,code,extra={}){
 const details=diagnostics?.describe(error,code,extra)||{code,type:error?.name||'Error',line:Number(extra.line)||0,column:Number(extra.column)||0};
 report('error',details);
}
// Retain only known startup milestones, never arbitrary extension console text or script contents.
if(config.console&&config.worker){
 const milestones=new Map([
  ['bg: listeners registered!','listeners_registered'],['bg: init tab handling','tab_handling'],
  ['bg: init storage handling','storage_handling'],['bg: init config','config'],
  ['bg: init user agent infos','user_agent'],['bg: init script injection handling','script_injection']
 ]);
 for(const level of ['debug','log','info','warn','error']){
  const output=console[level].bind(console);console[level]=(...args)=>{
   const first=typeof args[0]==='string'?args[0]:'';let stage=milestones.get(first);
   if(first.startsWith('bg: ready! [sessionStart='))stage='ready';
   if(first.startsWith('Storage: use ')){
    const type=first.slice(13);if(['memory','indexedDB','localStorage','storage.local','storage.session'].includes(type))stage='storage_'+type.replaceAll('.','_');
   }
   if(stage)report('runtimeStep',{stage});
   output(...args);
  };
 }
}
function note(api){if(unsupported.size<80&&!unsupported.has(api)){unsupported.add(api);report('unsupported',{api});}}
function event(api,supported=false){const listeners=new Set();return {
 addListener(fn){if(typeof fn!=='function')throw TypeError('Listener must be a function');listeners.add(fn);if(!supported)note(api);},
 removeListener(fn){listeners.delete(fn);},hasListener(fn){return listeners.has(fn);},hasListeners(){return listeners.size>0;},
 emit(...args){return Array.from(listeners,fn=>{try{
  const result=fn(...args);
  return result&&typeof result.then==='function'?Promise.resolve(result).catch(error=>{diagnostics?.tag(error,api,'event_listener');throw error;}):result;
 }catch(error){diagnostics?.tag(error,api,'event_listener');reportFault(error,'event_listener');}});},listeners
};}
const chrome={runtime:{id:config.id,lastError:undefined}};self.chrome=chrome;
function complete(operation,callback,api='unknown',stage='api_call'){
 const execute=()=>Promise.resolve().then(operation).catch(error=>{diagnostics?.tag(error,api,stage);throw error;});
 if(typeof callback!=='function')return execute();
 const invoke=value=>{try{return callback(value);}catch(error){diagnostics?.tag(error,api,'api_callback');throw error;}};
 execute().then(invoke,error=>{
  chrome.runtime.lastError={message:String(error&&error.message||error)};
  try{invoke();}finally{chrome.runtime.lastError=undefined;}
 });
}
function reject(api){return (...args)=>{note(api);const callback=args.findLast(value=>typeof value==='function');
 return complete(()=>{throw Error('Not implemented by PureQuark: '+api);},callback,api,'unsupported_api');};}
function hostRequest(operation,parameters){return new Promise((resolve,reject)=>{
 const requestId=++serial,timer=setTimeout(()=>{pending.delete(requestId);reject(Error('Extension host request timed out'));},12000);
 pending.set(requestId,{resolve,reject,timer});report('hostRequest',{requestId,operation,parameters});
});}
const offscreenDispatch=self.__PQ_INSTALL_OFFSCREEN?.({config,chrome,complete,request:hostRequest});delete self.__PQ_INSTALL_OFFSCREEN;
self.__PQ_INSTALL_USER_SCRIPTS?.({config,chrome,complete,request:hostRequest});delete self.__PQ_INSTALL_USER_SCRIPTS;
function resource(path=''){
 const value=String(path).replace(/^\//,'');
 if(value.split('/').some(part=>part==='..'||part==='.')||/[\\\u0000-\u001f]/.test(value)||/^[a-z][a-z0-9+.-]*:/i.test(value))throw Error('Invalid extension resource');
 return base+'ext/'+value;
}
if(config.worker)self.importScripts=(...paths)=>nativeImport(...paths.map(path=>{
 const value=String(path);
 if(value.startsWith(extensionOrigin+'/'))return resource(value.slice(extensionOrigin.length+1));
 if(value.startsWith(base+'ext/'))return value;
 if(value.startsWith('/'))return resource(value);
 const resolved=new URL(value,resource(config.background));
 if(!resolved.href.startsWith(base+'ext/'))throw Error('External importScripts is unavailable');
 return resolved.href;
}));
const nativeFetch=self.fetch.bind(self);
const networkFetch=self.__PQ_INSTALL_NETWORK?.({config,nativeFetch})||nativeFetch;delete self.__PQ_INSTALL_NETWORK;
self.fetch=(input,options)=>{
 if(typeof input==='string'&&input.startsWith(extensionOrigin+'/'))input=resource(input.slice(extensionOrigin.length+1));
 return networkFetch(input,options);
};
const changed=event('storage.onChanged',true);
const localChanged=event('storage.local.onChanged',true);
let storageSequence=0,storageQueue=Promise.resolve();
function storageError(code,method,requestId,http=0){return Object.assign(Error('Extension storage: '+code),{code,method,requestId,http});}
async function storageRequest(method,argument,reopen=false){
 const requestId=++storageSequence,controller=new AbortController(),timer=setTimeout(()=>controller.abort(),5000);
 let response;
 try{
  response=await nativeFetch(base+(reopen?'_pq/storage-reopen':'_pq/storage'),{method:'POST',
   headers:{'Content-Type':'application/json'},signal:controller.signal,body:JSON.stringify({method,argument,requestId})});
  if(!response.ok)throw storageError('http_rejected',method,requestId,response.status);
  let result;try{result=await response.json();}catch(_){throw storageError('response_json',method,requestId,response.status);}
  if(result.requestId!==requestId)throw storageError('request_mismatch',method,requestId,response.status);
  if(!result.ok)throw storageError(/^[a-z_]{1,48}$/.test(result.code)?result.code:'server_failure',method,requestId,response.status);
  return result.value;
 }catch(error){
  if(error&&error.code&&typeof error.requestId==='number')throw error;
  throw storageError(error&&error.name==='AbortError'?'timeout':'transport',method,requestId,response?response.status:0);
 }finally{clearTimeout(timer);}
}
function storage(method,argument,reopen=false){
 const result=storageQueue.then(()=>storageRequest(method,argument,reopen));
 storageQueue=result.catch(()=>{});return result;
}
const area={onChanged:localChanged};for(const method of ['get','getKeys','set','remove','clear','getBytesInUse'])area[method]=(argument,callback)=>{
 if(typeof argument==='function'){callback=argument;argument=undefined;}
 // Snapshot arguments at call time, before another task can mutate them.
 try{if(argument!==undefined)argument=JSON.parse(JSON.stringify(argument));}catch(_){return complete(()=>{throw storageError('invalid_argument',method,-1);},callback);}
 return complete(async()=>{const value=await storage(method,argument);if(['set','remove','clear'].includes(method)){
  if(Object.keys(value).length){
   setTimeout(()=>{localChanged.emit(structuredClone(value));changed.emit(structuredClone(value),'local');},0);
  }return;
 }return value;},callback,'storage.local.'+method);
};
const onMessage=event('runtime.onMessage',true);
const onUserScriptMessage=event('runtime.onUserScriptMessage',true);
const ports=self.__PQ_CREATE_PORTS({emit:report,event,unsupported:note,lastError:(message,action)=>{
 chrome.runtime.lastError=message?{message}:undefined;try{action();}finally{chrome.runtime.lastError=undefined;}
}});delete self.__PQ_CREATE_PORTS;
chrome.runtime=Object.assign(chrome.runtime,{
 getManifest:()=>structuredClone(manifest),getURL:(path='')=>extensionOrigin+'/'+String(path).replace(/^\//,''),
 getPlatformInfo:callback=>complete(()=>({os:'android',arch:'arm64',nacl_arch:'arm'}),callback),
 getContexts:(filter,callback)=>{if(typeof filter==='function'){callback=filter;filter={};}
  return complete(()=>hostRequest('runtime.contexts',filter||{}),callback,'runtime.getContexts');},
 onMessage,onUserScriptMessage,onConnect:ports.onConnect,onUserScriptConnect:ports.onUserScriptConnect,
 sendMessage:(...args)=>{
  let callback=typeof args.at(-1)==='function'?args.pop():undefined;
  if(typeof args[0]==='string'){
   if(args.shift()!==config.id)return complete(()=>{throw Error('External extension messaging is unavailable');},callback);
  }
 return complete(()=>new Promise((resolve,reject)=>{
   const id=++serial;
   // Tampermonkey's offscreen port transport legitimately holds one long-poll response.
   // It is released by a later poll or context teardown, not by the normal five-second deadline.
   const longPoll=args[0]?.target==='offscreen'&&args[0]?.method==='offscreen'&&args[0]?.request?.action==='port';
   const timer=longPoll?null:setTimeout(()=>{pending.delete(id);reject(Error('runtime.sendMessage timed out'));},5000);
   pending.set(id,{resolve,reject,timer});report('runtimeMessage',{requestId:id,message:args[0]});
  }),callback,'runtime.sendMessage');
 },
 connect:ports.connect,setUninstallURL:reject('runtime.setUninstallURL'),reload:reject('runtime.reload')
});
for(const name of ['onMessageExternal','onConnectExternal','onInstalled','onUpdateAvailable','onStartup'])chrome.runtime[name]=event('runtime.'+name,['onInstalled','onStartup'].includes(name));
chrome.storage={local:area,onChanged:changed};
chrome.storage.sync=Object.fromEntries(['get','set','remove','clear','getBytesInUse'].map(name=>[name,reject('storage.sync.'+name)]));
// There is no enterprise policy provider in this host. Managed storage is empty and read-only.
chrome.storage.managed={get:(keys,callback)=>complete(()=>keys&&typeof keys==='object'&&!Array.isArray(keys)?structuredClone(keys):{},callback),
 getBytesInUse:(keys,callback)=>complete(()=>0,callback)};
for(const name of ['set','remove','clear'])chrome.storage.managed[name]=reject('storage.managed.'+name);
// Session storage belongs to this manual worker lifetime, separately from persistent local data.
const session={};chrome.storage.session={};
for(const method of ['get','set','remove','clear','getBytesInUse'])chrome.storage.session[method]=(argument,callback)=>{
 if(typeof argument==='function'){callback=argument;argument=undefined;}
 return complete(()=>{
  if(method==='get'){
   const result={};const keys=argument==null?Object.keys(session):typeof argument==='string'?[argument]:Array.isArray(argument)?argument:Object.keys(argument);
   for(const key of keys){if(Object.hasOwn(session,key))result[key]=structuredClone(session[key]);else if(argument&&typeof argument==='object'&&!Array.isArray(argument))result[key]=argument[key];}
   return result;
  }
  if(method==='getBytesInUse'){const keys=argument==null?Object.keys(session):typeof argument==='string'?[argument]:argument;
   return keys.filter(key=>Object.hasOwn(session,key)).reduce((size,key)=>size+new TextEncoder().encode(key+JSON.stringify(session[key])).length,0);}
  const changes={};const keys=method==='set'?Object.keys(argument):method==='clear'?Object.keys(session):Array.isArray(argument)?argument:[argument];
  for(const key of keys){const oldValue=session[key];if(method==='set')session[key]=structuredClone(argument[key]);else delete session[key];
   if(JSON.stringify(oldValue)!==JSON.stringify(session[key]))changes[key]={oldValue,newValue:session[key]};}
  if(Object.keys(changes).length)changed.emit(changes,'session');
 },callback);
};
const messages=config.messages||{};
chrome.i18n={getUILanguage:()=>config.language,getAcceptLanguages:callback=>complete(()=>[config.language],callback),
 getMessage:(name,substitutions)=>{
  const item=messages[name]||messages[String(name).toLowerCase()];if(!item)return '';
  let text=String(item.message||'');const values=Array.isArray(substitutions)?substitutions:[substitutions];
  for(const [key,placeholder]of Object.entries(item.placeholders||{}))text=text.replace(new RegExp('\\$'+key+'\\$','gi'),placeholder.content||'');
  return text.replace(/\$([1-9])/g,(_,index)=>values[Number(index)-1]??'').replace(/\$\$/g,'$');
 }};
chrome.extension={inIncognitoContext:false,isAllowedFileSchemeAccess:callback=>complete(()=>false,callback)};
async function permissions(value={}){
 const response=await nativeFetch(base+'_pq/network',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({op:'permissions',value})});
 const result=await response.json();if(!response.ok||!result.ok)throw Error('Extension permissions unavailable');return result;
}
chrome.permissions={contains:(value,callback)=>complete(async()=>(await permissions(value)).contains,callback),
 getAll:callback=>complete(async()=>{const result=await permissions();return {permissions:result.permissions,origins:result.origins};},callback),
 request:reject('permissions.request'),onAdded:event('permissions.onAdded'),onRemoved:event('permissions.onRemoved')};
async function hostTabs(){
 const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),5000);
 try{const response=await nativeFetch(base+'_pq/session',{method:'POST',headers:{'Content-Type':'application/json'},signal:controller.signal,body:JSON.stringify({op:'tabs'})});
  const result=await response.json();if(!response.ok||!result.ok)throw Error('Host tabs unavailable');return result.snapshot.tabs;
 }finally{clearTimeout(timer);}
}
function tabMatches(tab,query){
 for(const key of Object.keys(query))if(!['active','currentWindow','lastFocusedWindow','windowId','status','url','incognito','highlighted'].includes(key))throw Error('Unsupported tabs.query filter: '+key);
 if(query.currentWindow===false||query.lastFocusedWindow===false)return false;
 for(const key of ['active','incognito','highlighted','status','windowId'])if(key in query&&!(key==='windowId'&&query[key]===-2)&&tab[key]!==query[key])return false;
 if(query.url!==undefined){const patterns=Array.isArray(query.url)?query.url:[query.url];
  if(!patterns.some(pattern=>{if(typeof pattern!=='string')throw TypeError('Invalid URL pattern');if(pattern==='<all_urls>')return /^https?:/.test(tab.url);
   const parts=pattern.match(/^(\*|https?):\/\/(\*|\*\.[A-Za-z0-9.-]+|[A-Za-z0-9.-]+)(\/[^#]*)$/);
   if(!parts)throw Error('Unsupported tabs URL pattern');
   const url=new URL(tab.url),host=parts[2].toLowerCase();
   if(parts[1]!=='*'&&url.protocol!==parts[1]+':')return false;
   if(host!=='*'&&!(host.startsWith('*.')?(url.hostname===host.slice(2)||url.hostname.endsWith(host.slice(1))):url.hostname===host))return false;
   return new RegExp('^'+parts[3].replace(/[.+?^${}()|[\]\\]/g,'\\$&').replaceAll('*','.*')+'$').test(url.pathname+url.search);}))return false;
 }return true;
}
chrome.tabs={query:(query,callback)=>complete(async()=>{if(!query||typeof query!=='object')throw TypeError('Invalid tabs query');return (await hostTabs()).filter(tab=>tabMatches(tab,query));},callback,'tabs.query'),
 get:(id,callback)=>complete(async()=>{const tab=(await hostTabs()).find(tab=>tab.id===id);if(!tab)throw Error('No tab with id: '+id);return tab;},callback,'tabs.get')};
chrome.tabs.create=(properties,callback)=>complete(()=>hostRequest('tabs.create',{properties}),callback,'tabs.create');
chrome.tabs.update=(id,properties,callback)=>{if(typeof id==='object'){callback=properties;properties=id;id=undefined;}return complete(()=>hostRequest('tabs.update',{id,properties}),callback,'tabs.update');};
chrome.tabs.remove=(ids,callback)=>complete(()=>hostRequest('tabs.remove',{ids:Array.isArray(ids)?ids:[ids]}),callback,'tabs.remove');
chrome.runtime.openOptionsPage=callback=>complete(async()=>{
 const path=manifest.options_ui?.page||manifest.options_page;if(!path)throw Error('Extension has no options page');
 await hostRequest('tabs.create',{properties:{url:chrome.runtime.getURL(path),active:true}});
},callback,'runtime.openOptionsPage');
for(const name of ['sendMessage','reload','connect'])chrome.tabs[name]=reject('tabs.'+name);
chrome.declarativeNetRequest={};
for(const name of ['getSessionRules','updateSessionRules','isRegexSupported'])chrome.declarativeNetRequest[name]=(argument,callback)=>{
 if(typeof argument==='function'){callback=argument;argument={};}
 return complete(()=>hostRequest('declarativeNetRequest.'+name,argument||{}),callback,'declarativeNetRequest.'+name);
};
for(const name of ['onUpdated','onRemoved','onActivated','onReplaced'])chrome.tabs[name]=event('tabs.'+name,name!=='onReplaced');
chrome.windows={getAll:(options,callback)=>{if(typeof options==='function')callback=options;return complete(()=>[],callback);},onRemoved:event('windows.onRemoved')};
chrome.webNavigation={};for(const name of ['onBeforeNavigate','onCommitted','onCompleted','onErrorOccurred','onHistoryStateUpdated','onReferenceFragmentUpdated'])chrome.webNavigation[name]=event('webNavigation.'+name,['onBeforeNavigate','onCompleted','onErrorOccurred'].includes(name));
chrome.webRequest={OnBeforeSendHeadersOptions:{EXTRA_HEADERS:'extraHeaders'},handlerBehaviorChanged:callback=>complete(()=>undefined,callback)};
for(const name of ['onBeforeRequest','onHeadersReceived','onBeforeRedirect','onResponseStarted','onCompleted','onErrorOccurred']){
 const target=event('webRequest.'+name,true),filters=new Map(),add=target.addListener,remove=target.removeListener;
 target.addListener=(fn,filter={},extra=[])=>{
  if(extra.includes('blocking')||extra.includes('asyncBlocking'))throw Error('Blocking webRequest is not supported; use declarative navigation rules');
  if(Object.keys(filter).some(key=>!['urls','types','tabId','windowId'].includes(key)))throw Error('Unsupported webRequest filter');
  filters.set(fn,filter);add(fn);
 };
 target.removeListener=fn=>{filters.delete(fn);remove(fn);};
 target.dispatch=details=>{
  if(!manifest.permissions?.includes('webRequest')||!(manifest.host_permissions||[]).some(pattern=>{try{return tabMatches({url:details.url},{url:pattern});}catch{return false;}}))return;
  for(const fn of target.listeners){const f=filters.get(fn)||{};
  if(f.types&&!f.types.includes(details.type)||f.tabId!==undefined&&f.tabId!==details.tabId||f.windowId!==undefined&&f.windowId!==1)continue;
  if(f.urls&&!f.urls.some(pattern=>{try{return tabMatches({url:details.url},{url:pattern});}catch{return false;}}))continue;
  try{const value=fn(details);if(value?.then)value.catch(error=>reportFault(error,'event_listener'));}catch(error){reportFault(error,'event_listener');}
 }};chrome.webRequest[name]=target;
}
chrome.webRequest.onBeforeSendHeaders=event('webRequest.onBeforeSendHeaders');
chrome.action={onClicked:event('action.onClicked',true)};
for(const name of ['setIcon','setTitle','getTitle','setPopup','getPopup','setBadgeText','getBadgeText','setBadgeBackgroundColor','getBadgeBackgroundColor','setBadgeTextColor','getBadgeTextColor','isEnabled','enable','disable'])chrome.action[name]=(argument,callback)=>{
 if(typeof argument==='function'){callback=argument;argument={};}
 if(['enable','disable','isEnabled'].includes(name)&&typeof argument==='number')argument={tabId:argument};
 return complete(async()=>{
  if(name==='setIcon'&&argument?.path){
   const normalize=path=>{
    if(typeof path!=='string')throw TypeError('Invalid action icon path');
    if(path.startsWith(extensionOrigin+'/'))return path.slice(extensionOrigin.length+1);
    if(path.startsWith(base+'ext/'))return path.slice((base+'ext/').length);
    return path;
   };
   const path=typeof argument.path==='string'?normalize(argument.path):Object.fromEntries(Object.entries(argument.path).map(([size,path])=>[size,normalize(path)]));
   argument={...argument,path};
  }
  if(name==='setIcon'&&argument?.imageData){
   let pixels=argument.imageData;if(!Number.isInteger(pixels.width)){
    const entry=Object.entries(pixels).sort((a,b)=>Math.abs(Number(a[0])-32)-Math.abs(Number(b[0])-32))[0];pixels=entry?.[1];
   }
   if(!pixels||!Number.isInteger(pixels.width)||!Number.isInteger(pixels.height)||pixels.width<1||pixels.height<1||pixels.width>256||pixels.height>256)throw Error('Invalid action ImageData');
   let canvas,encoded;
   if(typeof OffscreenCanvas==='function'){
    canvas=new OffscreenCanvas(pixels.width,pixels.height);canvas.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(pixels.data),pixels.width,pixels.height),0,0);
    const bytes=new Uint8Array(await(await canvas.convertToBlob({type:'image/png'})).arrayBuffer());encoded=btoa(Array.from(bytes,x=>String.fromCharCode(x)).join(''));
   }else if(!config.worker){canvas=document.createElement('canvas');canvas.width=pixels.width;canvas.height=pixels.height;canvas.getContext('2d').putImageData(pixels,0,0);encoded=canvas.toDataURL('image/png').split(',')[1];}
   else throw Error('ImageData encoding unavailable');
   argument={...(argument.tabId===undefined?{}:{tabId:argument.tabId}),iconData:encoded};
  }
  return hostRequest('action.'+name,argument||{});
 },callback,'action.'+name);
};
chrome.browserAction=chrome.action;
if(!config.worker&&config.popup)self.close=()=>report('popupClose');
chrome.contextMenus={onClicked:event('contextMenus.onClicked')};for(const name of ['create','remove','removeAll','update'])chrome.contextMenus[name]=reject('contextMenus.'+name);
chrome.commands={onCommand:event('commands.onCommand'),getAll:reject('commands.getAll')};
// No browser-owned alarm service exists yet. Exposing a rejecting namespace makes the
// original scheduler select it, fail its initial getAll, and keep its startup mutex locked.
// Absence lets the unmodified extension select its own session-lifetime timer fallback.
chrome.idle={queryState:reject('idle.queryState')};
async function deliver(data){
 // Identity is assigned by this session's host, never supplied by an ordinary webpage.
 const sender=data.sender||{id:config.id,url:extensionOrigin+'/_pq/probe.html',origin:extensionOrigin,documentId:config.contextId};
 let answered=false,asyncExpected=false;
 const reply=value=>{if(!answered){answered=true;report('messageResult',{requestId:data.requestId,value});}};
 try{
  for(const listener of (data.userScript?onUserScriptMessage:onMessage).listeners){const result=listener(data.message,sender,reply);
   if(result===true)asyncExpected=true;
   else if(result&&typeof result.then==='function'){asyncExpected=true;result.then(reply,error=>reply({error:String(error)}));}
  }
  if(!answered&&!asyncExpected)reply(undefined);
 }catch(error){report('error',{code:'listener',message:String(error&&error.message||error).slice(0,160)});reply({error:'listener failed'});}
}
function receive(data,transferred=[]){
 if(!data||data.pq!==1)return;
 if(config.offscreen&&data.kind==='offscreenClientMessage'){offscreenDispatch?.(data.message,transferred);return;}
 if(config.worker&&data.kind==='browserEvent'){
  const [api,name]=String(data.name||'').split('.');if(api==='webRequest')chrome.webRequest[name]?.dispatch?.(data.details);
  else if(api==='action'&&name==='onClicked')chrome.action.onClicked.emit(data.details);
 }
 if(config.worker&&data.kind==='hostTabs'){
  for(const item of data.snapshot?.events||[]){const [api,name]=String(item.name||'').split('.');
   if(api==='tabs'&&['onUpdated','onRemoved','onActivated'].includes(name)&&Array.isArray(item.args))chrome.tabs[name].emit(...item.args);
   else if(api==='webNavigation'&&manifest.permissions?.includes('webNavigation')&&Array.isArray(item.args))chrome.webNavigation[name]?.emit(...item.args);
   else if(api==='webRequest'&&Array.isArray(item.args))chrome.webRequest[name]?.dispatch?.(...item.args);
  }
 }
 if(data.kind.startsWith('port'))ports.receive(data);
 if(data.kind==='deliver')deliver(data);
 if(data.kind==='storageCheck')storageProbe(data.key,data.expected);
 if(data.kind==='storageResume')storageResume(data.key,data.expected);
 if(data.kind==='response'){
  const request=pending.get(data.requestId);if(!request)return;pending.delete(data.requestId);clearTimeout(request.timer);
  if(data.error)request.reject(Error(data.error));else request.resolve(data.value);
 }
}
if(config.worker)self.addEventListener('message',event=>receive(event.data));else pageTransport.listen(receive);
async function storageProbe(key,expected){
 if(typeof key!=='string'||!/^__purequark_runtime_probe_[a-f0-9-]{36}$/.test(key)||typeof expected!=='string')return;
 const steps={};let stage='write_promise',failure=null;
 function step(name,ok,extra={}){steps[name]=ok;report('storageStep',Object.assign({stage:name,ok},extra));}
 async function check(name,operation){stage=name;const ok=await operation();step(name,ok);if(!ok)throw storageError('value_mismatch',name,-1);}
 async function readMatches(argument,reopen=false){
  const result=reopen?await storage('get',argument,true):await chrome.storage.local.get(argument);
  const actual=result&&result[key];const ok=actual===expected;
  if(!ok)report('storageStep',{stage:stage+'_shape',ok:false,hasKey:!!result&&Object.hasOwn(result,key),
   actualType:actual===null?'null':Array.isArray(actual)?'array':typeof actual});
  return ok;
 }
 try{
  await check('write_promise',async()=>{await chrome.storage.local.set({[key]:expected});return true;});
  await check('read_string',()=>readMatches(key));
  await check('read_array',()=>readMatches([key]));
  await check('read_all',()=>readMatches(null));
  await check('read_reopen',()=>readMatches(key,true));
  await check('get_keys',async()=>(await chrome.storage.local.getKeys()).includes(key));
  await check('write_callback',()=>new Promise((resolve,reject)=>chrome.storage.local.set({[key]:expected},()=>{
   if(chrome.runtime.lastError)reject(storageError('callback_error',stage,-1));else resolve(true);
  })));
  await check('read_callback',()=>new Promise((resolve,reject)=>chrome.storage.local.get(key,value=>{
   if(chrome.runtime.lastError)reject(storageError('callback_error',stage,-1));else resolve(value&&value[key]===expected);
  })));
  await check('read_default',async()=>{await chrome.storage.local.remove(key);
   return (await chrome.storage.local.get({[key]:expected}))[key]===expected;});
  await check('write_persist',async()=>{await chrome.storage.local.set({[key]:expected});return true;});
 }catch(error){
  failure={stage,code:error&&/^[a-z_]{1,48}$/.test(error.code)?error.code:'exception',
   http:typeof error.http==='number'?error.http:0,requestId:typeof error.requestId==='number'?error.requestId:-1,
   type:error&&/^[A-Za-z]{1,48}$/.test(error.name)?error.name:'Error'};
  step(stage,false,failure);
 }
 // Leave exactly one random probe key for the next worker, and remove it there.
 if(failure){try{await chrome.storage.local.remove(key);step('cleanup_failed_probe',true);}catch(error){step('cleanup_failed_probe',false,{code:error.code||'exception'});}}
 report('storageResult',{ok:failure===null,steps,failure});
}
async function storageResume(key,expected){
 if(typeof key!=='string'||!/^__purequark_runtime_probe_[a-f0-9-]{36}$/.test(key)||typeof expected!=='string')return;
 let ok=false,stage='read_new_worker',failure=null;
 try{
  ok=(await chrome.storage.local.get(key))[key]===expected;
  report('storageStep',{stage,ok});if(!ok)throw storageError('value_mismatch',stage,-1);
  stage='read_reopened_store';ok=(await storage('get',key,true))[key]===expected;
  report('storageStep',{stage,ok});if(!ok)throw storageError('value_mismatch',stage,-1);
 }catch(error){ok=false;failure={stage,code:error.code||'exception',http:error.http||0,requestId:error.requestId||-1};report('storageStep',Object.assign({ok:false},failure));}
 try{
  await chrome.storage.local.remove(key);
  const absent=!Object.hasOwn(await chrome.storage.local.get(key),key);
  report('storageStep',{stage:'cleanup_verify',ok:absent});ok=ok&&absent;
 }catch(error){ok=false;report('storageStep',{stage:'cleanup_verify',ok:false,code:error.code||'exception',http:error.http||0});}
 report('storageResumeResult',{ok,failure});
}
self.addEventListener('error',event=>reportFault(event.error,config.worker?'worker_error':'page_error',{
 line:Number(event.lineno)||0,column:Number(event.colno)||0}));
self.addEventListener('unhandledrejection',event=>{reportFault(event.reason,'unhandled_rejection');event.preventDefault();});
if(config.worker)try{
 if(config.background)importScripts(resource(config.background));
 if(config.lifecycle?.installed)chrome.runtime.onInstalled.emit(structuredClone(config.lifecycle.installed));
 if(config.lifecycle?.startup)chrome.runtime.onStartup.emit();
 report('lifecycleDelivered');
 report('loaded',{listeners:onMessage.listeners.size,worker:true});
}catch(error){reportFault(error,'background_import',{stage:'background_import'});}
else{
 if(config.popup){
  addEventListener('click',event=>{
   if(event.defaultPrevented||event.button!==0||event.ctrlKey||event.metaKey||event.shiftKey||event.altKey)return;
   const anchor=event.target?.closest?.('a[href]');if(!anchor)return;
   const target=new URL(anchor.getAttribute('href'),location.href);
   if(!['http:','https:'].includes(target.protocol)||target.origin===location.origin)return;
   event.preventDefault();chrome.tabs.create({url:target.href,active:true}).then(()=>self.close(),error=>reportFault(error,'popup_navigation'));
  });
  self.open=(url)=>{const target=new URL(String(url),location.href);
   if(!['http:','https:','chrome-extension:'].includes(target.protocol))throw Error('Popup URL unavailable');
   chrome.tabs.create({url:target.href,active:true}).then(()=>self.close(),error=>reportFault(error,'popup_navigation'));return null;};
 }
 let offscreenError=false;
 if(config.offscreen){
  addEventListener('error',()=>{offscreenError=true;});
  addEventListener('load',()=>report('offscreenReady',{ok:!offscreenError&&onMessage.listeners.size>0}),{once:true});
 }
 addEventListener('pagehide',()=>{ports.close();pageTransport.close();},{once:true});
 addEventListener('DOMContentLoaded',()=>{
  const sample=()=>report('pageDom',{elements:document.body?.querySelectorAll('*').length||0});
  sample();setTimeout(sample,1000);setTimeout(sample,4000);
 },{once:true});
 report('pageLoaded',{page:config.page});
}
})();
