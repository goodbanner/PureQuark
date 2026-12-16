(() => {
'use strict';
const BASE='quark://extensions/';
let state={loading:true,extensions:[],developer:false,runtimeAvailable:false};
let route=readRoute(), search='', statusTimer=0;
let connectAttempt=0, connectTimer=0, pageActive=true;
const main=document.getElementById('main'), byId=id=>document.getElementById(id);
const paths={
 menu:'M4 6h16M4 12h16M4 18h16',search:'M21 21l-5-5M18 10a8 8 0 1 1-16 0 8 8 0 0 1 16 0',
 back:'M19 12H5m7-7-7 7 7 7',external:'M14 3h7v7M21 3l-11 11M10 3H3v18h18v-7',
 chevron:'m9 6 6 6-6 6',help:'M9.1 9a3 3 0 0 1 5.8 1c0 2-3 2-3 4M12 18h.01M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0',
 extension:'M4 5h5c-2-5 6-5 4 0h6v5c5-2 5 6 0 4v6h-6c2-5-6-5-4 0H4Z'
};
function svg(kind){const node=document.createElementNS('http://www.w3.org/2000/svg','svg');node.setAttribute('viewBox','0 0 24 24');node.setAttribute('aria-hidden','true');const path=document.createElementNS(node.namespaceURI,'path');path.setAttribute('d',paths[kind]||paths.extension);node.append(path);return node;}
function el(tag,text,cls){const node=document.createElement(tag);if(text!==undefined)node.textContent=text;if(cls)node.className=cls;return node;}
function status(text){byId('status').textContent=text;byId('status').hidden=false;clearTimeout(statusTimer);statusTimer=setTimeout(()=>byId('status').hidden=true,5000);}
function send(action,id='',extra={}){
 if(!pageActive)return {ok:false};
 const payload=Object.assign({action,id},extra,{href:location.href});
 try {const response=window.prompt('PureQuarkManager:'+DOCUMENT_TOKEN+':'+JSON.stringify(payload),'');return response?JSON.parse(response):{ok:false};}
 catch(_){return {ok:false};}
}
function button(text,callback,disabled=false,cls){const node=el('button',text,cls);node.disabled=disabled;node.addEventListener('click',callback);return node;}
function iconButton(kind,label,callback){const node=button(undefined,callback,false,'icon');node.setAttribute('aria-label',label);node.append(svg(kind));return node;}
function toggle(label,value,callback,disabled=false){const node=document.createElement('input');node.type='checkbox';node.setAttribute('role','switch');node.setAttribute('aria-label',label);node.checked=value;node.disabled=disabled;node.addEventListener('change',()=>callback(node.checked));return node;}
function icon(record){const node=el('span',undefined,'extensionIcon');if(record.icon){const image=el('img');image.src='data:image/png;base64,'+record.icon;image.alt='';node.append(image);}else node.append(svg('extension'));return node;}
function row(title,text,separator=true){const node=el('section',undefined,'detailRow'+(separator?' hr':''));if(title)node.append(el('h3',title));if(text!==undefined)node.append(el('div',text,'body'));return node;}
function switchRow(title,value,callback,disabled,help){const node=row('',undefined);const content=el('div',undefined,'switchContent');const text=el('div',undefined,'switchText');text.append(el('span',title));if(help)text.append(el('div',help,'help'));content.append(text,toggle(title,value,callback,disabled));node.append(content);return node;}
function linkRow(title,callback,disabled=false,kind='external'){const node=button(undefined,callback,disabled,'plain linkRow');node.append(el('span',title),svg(kind));return node;}
function readRoute(){const params=new URLSearchParams(location.search);return {id:params.get('id'),section:params.get('section')};}
function routeUrl(value){return BASE+(value.id?'?id='+value.id:value.section?'?section='+value.section:'');}
function navigate(value){
 const url=routeUrl(value);
 try {history.pushState({extensions:true},'',url);route=value;send('route','',{url});render();window.scrollTo(0,0);}
 catch(_){const result=send('navigate','',{url});if(!result.ok)status('内部标签导航失败，请导出模块日志');}
}
function closeDrawer(){byId('drawer').hidden=true;byId('drawerScrim').hidden=true;}
function setEnabled(record,value){
 const result=send('enabled',record.id,{value});
 if(!result.ok){render();status(result.message||'启用状态保存失败');}
}
function unsupported(){status(state.runtimeReason||'扩展运行能力尚未接入');}
function render(){
 byId('developer').checked=!!state.developer;byId('devTools').hidden=!state.developer;
 main.replaceChildren();
 if(state.loading){main.append(el('div','正在读取扩展信息…','empty'));return;}
 if(state.error)main.append(el('div',state.error,'catalogNote'));
 const record=route.id&&state.extensions.find(item=>item.id===route.id);
 if(record)detail(record);else if(route.section)section(route.section);else list();
}
function list(){
 main.append(el('p','有些扩展是为桌面版浏览器设计的，在移动设备上可能无法按预期工作。','mobileNotice'),el('h2','所有扩展','sectionHeading'));
 const records=state.extensions.filter(item=>(item.name+' '+item.id+' '+item.description).toLocaleLowerCase().includes(search));
 if(!records.length){const empty=el('div',state.extensions.length?'没有匹配的扩展程序':'尚未添加扩展程序','empty');empty.append(el('br'),button('导入扩展包',()=>send('import')));main.append(empty);return;}
 for(const record of records){
  const card=el('article',undefined,'card'),head=el('div',undefined,'cardMain'),text=el('div',undefined,'cardText'),title=el('div',undefined,'cardTitle');
  title.append(el('h2',record.name),el('span',record.version,'version'));text.append(title,el('p',record.description||'此扩展没有说明','description'));
  if(state.developer){const meta=el('div',undefined,'devMetadata');meta.append(el('p','ID：'+record.id));appendViews(meta,record,true);text.append(meta);}
  head.append(icon(record),text);card.append(head);
  const foot=el('div',undefined,'cardFoot');foot.append(button('详情',()=>navigate({id:record.id})),button('删除',()=>send('remove',record.id)),el('span',undefined,'spacer'),
   toggle('启用 '+record.name,record.enabled,value=>setEnabled(record,value),!record.canEnable&&!record.enabled));card.append(foot);main.append(card);
 }
 const note=el('div',undefined,'catalogNote');note.append(el('span','已启用表示允许兼容运行，不代表已支持完整扩展 API'),button('导入扩展包',()=>send('import')));main.append(note);
}
function appendViews(parent,record,compact=false){
 const views=record.views||[];
 if(views.length){
  const list=el('ul',undefined,'viewList');for(const view of views){const item=el('li');item.append(button(view.label,()=>send('inspect',record.id,{view:view.id}),false,'link'));list.append(item);}parent.append(list);
 }else if(record.backgroundDeclarations&&record.backgroundDeclarations.length){
  const list=el(compact?'p':'ul',undefined,compact?'inactive':'viewList');
  for(const label of record.backgroundDeclarations){const item=el(compact?'span':'li',label+'（声明项，非实时运行状态）','inactive');list.append(item);}parent.append(list);
 }else parent.append(el('p','暂无可检查的视图','inactive'));
}
function detail(record){
 const head=el('div',undefined,'detailHead');head.append(iconButton('back','返回扩展列表',()=>navigate({})),icon(record),el('h2',record.name));main.append(head);
 const enabled=switchRow(record.enabled?'已启用':'已停用',record.enabled,value=>setEnabled(record,value),!record.canEnable&&!record.enabled);main.append(enabled);
 if(record.pendingApproval)main.append(el('p','更新后的扩展请求了新的权限。开启时请确认。','migration'));
 if(record.updateError)main.append(el('p','上次更新未完成：'+record.updateError,'migration'));
 if(!record.hasMetadata){const note=el('p','此记录缺少语言资源。','migration');note.append(button('重新导入原扩展包',()=>send('import'),false,'link'));main.append(note);}
 if(!record.hasPackage){const note=el('p','此记录尚未保存完整扩展文件。','migration');note.append(button('重新导入原扩展包',()=>send('import'),false,'link'));main.append(note);}
 if(state.developer&&record.hasPackage)main.append(linkRow('验证原版后台启动',()=>send('probeBackground',record.id),false));
 main.append(row('说明',record.description||'此扩展没有说明'),row('版本',record.version),row('大小',formatSize(record.bytes)));
 if(state.developer){main.append(row('ID',record.id));const views=row('检查视图');appendViews(views,record);main.append(views);}
 const permission=row('权限'),list=el('ul',undefined,'permissionList');
 for(const item of record.permissionMessages||[]){const li=el('li',item.message);if(item.submessages&&item.submessages.length){const sub=el('ul');item.submessages.forEach(text=>sub.append(el('li',text)));li.append(sub);}list.append(li);}
 permission.append(list.children.length?list:el('div','无额外 API 权限','body'));
 permission.title='根据扩展声明整理；当前兼容层仅实现部分 API';main.append(permission);
 if(record.hosts.length)main.append(siteAccess(record));
 if(record.permissions.includes('userScripts'))main.append(switchRow('允许运行用户脚本',record.userScriptsAllowed,value=>send('userScripts',record.id,{value}),!record.hasPackage,
  '此扩展程序将能够运行未经浏览器审核的代码。仅在您了解并确认操作安全的情况下，才应启用此功能。'));
 main.append(linkRow('网站设置',unsupported,true));
 main.append(switchRow('固定在工具栏',record.pinned,value=>send('pin',record.id,{value}),false));
 if(record.incognitoAllowed)main.append(switchRow('隐身模式可用',false,unsupported,true,
  '警告：浏览器无法阻止扩展程序记录您的浏览历史记录。要在隐身模式下禁用此扩展，请取消选择此选项。'));
 if(record.hosts.some(host=>host==='<all_urls>'||host.startsWith('file:')))main.append(switchRow('允许访问本地文件 URL',false,unsupported,true));
 if(state.developer)main.append(switchRow('收集错误信息',false,unsupported,true));
 if(record.hasOptions)main.append(linkRow('扩展程序选项',()=>send('options',record.id),!record.canEnable||!record.hasPackage||!record.enabled));
 if(record.storeUrl)main.append(linkRow('在'+record.source+'中查看详情',()=>send('store',record.id)));
 main.append(row('来源',record.source),linkRow('删除扩展',()=>send('remove',record.id),false,'chevron'));
}
function siteAccess(record){
 const node=row('',undefined);node.classList.add('siteSection');
 const title=el('div',undefined,'siteTitle');title.append(el('p','选择此扩展程序何时可以读取和更改您的网站数据'),
  button(undefined,()=>status('网站访问范围必须同时满足扩展声明和您的授权设置。'),false,'helpButton'));title.lastChild.append(svg('help'));title.lastChild.setAttribute('aria-label','网站访问权限帮助');
 node.append(title,el('p','您可以在任意网站上点击该扩展程序，即可随时使用它','body'),
  el('p','注意：这些网站访问权限设置可能会被企业政策或强大的 API 覆盖。','body'));
 const select=el('select',undefined,'access');select.setAttribute('aria-label','网站访问范围');
 const choices=[['ON_CLICK','点击扩展程序时'],['ON_SITE','在指定网站上'],['ALL_SITES',record.hosts.includes('<all_urls>')?'在所有网站上':'在声明的网站范围内']];
 for(const[value,label]of choices){const option=el('option',label);option.value=value;option.selected=record.access===value;select.append(option);}
 select.addEventListener('change',()=>{
  let site='';if(select.value==='ON_SITE'){site=window.prompt('网站地址（例如 https://example.com）','')||'';if(!site){select.value=record.access;return;}}
  const result=send('access',record.id,{access:select.value,site});if(!result.ok){select.value=record.access;status(result.message||'网站设置保存失败');}
 });node.append(select);
 if(record.access==='ON_SITE'&&record.sites.length)node.append(el('div',record.sites.join('\n'),'siteList'));
 const request=el('div',undefined,'switchContent requestRow');request.append(el('span','允许扩展程序在工具栏中显示访问请求'),toggle('显示访问请求',false,unsupported,true));node.append(request);return node;
}
function section(name){
 const header=el('div',undefined,'detailHead');header.append(iconButton('back','返回扩展列表',()=>navigate({})),el('h2',name==='shortcuts'?'键盘快捷键':'网站访问权限'));main.append(header);
 main.append(el('div',name==='shortcuts'?'扩展运行后可管理其快捷键。':'网站授权设置可在各扩展详情页中调整。','empty'));
 if(name==='sites')for(const record of state.extensions){main.append(linkRow(record.name+' · '+record.siteLabel,()=>navigate({id:record.id}),false,'chevron'));}
}
function formatSize(bytes){return bytes>=1048576?(bytes/1048576).toFixed(1)+' MB':bytes>=1024?(bytes/1024).toFixed(1)+' KB':bytes+' B';}
byId('drawerButton').append(svg('menu'));byId('searchButton').append(svg('search'));
byId('drawerButton').addEventListener('click',()=>{const open=byId('drawer').hidden;byId('drawer').hidden=!open;byId('drawerScrim').hidden=!open;});
byId('drawerScrim').addEventListener('click',closeDrawer);
byId('allExtensions').addEventListener('click',()=>{closeDrawer();navigate({});});
byId('shortcuts').addEventListener('click',()=>{closeDrawer();navigate({section:'shortcuts'});});
byId('siteSettings').addEventListener('click',()=>{closeDrawer();navigate({section:'sites'});});
byId('drawerImport').addEventListener('click',()=>{closeDrawer();send('import');});
byId('developer').addEventListener('change',event=>send('developer','',{value:event.target.checked}));
byId('searchButton').addEventListener('click',()=>{byId('searchRow').hidden=!byId('searchRow').hidden;if(!byId('searchRow').hidden)byId('search').focus();});
byId('search').addEventListener('input',event=>{search=event.target.value.toLocaleLowerCase();if(route.id||route.section)navigate({});else render();});
document.querySelectorAll('[data-command]').forEach(node=>node.addEventListener('click',()=>send(node.dataset.command)));
addEventListener('popstate',()=>{route=readRoute();send('route','',{url:routeUrl(route)});closeDrawer();render();});
addEventListener('scroll',()=>document.querySelector('header').classList.toggle('scrolled',scrollY>0),{passive:true});
window.pqRender=value=>{state=value;render();};
addEventListener('pagehide',()=>{pageActive=false;clearTimeout(connectTimer);connectTimer=0;});
addEventListener('pageshow',event=>{
 pageActive=true;
 if(event.persisted){connectAttempt=0;route=readRoute();closeDrawer();connect();}
});
function connect(){
 clearTimeout(connectTimer);connectTimer=0;
 if(!pageActive)return;
 const initial=send('ready','',{origin:location.origin});
 if(initial.extensions){state=initial;render();return;}
 if(initial.retry && ++connectAttempt<20){connectTimer=setTimeout(connect,100);return;}
 state.loading=false;state.error='内部页面连接未建立，请导出模块日志';render();
}
render();connect();
})();
