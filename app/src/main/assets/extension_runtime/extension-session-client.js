/* Retry one acknowledged batch at a time; retries cannot duplicate a committed request. */
(()=>{
'use strict';
const config=self.__PQ_CONSOLE;
self.__PQ_CONNECT_SESSION=({deliver,status})=>{
 const nonce=Array.from(crypto.getRandomValues(new Uint8Array(16)),x=>x.toString(16).padStart(2,'0')).join('');
 let key=null,closed=false,active=null,reset=false,epoch=0,ready=false,sequence=0,pending=null,failures=0,timer=0,waking=false;const queue=[];
 function wake(){
  if(closed||!key||waking||!pending?.wait)return;
  waking=true;request({op:'wake',key}).catch(()=>{}).finally(()=>{waking=false;});
 }
 async function request(value,signal){
  const response=await fetch(config.base+'_pq/session',{method:'POST',headers:{'Content-Type':'application/json'},signal,body:JSON.stringify(value)});
  const result=await response.json();if(!response.ok||!result.ok){const error=Error('Extension session rejected');error.permanent=true;throw error;}return result;
 }
 async function poll(){
  if(closed)return;
  const controller=new AbortController();active=controller;const timeout=setTimeout(()=>controller.abort(),5000);
  try{
   if(!key){const attached=await request({op:'attach',nonce,...(config.ticket?{page:config.page,ticket:config.ticket}:{})},controller.signal);key=attached.key;if(closed){detach();return;}}
   if(!pending){
    if(reset){reset=false;pending={op:'reset',key,sequence:++sequence,epoch};}
    else pending={op:'exchange',key,sequence:++sequence,epoch,wait:true,ready,messages:queue.splice(0,64)};
   }
   const batch=pending,result=await request(batch,controller.signal);
   if(closed)return;pending=null;failures=0;
   if(batch.op==='exchange'){
    ready=result.ready===true;status(result);
    if(batch.epoch===epoch)for(const message of result.messages||[])deliver(message);
   }
  }catch(error){
   if(closed)return;
   if(error.permanent||++failures>=6){status({failed:true,reason:error.permanent?'session_rejected':'retry_exhausted'});close();return;}
   status({reconnecting:true,attempt:failures,reason:error.name==='AbortError'?'timeout':'network'});
  }
  finally{clearTimeout(timeout);active=null;}
  if(!closed){if(failures)timer=setTimeout(poll,Math.min(1000,failures*200));else poll();}
 }
 function detach(){if(key)fetch(config.base+'_pq/session',{method:'POST',headers:{'Content-Type':'application/json'},keepalive:true,body:JSON.stringify({op:'detach',key})}).catch(()=>{});}
 function close(){if(closed)return;closed=true;clearTimeout(timer);active?.abort();queue.length=0;pending=null;detach();}
 poll();return {send(data){if(closed)throw Error('Extension client closed');if(queue.length>=128)throw Error('Extension queue full');queue.push(data);wake();},reset(){epoch++;queue.length=0;reset=true;wake();},close};
};
})();
