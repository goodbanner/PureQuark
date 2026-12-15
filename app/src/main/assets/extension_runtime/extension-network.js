/* Bounded native transport. Credential modes are explicit; the browser adapter supplies its cookie jar. */
(()=>{
'use strict';
self.__PQ_INSTALL_NETWORK=({config,nativeFetch})=>{
 if(!config.network)return nativeFetch;
 const origin=new URL(config.base).origin;
 async function rpc(call){
  const response=await nativeFetch(config.base+'_pq/network',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(call)});
  if(!response.ok)throw TypeError('Extension network transport rejected');
  const result=await response.json();if(!result.ok)throw TypeError('Extension network: '+(result.code||'rejected'));return result;
 }
 return async(input,options)=>{
  const request=new Request(input,options),url=new URL(request.url);
  if(url.origin===origin||!['http:','https:'].includes(url.protocol))return nativeFetch(input,options);
  const signal=request.signal;signal.throwIfAborted();
  const random=crypto.getRandomValues(new Uint8Array(16));
  const id=Array.from(random,value=>value.toString(16).padStart(2,'0')).join('').replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/,'$1-$2-$3-$4-$5');
  const bytes=new Uint8Array(await request.arrayBuffer());
  if(bytes.length>524288)throw RangeError('Extension network request body limit');
  let text='';for(let offset=0;offset<bytes.length;offset+=8192)text+=String.fromCharCode(...bytes.subarray(offset,offset+8192));
  let started=false,cancelled=false;
  const cancel=()=>{cancelled=true;if(started)rpc({op:'cancel',id}).catch(()=>{});};
  signal.addEventListener('abort',cancel,{once:true});
  try{
   signal.throwIfAborted();
   await rpc({op:'start',id,url:request.url,method:request.method,headers:Array.from(request.headers),
    credentials:request.credentials,redirect:request.redirect,body:btoa(text),timeoutMs:30000});
   started=true;if(cancelled){cancel();signal.throwIfAborted();}
   while(true){
    signal.throwIfAborted();const result=await rpc({op:'poll',id});signal.throwIfAborted();
    if(result.pending){await new Promise(resolve=>setTimeout(resolve,60));continue;}
    const body=Uint8Array.from(atob(result.body),character=>character.charCodeAt(0));
    const response=new Response(request.method==='HEAD'||[204,205,304].includes(result.status)?null:body,
     {status:result.status,statusText:result.statusText,headers:result.headers});
    Object.defineProperty(response,'url',{value:result.url});
    Object.defineProperty(response,'redirected',{value:result.url!==request.url});return response;
   }
  }catch(error){signal.throwIfAborted();throw error;}
  finally{signal.removeEventListener('abort',cancel);if(started)await rpc({op:'cancel',id}).catch(()=>{});}
 };
};
})();
