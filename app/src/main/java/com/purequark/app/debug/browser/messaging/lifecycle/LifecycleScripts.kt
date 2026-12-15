package com.purequark.app.debug.browser.messaging.lifecycle

import org.json.JSONObject

internal object LifecycleScripts {
    fun prefix(token: String): String = "PQ_LIFECYCLE_${token}:"
    fun isolated(policy: LifecyclePolicy): String {
        val routes = JSONObject(policy.capabilities.map { (path, key) -> policy.url(path) to
            JSONObject().put("path", path).put("role", policy.role(path)).put("key", key) }.toMap())
        return """
            (()=>{
              const route=($routes)[location.href];if(!route)return;
              const random=()=>{const a=new Uint32Array(4);crypto.getRandomValues(a);return Array.from(a,n=>n.toString(16).padStart(8,'0')).join('');};
              const documentId=random(),hello=random(),debug=console.debug.bind(console);
              let session='',closed=false,batchStarted=false;const pending=new Map(),finished=new Set();
              const send=(kind,request,extra={})=>debug(${JSONObject.quote(prefix(policy.token))}+JSON.stringify({
                channel:${JSONObject.quote(policy.token)},role:route.role,path:route.path,capability:route.key,
                document:documentId,session,kind,request,...extra}));
              if(!crypto.subtle){send('unsupported',hello);return;}
              const key=crypto.subtle.importKey('raw',Uint8Array.from(route.key.match(/../g),h=>parseInt(h,16)),'AES-GCM',false,['decrypt']);
              const begin=()=>{
                if(batchStarted||closed)return;batchStarted=true;
                for(const name of ['normal_a','normal_b','normal_c','timeout','cancel','held']){
                  const id=random();let resolve;const promise=new Promise(r=>resolve=r);
                  pending.set(id,{resolve});promise.then(outcome=>{if(!closed)send('status',id,{result:'settled',outcome});});
                  send('request',id,{case:name});
                  if(name==='cancel')setTimeout(()=>{if(!closed&&pending.has(id))send('cancel',id);},250);
                }
              };
              const receive=async packet=>{
                if(closed||!packet||packet.role!==route.role)return;
                if(packet.document!==documentId){if(session)send('status',packet.request,{result:'stale_document'});return;}
                if(packet.kind!=='bound'&&packet.session!==session)return;
                try{
                  const bytes=s=>Uint8Array.from(atob(s),c=>c.charCodeAt(0));
                  const aad=new TextEncoder().encode([packet.role,packet.document,packet.session,packet.request,packet.kind].join('|'));
                  const plain=JSON.parse(new TextDecoder().decode(await crypto.subtle.decrypt({name:'AES-GCM',iv:bytes(packet.iv),additionalData:aad},await key,bytes(packet.cipher))));
                  if(closed||plain.document!==documentId||plain.session!==packet.session||plain.request!==packet.request||plain.kind!==packet.kind)return;
                  if(packet.kind==='bound'){
                    if(session||packet.request!==hello||plain.outcome!=='bound')return;
                    session=packet.session;send('bound',hello);begin();return;
                  }
                  if(packet.session!==session||packet.kind!=='reply'||!['ok','timeout','cancelled'].includes(plain.outcome))return;
                  const item=pending.get(packet.request);
                  if(!item){if(finished.has(packet.request))send('status',packet.request,{result:'late_ignored'});return;}
                  pending.delete(packet.request);finished.add(packet.request);item.resolve(plain.outcome);
                }catch(_){send('invalid_cipher',hello);}
              };
              window.addEventListener('message',e=>{if(e.source===window&&e.data&&e.data.channel===${JSONObject.quote(policy.token + "_lifecycle_reply")})void receive(e.data.packet);});
              window.addEventListener('pagehide',()=>{closed=true;pending.clear();finished.clear();},{once:true});
              send('hello',hello);
            })();
        """.trimIndent()
    }
    fun transport(token: String, packet: JSONObject): String =
        "window.postMessage({channel:${JSONObject.quote(token + "_lifecycle_reply")},packet:$packet},location.origin)"
    fun command(name: String): String = "if(window.__pqLifecycleStep)window.__pqLifecycleStep(${JSONObject.quote(name)})"
    fun inspect(): String = "if(window.__pqLifecycleReport)window.__pqLifecycleReport('all_frame')"
}
