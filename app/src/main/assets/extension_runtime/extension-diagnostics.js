/* Structured runtime faults only: never retain exception messages, raw stacks or page data. */
(()=>{
'use strict';
const sources=new Set(['background','page','host','offscreen']);
const codes=new Set(['unhandled_rejection','worker_error','page_error','event_listener','listener','background_import','worker_load']);
const stages=new Set(['unsupported_api','api_call','api_callback','event_listener','runtime_message','background_import','unknown']);
const types=new Set(['Error','TypeError','RangeError','ReferenceError','SyntaxError','URIError','EvalError','AggregateError','DOMException','AbortError','NetworkError','TimeoutError']);
const resources=['ext/background.js','ext/extension.js','ext/editor.js','ext/offscreen.js','_pq/background.js','_pq/options-bridge.js'];
const apiPattern=/^(runtime|storage|tabs|windows|webNavigation|webRequest|action|contextMenus|commands|idle|permissions|extension|i18n|offscreen|userScripts)\.[A-Za-z][A-Za-z0-9.]{0,70}$/;
const bounded=value=>Number.isSafeInteger(value)&&value>=0?Math.min(value,2147483647):0;
const label=(set,value,fallback)=>set.has(value)?value:fallback;
self.__PQ_CREATE_DIAGNOSTICS=()=>{
 const tagged=new WeakMap(),groups=new Map();let total=0,dropped=0;
 function tag(error,api,stage){
  if(error&&(typeof error==='object'||typeof error==='function')&&!tagged.has(error))
   tagged.set(error,{api:apiPattern.test(api)?api:'unknown',stage:label(stages,stage,'unknown')});
  return error;
 }
 function describe(error,code,extra={}){
  const marked=error&&(typeof error==='object'||typeof error==='function')?tagged.get(error):null;
  const value={code:label(codes,code,'worker_error'),api:marked?.api||'unknown',stage:marked?.stage||label(stages,extra.stage,'unknown'),
   type:label(types,error?.name,'Error'),resource:'unknown',line:bounded(extra.line),column:bounded(extra.column)};
  // Only known module/package resource suffixes are returned; the URL/token is discarded.
  const stack=typeof error?.stack==='string'?error.stack.slice(0,16384):'';
  for(const row of stack.split('\n').slice(1,25)){
   let found=false;
   for(const resource of resources){
    const escaped=resource.replace(/[.*+?^${}()|[\]\\]/g,'\\$&');
    const match=row.match(new RegExp('/'+escaped+':(\\d+):(\\d+)(?:\\)|\\s|$)'));
    if(match){value.resource=resource;value.line=bounded(Number(match[1]));value.column=bounded(Number(match[2]));found=true;break;}
   }if(found)break;
  }
  return value;
 }
 function add(data,source){
  total=Math.min(Number.MAX_SAFE_INTEGER,total+1);
  const value={source:label(sources,source,'host'),code:label(codes,data.code,'worker_error'),
   api:apiPattern.test(data.api)?data.api:'unknown',stage:label(stages,data.stage,'unknown'),type:label(types,data.type,'Error'),
   resource:resources.includes(data.resource)?data.resource:'unknown',line:bounded(data.line),column:bounded(data.column)};
  const key=JSON.stringify(value),existing=groups.get(key);
  if(existing){existing.count=Math.min(Number.MAX_SAFE_INTEGER,existing.count+1);return;}
  if(groups.size>=48){dropped=Math.min(Number.MAX_SAFE_INTEGER,dropped+1);return;}
  groups.set(key,Object.assign(value,{count:1}));
 }
 return {tag,describe,add,snapshot:()=>({errorTotal:total,faultGroups:Array.from(groups.values(),value=>({...value})),droppedFaults:dropped})};
};
})();
