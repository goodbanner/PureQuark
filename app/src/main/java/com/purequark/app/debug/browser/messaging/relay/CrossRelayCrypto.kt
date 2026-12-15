package com.purequark.app.debug.browser.messaging.relay

import org.json.JSONObject

/** Shared fixed-test wire format; payloads are encrypted before crossing ordinary page events. */
internal object CrossRelayCrypto {
    fun slot(token: String): String = "__pqCrossRelay_$token"
    fun url(token: String, port: Int, top: Boolean): String =
        "http://${if (top) "127.0.0.1" else "localhost"}:$port/$token/${if (top) "relay_top" else "relay_cross"}"

    fun prelude(token: String, key: String): String = """
        const channel=${JSONObject.quote("pq_relay_$token")},secret=${JSONObject.quote(key)};
        const uid=()=>{const b=new Uint8Array(16);crypto.getRandomValues(b);return Array.from(b,n=>n.toString(16).padStart(2,'0')).join('');};
        const enc=new TextEncoder(),dec=new TextDecoder();
        const keyPromise=crypto.subtle.importKey('raw',Uint8Array.from(secret.match(/../g),v=>parseInt(v,16)),
          'AES-GCM',false,['encrypt','decrypt']);
        const encode=b=>btoa(String.fromCharCode(...new Uint8Array(b)));
        const decode=s=>Uint8Array.from(atob(s),c=>c.charCodeAt(0));
        const seal=async(direction,value)=>{
          const iv=crypto.getRandomValues(new Uint8Array(12));
          const cipher=await crypto.subtle.encrypt({name:'AES-GCM',iv,additionalData:enc.encode(channel+'|'+direction)},
            await keyPromise,enc.encode(JSON.stringify(value)));
          return {channel,iv:encode(iv),cipher:encode(cipher)};
        };
        const open=async(direction,wire)=>{
          if(!wire||wire.channel!==channel||typeof wire.iv!=='string'||wire.iv.length!==16||
            typeof wire.cipher!=='string'||wire.cipher.length<24||wire.cipher.length>4096)throw Error('WireShape');
          const plain=await crypto.subtle.decrypt({name:'AES-GCM',iv:decode(wire.iv),additionalData:enc.encode(channel+'|'+direction)},
            await keyPromise,decode(wire.cipher));
          return JSON.parse(dec.decode(plain));
        };
    """.trimIndent()
}
