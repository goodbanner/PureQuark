package com.purequark.app.debug.browser.messaging.relay

import org.json.JSONObject

/** Two identical cross-origin URLs. Readiness is a fixture signal, never permission evidence. */
internal object CrossRelayPages {
    val PATHS = setOf("relay_top", "relay_cross", CrossRelayNavigation.PATH)
    fun html(path: String, token: String, port: Int): String {
        require(path in PATHS)
        val body = if (path == "relay_top") """
            let initial=0;
            for(let i=0;i<2;i++){
              const frame=document.createElement('iframe');frame.src=${JSONObject.quote(CrossRelayCrypto.url(token, port, top = false))};
              frame.onload=()=>{if(++initial===2)report('initial');};document.body.appendChild(frame);
            }
            globalThis.__pqRelayChange=action=>{
              const children=Array.from(document.querySelectorAll('iframe'));
              if(action==='reload'){
                let done=0;for(const frame of children){frame.onload=()=>{if(++done===children.length)report('reload');};frame.src=frame.src;}
              }else if(action==='reorder'){
                const preserved=typeof document.body.moveBefore==='function';
                if(preserved)document.body.moveBefore(children[1],children[0]);
                setTimeout(()=>report('reorder',preserved),50);
              }else if(action==='remove'){
                for(const frame of children)frame.remove();setTimeout(()=>report('remove'),50);
              }
            };
            ${CrossRelayNavigation.page()}
        """.trimIndent() else ""
        return """
            <!doctype html><meta charset="utf-8"><title>跨域隔离消息验证</title><body><script>
            const report=(phase,preserved=false)=>{try{PureQuarkBrowserProbe.report(${JSONObject.quote(token)},'page_ready',JSON.stringify({phase,preserved}));}catch(_){}};
            $body
            </script></body>
        """.trimIndent()
    }

    fun change(action: String): String {
        require(action in setOf("reload", "reorder", "remove"))
        return "globalThis.__pqRelayChange(${JSONObject.quote(action)});'requested'"
    }

    fun ordinary(token: String): String = """
        (()=>{
          const hidden=typeof globalThis[${JSONObject.quote(CrossRelayCrypto.slot(token))}]==='undefined';
          postMessage({channel:${JSONObject.quote("pq_relay_$token")},iv:'AAAAAAAAAAAAAAAA',cipher:'AAAAAAAAAAAAAAAAAAAAAAAA'},location.origin);
          return JSON.stringify({hidden});
        })()
    """.trimIndent()
}
