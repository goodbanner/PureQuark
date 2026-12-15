/* Manual offscreen/Clients subset. This does not register or impersonate a Service Worker. */
(()=>{
'use strict';
self.__PQ_INSTALL_OFFSCREEN=({config,chrome,complete,request})=>{
 if(config.offscreen){
  // The original offscreen package uses this event surface for transferred MessagePorts.
  // There is no controller, registration, activation or network interception behind it.
  const events=new EventTarget(),surface={controller:null,onmessage:null,
   addEventListener:events.addEventListener.bind(events),removeEventListener:events.removeEventListener.bind(events)};
  for(const name of ['register','getRegistration','getRegistrations'])surface[name]=()=>Promise.reject(Error('Service Worker registration is unavailable in the manual offscreen host'));
  Object.defineProperty(navigator,'serviceWorker',{value:surface,configurable:true});
  return (data,ports)=>{
   const event=new MessageEvent('message',{data,ports});
   events.dispatchEvent(event);if(typeof surface.onmessage==='function')surface.onmessage(event);
  };
 }
 if(!config.worker)return null;
 if(config.manifest.permissions?.includes('offscreen')){
  chrome.offscreen={
   Reason:Object.freeze({BLOBS:'BLOBS',DOM_PARSER:'DOM_PARSER'}),
   createDocument:(parameters,callback)=>complete(()=>request('offscreen.create',parameters),callback,'offscreen.createDocument'),
   closeDocument:callback=>complete(()=>request('offscreen.close'),callback,'offscreen.closeDocument'),
   hasDocument:callback=>complete(()=>request('offscreen.has'),callback,'offscreen.hasDocument')
  };
 }
 // Only actual documents owned by this backend are enumerated. Ordinary browser tabs are excluded.
 function client(value){return Object.freeze({id:value.id,url:value.url,type:'window',frameType:'none',
  postMessage(message,transfer=[]){
   if(!Array.isArray(transfer))transfer=transfer?.transfer||[];
   self.postMessage({pq:1,kind:'offscreenClientPost',contextId:value.id,message},transfer);
  }});}
 self.clients=Object.freeze({
  async matchAll(options={}){
   if(options.type&&!['window','all'].includes(options.type))return [];
   return (await request('offscreen.clients')).map(client);
  },
  async get(id){const value=(await request('offscreen.clients')).find(value=>value.id===id);return value?client(value):undefined;},
  claim:()=>Promise.reject(Error('Clients.claim requires a real Service Worker'))
 });
 return null;
};
})();
