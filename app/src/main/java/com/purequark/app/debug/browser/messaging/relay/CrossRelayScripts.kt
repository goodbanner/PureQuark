package com.purequark.app.debug.browser.messaging.relay

import org.json.JSONObject

/** Top collector checks current WindowProxy membership after decryption and on delayed completion. */
internal object CrossRelayScripts {
    fun install(token: String, port: Int, key: String): String = """
        (()=>{
          const topUrl=${JSONObject.quote(CrossRelayCrypto.url(token, port, top = true))};
          const childUrl=${JSONObject.quote(CrossRelayCrypto.url(token, port, top = false))};
          const alternateUrl=${JSONObject.quote(CrossRelayNavigation.url(token, port))};
          if(location.href!==topUrl&&location.href!==childUrl&&location.href!==alternateUrl)return;
          if(!crypto.subtle)return;
          ${CrossRelayCrypto.prelude(token, key)}
          if(location.href===childUrl||location.href===alternateUrl){${CrossRelayChild.body(token, port)}return;}
          if(globalThis!==top)return;
          const slot=${JSONObject.quote(CrossRelayCrypto.slot(token))};if(globalThis[slot])return;
          const origin=${JSONObject.quote("http://localhost:$port")},records=[],active=new Map(),held=[];
          const alternateOrigin=${JSONObject.quote("http://127.0.0.1:$port")};
          const stats={accepted:0,duplicates:0,cryptoRejected:0,sourceRejected:0,staleRejected:0,removedRejected:0,invalidated:0,cancelled:0,navigationNotices:0,errors:0};
          let alive=true,messages=0;
          const frames=()=>Array.from(document.querySelectorAll('iframe'));
          const retire=(record,reason)=>{if(!record||!record.live)return;record.live=false;record.reason=reason;
            stats.cancelled+=record.pending.size;record.pending.clear();
            if(active.get(record.win)===record)active.delete(record.win);stats.invalidated++;};
          const current=record=>{
            if(!record.frame.isConnected){retire(record,'removed');return false;}
            return record.live&&active.get(record.win)===record&&record.frame.contentWindow===record.win;
          };
          const send=async(record,value)=>{const wire=await seal('down',value);if(alive&&current(record))record.win.postMessage(wire,record.origin);};
          const apply=(record,value)=>{
            if(!current(record)){if(!record.frame.isConnected)stats.removedRejected++;else stats.staleRejected++;return;}
            if(value.challenge!==record.challenge||value.doc!==record.doc){stats.staleRejected++;return;}
            if(!record.pending.delete(value.request)){stats.duplicates++;return;}
            record.acks++;stats.accepted++;
          };
          const receive=async(event)=>{
            if(!alive||!event.data||event.data.channel!==channel||++messages>64)return;
            const record=active.get(event.source);
            if(!record||event.origin!==record.origin||!current(record)){stats.sourceRejected++;return;}
            let value;try{value=await open('up',event.data);}catch(_){if(alive)stats.cryptoRejected++;return;}
            if(!alive)return;
            if(!current(record)){if(!record.frame.isConnected)stats.removedRejected++;else stats.staleRejected++;return;}
            if(value.challenge!==record.challenge){stats.staleRejected++;return;}
            if(value.type==='navigating'&&value.doc===record.doc&&(value.kind==='self_reload'||value.kind==='self_cross')){
              stats.navigationNotices++;record.notice=value.kind;return;
            }
            if(value.type==='hello'){
              if(record.doc||!(/^[a-f0-9]{32}$/).test(value.doc)){stats.duplicates++;return;}
              record.doc=value.doc;record.pending.add(record.request);
              await send(record,{type:'request',challenge:record.challenge,doc:record.doc,request:record.request});return;
            }
            if(value.type!=='ack'||value.doc!==record.doc||value.value!=='probe_ok'){stats.staleRejected++;return;}
            if(typeof value.request!=='string'){stats.errors++;return;}
            if(value.request.startsWith('hold_')){
              if(held.length<4&&!held.some(item=>item.value.request===value.request))held.push({record,value});return;
            }
            apply(record,value);
          };
          const listener=event=>{void receive(event).catch(()=>{stats.errors++;});};
          addEventListener('message',listener);
          const loaded=event=>{const record=records.find(item=>item.live&&item.frame===event.target);if(record)retire(record,'load');};
          document.addEventListener('load',loaded,true);
          const observer=new MutationObserver(changes=>{
            for(const record of records)if(record.live){if(!record.frame.isConnected)retire(record,'removed');
              else if(changes.some(change=>change.type==='attributes'&&change.target===record.frame))retire(record,'src');}
          });
          observer.observe(document,{subtree:true,childList:true,attributes:true,attributeFilter:['src']});
          const begin=targetOrigin=>{
            for(const frame of frames()){
              if(active.has(frame.contentWindow))continue;
              if(records.length>=8){stats.errors++;break;}
              const record={frame,win:frame.contentWindow,origin:targetOrigin,challenge:uid(),doc:null,live:true,reason:'none',notice:'none',acks:0,pending:new Set(),request:'probe_'+uid()};
              records.push(record);active.set(record.win,record);
              void send(record,{type:'challenge',challenge:record.challenge}).catch(()=>{stats.errors++;});
            }
          };
          const command=(candidate,action)=>{
            if(candidate!==secret||!alive)return 'denied';
            if(action==='begin'||action==='begin_alternate')begin(action==='begin'?origin:alternateOrigin);
            else if(action==='navigate_self_reload'||action==='navigate_self_cross')for(const record of active.values()){
              if(record.doc)void send(record,{type:'navigate',kind:action.slice(9),challenge:record.challenge,doc:record.doc}).catch(()=>{stats.errors++;});
            }
            else if(action==='negative')for(const record of active.values()){
              if(record.doc)void send(record,{type:'negative',challenge:record.challenge,doc:record.doc}).catch(()=>{stats.errors++;});
            }else if(action==='hold')for(const record of active.values()){
              if(record.doc){const request='hold_'+uid();record.pending.add(request);
                void send(record,{type:'request',challenge:record.challenge,doc:record.doc,request}).catch(()=>{stats.errors++;});}
            }else if(action==='release')for(const item of held.splice(0))apply(item.record,item.value);
            else return 'invalid';return 'requested';
          };
          const read=candidate=>candidate!==secret?{denied:true}:{...stats,held:held.length,frames:frames().length,
            live:records.filter(item=>item.live).length,rows:records.map((item,index)=>({ordinal:index+1,doc:item.doc,
              live:item.live,reason:item.reason,notice:item.notice,originKind:item.origin===origin?'cross':'alternate',acks:item.acks,pending:item.pending.size,connected:item.frame.isConnected}))};
          const close=candidate=>{if(candidate!==secret)return;alive=false;observer.disconnect();
            removeEventListener('message',listener);document.removeEventListener('load',loaded,true);active.clear();held.length=0;};
          Object.defineProperty(globalThis,slot,{value:Object.freeze({command,read,close})});
          addEventListener('pagehide',()=>close(secret),{once:true});
        })();
    """.trimIndent()

    fun call(token: String, key: String, action: String): String =
        "(()=>{const api=globalThis[${JSONObject.quote(CrossRelayCrypto.slot(token))}];return api?api.command(${JSONObject.quote(key)},${JSONObject.quote(action)}):'missing';})()"

    fun read(token: String, key: String): String =
        "(()=>{const api=globalThis[${JSONObject.quote(CrossRelayCrypto.slot(token))}];return JSON.stringify(api?api.read(${JSONObject.quote(key)}):{missing:true});})()"

    fun close(token: String, key: String): String =
        "globalThis[${JSONObject.quote(CrossRelayCrypto.slot(token))}]?.close(${JSONObject.quote(key)})"
}
