/* Host-issued MessageChannel for one original extension page, never ordinary webpages. */
(()=>{
 'use strict';
 const config=self.__PQ_CONFIG,parentWindow=parent,expectedOrigin=new URL(config.base).origin;
 let channel=null,listener=null,closed=false;const queue=[];
 let samplePending=false;
 let resizePending=false;
 const resize=()=>{if(!config.popup||resizePending||closed)return;resizePending=true;requestAnimationFrame(()=>{resizePending=false;if(!channel||closed)return;
  const body=document.body;if(!body)return;channel.postMessage({pq:1,kind:'popupSize',width:Math.ceil(body.scrollWidth),height:Math.ceil(Math.max(body.scrollHeight,body.getBoundingClientRect().height))});});};
 const dimensions=config.popup?new ResizeObserver(resize):null;
 const sample=()=>{if(channel&&!closed)channel.postMessage({pq:1,kind:'pageDom',elements:document.body?.querySelectorAll('*').length||0});};
 const changes=config.console?new MutationObserver(()=>{resize();if(samplePending)return;samplePending=true;setTimeout(()=>{samplePending=false;sample();},100);}):null;
 if(changes)changes.observe(document,{childList:true,subtree:true});
 const sampleTimer=config.console?setInterval(()=>{if(channel&&!closed)channel.postMessage({pq:1,kind:'pageDom',elements:document.body?.querySelectorAll('*').length||0});},5000):null;
 const accept=event=>{
  if(closed||channel||event.source!==parentWindow||event.origin!==expectedOrigin||
   event.data?.kind!=='pqExtensionChannel'||event.data?.nonce!==config.pageNonce||event.ports.length!==1)return;
  channel=event.ports[0];removeEventListener('message',accept);
  channel.onmessage=event=>listener?.(event.data);channel.start();
  for(const data of queue.splice(0))channel.postMessage(data);
  sample();
  if(dimensions&&document.body)dimensions.observe(document.body);resize();
 };
 addEventListener('message',accept);
 self.__PQ_PAGE_TRANSPORT={
  send(data){if(closed)throw Error('Extension page closed');if(channel)channel.postMessage(data);else{if(queue.length>=128)throw Error('Extension page channel unavailable');queue.push(data);}},
  listen(fn){listener=fn;},
  close(){if(closed)return;closed=true;changes?.disconnect();dimensions?.disconnect();clearInterval(sampleTimer);removeEventListener('message',accept);queue.length=0;channel?.close();
   parentWindow.postMessage({kind:'pqExtensionPageClosed',nonce:config.pageNonce},expectedOrigin);}
 };
 parentWindow.postMessage({kind:'pqExtensionReady',nonce:config.pageNonce},expectedOrigin);
})();
