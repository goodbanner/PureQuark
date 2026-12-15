/* JSON Port endpoints shared by the manual background and original extension page. */
self.__PQ_CREATE_PORTS=({emit,event,lastError,unsupported,id=self.chrome?.runtime?.id})=>{
 const ports=new Map();
 // Non-secure ancestors can disable randomUUID in loopback iframes; getRandomValues remains available.
 function uniqueId(){
  if(typeof crypto.randomUUID==='function')return crypto.randomUUID();
  const bytes=crypto.getRandomValues(new Uint8Array(16));bytes[6]=(bytes[6]&15)|64;bytes[8]=(bytes[8]&63)|128;
  const hex=Array.from(bytes,value=>value.toString(16).padStart(2,'0')).join('');
  return hex.slice(0,8)+'-'+hex.slice(8,12)+'-'+hex.slice(12,16)+'-'+hex.slice(16,20)+'-'+hex.slice(20);
 }
 function json(value){const text=JSON.stringify(value===undefined?null:value);if(text===undefined||new TextEncoder().encode(text).length>1048576)throw TypeError('Invalid Port message');return JSON.parse(text);}
 function end(id,error,notify){const entry=ports.get(id);if(!entry)return;ports.delete(id);clearTimeout(entry.timer);
  entry.closed=true;if(notify)lastError(error,()=>entry.port.onDisconnect.emit(entry.port));}
 function make(id,name,sender,outgoing){
  const entry={closed:false,timer:null,port:{name,onMessage:event('runtime.Port.onMessage',true),onDisconnect:event('runtime.Port.onDisconnect',true)}};
  if(sender)entry.port.sender=sender;
  entry.port.postMessage=value=>{if(entry.closed)throw Error('Attempting to use a disconnected port object');emit('portMessage',{portId:id,message:json(value)});};
  entry.port.disconnect=()=>{if(entry.closed)return;end(id,null,false);emit('portDisconnect',{portId:id});};
  ports.set(id,entry);
  if(outgoing)entry.timer=setTimeout(()=>{if(ports.has(id)){emit('portDisconnect',{portId:id});end(id,'Port connection timed out',true);}},5000);
  return entry.port;
 }
 const onConnect=event('runtime.onConnect',true);
 const onUserScriptConnect=event('runtime.onUserScriptConnect',true);
 return {onConnect,onUserScriptConnect,
  connect(extensionId,info){
   if(typeof extensionId==='object'){info=extensionId;extensionId=undefined;}
   if(extensionId!==undefined&&extensionId!==id){unsupported('runtime.connect.external');throw Error('External extension messaging is unavailable');}
   if(info!=null&&(typeof info!=='object'||Array.isArray(info)))throw TypeError('Invalid connectInfo');
   const name=info?.name??'';if(typeof name!=='string'||name.length>256)throw TypeError('Invalid Port name');
   const portId=uniqueId(),port=make(portId,name,null,true);emit('portOpen',{portId,name});return port;
  },
  receive(data){
   if(data.kind==='portConnect'){
    const listeners=data.userScript?onUserScriptConnect:onConnect;
    if(!listeners.hasListeners()){emit('portAccepted',{portId:data.portId,ok:false});return;}
    const port=make(data.portId,data.name,data.sender,false);listeners.emit(port);
    emit('portAccepted',{portId:data.portId,ok:true});return;
   }
   const entry=ports.get(data.portId);if(!entry)return;
   if(data.kind==='portReady')clearTimeout(entry.timer);
   if(data.kind==='portMessage')entry.port.onMessage.emit(json(data.message),entry.port);
   if(data.kind==='portClosed')end(data.portId,data.error||null,true);
  },
  close(){for(const id of Array.from(ports.keys())){emit('portDisconnect',{portId:id});end(id,null,false);}}
 };
};
