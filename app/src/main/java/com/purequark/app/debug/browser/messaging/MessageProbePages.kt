package com.purequark.app.debug.browser.messaging

import org.json.JSONObject

/** Page-reported roles are test labels only, not an authenticated message sender. */
internal object MessageProbePages {
    val ROLES = MessageProbePolicy.ROLES + "outside"

    fun html(role: String, token: String, port: Int, generation: Int): String {
        val base = "http://localhost:$port/$token/"
        val frames = if (role == "top") """
            <iframe src="http://127.0.0.1:$port/$token/same"></iframe>
            <iframe src="${base}cross"></iframe><iframe src="${base}outside"></iframe>
        """ else ""
        val dynamic = if (role == "top") """
            setTimeout(()=>{const f=document.createElement('iframe');f.src='${base}dynamic';document.body.appendChild(f)},150);
        """ else ""
        return """
            <!doctype html><html><head><meta charset="utf-8"><script>
            window.__pqMessageReport=(stage)=>{
              try { window.PureQuarkBrowserProbe.report(${JSONObject.quote(token)},stage,JSON.stringify({
                role:${JSONObject.quote(role)},generation:$generation,ready:document.readyState,
                mainConsoleSawCredential:window.__pqObservedCredential===true,
                replyTransportSeen:window.__pqReplySeen || 0,replyPlaintextSeen:window.__pqReplyPlaintext===true})); } catch(_) {}
            };
            window.__pqMessageReport('page_first');
            const originalDebug=console.debug.bind(console);
            window.__pqOriginalDebug=originalDebug;
            window.addEventListener('message',e=>{
              if(e.data && e.data.channel===${JSONObject.quote(token + "_reply")}) {
                window.__pqReplySeen=(window.__pqReplySeen || 0)+1;
                if(JSON.stringify(e.data).includes('probe_ok')) window.__pqReplyPlaintext=true;
              }
            });
            console.debug=(...args)=>{
              try {
                const text=String(args[0]),prefix=${JSONObject.quote(MessageProbeScripts.prefix(token))};
                if(text.startsWith(prefix)) {
                  const value=JSON.parse(text.slice(prefix.length));
                  if(!window.__pqReplayStarted && value.capability && value.capability!=='0'.repeat(32)) window.__pqObservedCredential=true;
                }
              } catch(_) {}
              originalDebug(...args);
            };
            (0,eval)(${JSONObject.quote(MessageProbeScripts.forged(token, generation))});
            </script><title>隔离消息验证</title></head><body><p>受控页面：$role</p>$frames<script>
            window.addEventListener('load',()=>{window.__pqMessageReport('page_ready');$dynamic},{once:true});
            </script></body></html>
        """.trimIndent()
    }
}
