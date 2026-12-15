package com.purequark.app.debug.browser.messaging.readback

import org.json.JSONObject

/** Fixed expressions for a dedicated fixture. Labels are traversal slots, never native identities. */
internal object IsolateReadScripts {
    fun slot(token: String): String = "__pqIsolateQueue_$token"
    fun attribute(token: String): String = "data-pq-read-$token"
    fun url(token: String, port: Int, role: String): String =
        "http://${if (role == "cross") "localhost" else "127.0.0.1"}:$port/$token/$role"

    fun install(token: String, port: Int, key: String): String = """
        (()=>{
          const allowed=${JSONObject(IsolateReadPages.ROLES.associateBy { url(token, port, it) })};
          const role=allowed[location.href];if(!role)return;
          const slot=${JSONObject.quote(slot(token))};if(Object.prototype.hasOwnProperty.call(globalThis,slot))return;
          const values=new Uint32Array(4);crypto.getRandomValues(values);
          const doc=Array.from(values,n=>n.toString(16).padStart(8,'0')).join('');
          const queue=[{seq:0,event:'boot'}];let sequence=1;
          const read=(candidate,action,expected)=>{
            if(candidate!==${JSONObject.quote(key)})return {status:'denied'};
            if(expected&&expected!==doc)return {status:'stale',doc};
            if(action!=='peek'&&action!=='drain')return {status:'invalid'};
            const events=action==='drain'?queue.splice(0,8):queue.slice(0,8);
            return {status:'ok',doc,role,top:globalThis===globalThis.top,events};
          };
          Object.defineProperty(globalThis,slot,{value:Object.freeze({read})});
          const mark=()=>{if(document.documentElement)document.documentElement.setAttribute(${JSONObject.quote(attribute(token))},doc);};
          mark();if(!document.documentElement)document.addEventListener('DOMContentLoaded',mark,{once:true});
          setTimeout(()=>{if(queue.length<8)queue.push({seq:sequence++,event:'delayed'});},120);
        })();
    """.trimIndent()

    fun collect(token: String, key: String, action: String, expected: Map<String, String> = emptyMap()): String {
        require(action in setOf("peek", "drain"))
        return """
            (()=>{
              const slot=${JSONObject.quote(slot(token))},expected=${JSONObject(expected)},rows=[];
              const visit=(w,label)=>{
                try{
                  const api=w[slot];if(!api||typeof api.read!=='function'){rows.push({label,status:'missing'});return;}
                  const result=api.read(${JSONObject.quote(key)},${JSONObject.quote(action)},expected[label]||'');
                  rows.push(Object.assign({label},result));
                }catch(error){rows.push({label,status:'blocked',error:error&&error.name||'Error'});}
              };
              visit(globalThis,'top');
              for(let i=0;i<Math.min(globalThis.frames.length,8);i++)visit(globalThis.frames[i],'child'+i);
              return JSON.stringify({readerTop:globalThis===globalThis.top,frameCount:globalThis.frames.length,rows});
            })()
        """.trimIndent()
    }

    fun mainControl(token: String): String = """
        (()=>{
          const rows=[],slot=${JSONObject.quote(slot(token))};
          const visit=(w,label)=>{try{rows.push({label,status:'read',visible:typeof w[slot]!=='undefined',
            marker:!!w.document.documentElement&&w.document.documentElement.hasAttribute(${JSONObject.quote(attribute(token))})});}
            catch(error){rows.push({label,status:'blocked',error:error&&error.name||'Error'});}};
          visit(globalThis,'top');for(let i=0;i<Math.min(frames.length,8);i++)visit(frames[i],'child'+i);
          return JSON.stringify({readerTop:globalThis===globalThis.top,frameCount:frames.length,rows});
        })()
    """.trimIndent()
}
