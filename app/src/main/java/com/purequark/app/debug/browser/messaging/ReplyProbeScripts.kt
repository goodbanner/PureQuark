package com.purequark.app.debug.browser.messaging

import org.json.JSONObject

/** Authenticated fixture replies over an explicitly untrusted page transport. */
internal object ReplyProbeScripts {
    fun receiver(policy: MessageProbePolicy, route: String, document: String, debug: String): String = """
        const replyRole=$route.role, replyDocument=$document, replyGeneration=${policy.generation};
        const replyKey=crypto.subtle ? crypto.subtle.importKey('raw',Uint8Array.from($route.capability.match(/../g),h=>parseInt(h,16)),
          'AES-GCM',false,['decrypt']) : null;
        const delivered=new Set();
        const status=(test,outcome)=>$debug(${JSONObject.quote(MessageProbeScripts.prefix(policy.token))}+JSON.stringify({
          channel:${JSONObject.quote(policy.token)},generation:replyGeneration,role:replyRole,capability:$route.capability,
          document:replyDocument,event:'reply_status',test,outcome}));
        if(!replyKey) status('setup','crypto_unavailable');
        const deliver=async(packet)=>{
          if(!packet || packet.role!==replyRole) return;
          if(packet.generation!==replyGeneration) {status(packet.test,'stale_generation');return;}
          if(packet.document!==replyDocument) {status(packet.test,'wrong_document');return;}
          if(packet.mode==='native') {status(packet.test,'native_reached');return;}
          try {
            const decode=s=>Uint8Array.from(atob(s),c=>c.charCodeAt(0));
            const aad=new TextEncoder().encode([packet.generation,packet.role,packet.document,packet.request].join('|'));
            const bytes=await crypto.subtle.decrypt({name:'AES-GCM',iv:decode(packet.iv),additionalData:aad},
              await replyKey,decode(packet.cipher));
            const value=JSON.parse(new TextDecoder().decode(bytes));
            if(value.request!==packet.request || value.document!==replyDocument || value.value!=='probe_ok') {
              status(packet.test,'inner_mismatch');return;
            }
            if(delivered.has(packet.request)) {status(packet.test,'duplicate');return;}
            delivered.add(packet.request);status(packet.test,'accepted');
          } catch(_) {status(packet.test,'decrypt_failed');}
        };
        Object.defineProperty(window,${JSONObject.quote(name(policy.token))},{value:deliver,configurable:true});
        window.addEventListener('message',e=>{
          if(e.source===window && e.data && e.data.channel===${JSONObject.quote(policy.token + "_reply")}) void deliver(e.data.packet);
        });
    """.trimIndent()

    fun name(token: String): String = "__pqReply_$token"

    fun native(token: String, packet: JSONObject): String =
        "(()=>{const f=window[${JSONObject.quote(name(token))}];if(typeof f==='function')void f($packet)})()"

    fun transport(token: String, packets: List<JSONObject>): String =
        packets.joinToString(";") { "window.postMessage({channel:${JSONObject.quote(token + "_reply")},packet:$it},location.origin)" }
}
