/* Registration goes to the host; success is returned only after UC accepts the compiled bundle. */
(()=>{
'use strict';
self.__PQ_INSTALL_USER_SCRIPTS=({config,chrome,complete,request})=>{
 if(!config.worker||!config.userScripts||!config.manifest.permissions?.includes('userScripts'))return;
 chrome.userScripts={};
 for(const method of ['register','update','unregister','getScripts','configureWorld','getWorldConfigurations','resetWorldConfiguration']){
  chrome.userScripts[method]=(argument,callback)=>{
   if(typeof argument==='function'){callback=argument;argument=undefined;}
   // Preserve call-time values, including source, before asynchronous host dispatch.
   let value;try{value=argument===undefined?null:JSON.parse(JSON.stringify(argument));}
   catch(_){return complete(()=>{throw TypeError('Invalid userScripts argument');},callback,'userScripts.'+method);}
   return complete(()=>request('userScripts.'+method,value),callback,'userScripts.'+method);
  };
 }
};
})();
