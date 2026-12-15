/* Offscreen transport preserves structured-clone values and transferred ports. */
(()=>{
'use strict';
const config=self.__PQ_CONFIG,host=parent,origin=new URL(config.base).origin;
let channel=null,listener=null,closed=false;const queue=[];
function accept(event){
 if(closed||channel||event.source!==host||event.origin!==origin||event.data?.kind!=='pqExtensionChannel'||
  event.data.nonce!==config.pageNonce||event.ports.length!==1)return;
 channel=event.ports[0];removeEventListener('message',accept);
 channel.onmessage=event=>listener?.(event.data,event.ports);channel.start();
 for(const data of queue.splice(0))channel.postMessage(data);
}
addEventListener('message',accept);
self.__PQ_PAGE_TRANSPORT={
 send(data){if(closed)throw Error('Offscreen context closed');if(channel)channel.postMessage(data);else{if(queue.length>=128)throw Error('Offscreen channel unavailable');queue.push(data);}},
 listen(fn){listener=fn;},
 close(){if(closed)return;closed=true;removeEventListener('message',accept);queue.length=0;channel?.close();host.postMessage({kind:'pqExtensionPageClosed',nonce:config.pageNonce},origin);}
};
host.postMessage({kind:'pqExtensionReady',nonce:config.pageNonce},origin);
})();
