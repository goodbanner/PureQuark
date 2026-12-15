package com.purequark.app.debug.browser.messaging.relay

import org.json.JSONObject

/** Runs only in the registered cross-origin fixture; no native frame identity is claimed. */
internal object CrossRelayChild {
    fun body(token: String, port: Int): String = """
        const doc=uid(),parentOrigin=${JSONObject.quote("http://127.0.0.1:$port")};
        let alive=true,challenge='',lastAck=null,received=0;
        const send=async(value)=>{
          const wire=await seal('up',value);if(!alive)return;
          parent.postMessage(wire,parentOrigin);return wire;
        };
        const receive=async(event)=>{
          if(!alive||event.source!==parent||event.origin!==parentOrigin||!event.data||event.data.channel!==channel||++received>32)return;
          let value;try{value=await open('down',event.data);}catch(_){return;}
          if(!alive)return;
          if(value.type==='challenge'){
            if(typeof value.challenge!=='string'||value.challenge.length!==32)return;
            challenge=value.challenge;lastAck=null;
            await send({type:'hello',challenge,doc});return;
          }
          if(value.challenge!==challenge||value.doc!==doc)return;
          if(value.type==='request'){
            if(typeof value.request!=='string'||value.request.length>64)return;
            const wire=await send({type:'ack',challenge,doc,request:value.request,value:'probe_ok'});
            if(alive&&value.request.startsWith('probe_'))lastAck=wire;
          }else if(value.type==='negative'&&lastAck){
            parent.postMessage(lastAck,parentOrigin);
            const cipher=(lastAck.cipher[0]==='A'?'B':'A')+lastAck.cipher.slice(1);
            parent.postMessage({...lastAck,cipher},parentOrigin);
          }else if(value.type==='navigate'&&(value.kind==='self_reload'||value.kind==='self_cross')){
            const kind=value.kind;
            await send({type:'navigating',challenge,doc,kind});
            if(alive)setTimeout(()=>{if(!alive)return;
              if(kind==='self_reload')location.reload();else location.assign(${JSONObject.quote(CrossRelayNavigation.url(token, port))});
            },80);
          }
        };
        const listener=event=>{void receive(event).catch(()=>{});};
        addEventListener('message',listener);
        addEventListener('pagehide',()=>{alive=false;removeEventListener('message',listener);lastAck=null;},{once:true});
        if(document.documentElement)document.documentElement.setAttribute(${JSONObject.quote("data-pq-relay-$token")},'yes');
    """.trimIndent()
}
