package com.purequark.app.debug.browser.messaging

import org.json.JSONObject

/** One-line sources deliberately share sourceURL/level with the page's forgery. */
internal object MessageProbeScripts {
    fun prefix(token: String): String = "PQ_MESSAGE_${token}:"
    fun source(token: String): String = "purequark-probe://message/$token/shared"
    private fun quoted(value: String) = JSONObject.quote(value)
    private fun source(code: String, token: String): String =
        code.trimIndent().lineSequence().joinToString(" ") { it.trim() } + "\n//# sourceURL=${source(token)}"

    fun isolated(policy: MessageProbePolicy): String {
        val routes = JSONObject(policy.capabilities.map { (role, capability) ->
            policy.url(role) to JSONObject().put("role", role).put("capability", capability)
        }.toMap())
        return source("""
            (()=>{
              const routes=$routes, route=routes[location.href]; if(!route) return;
              const random=new Uint32Array(4); crypto.getRandomValues(random);
              const documentId=Array.from(random,n=>n.toString(16).padStart(8,'0')).join('');
              const debug=console.debug.bind(console);
              const send=(event,sequence)=>{
                const raw=${quoted(prefix(policy.token))}+JSON.stringify({channel:${quoted(policy.token)},
                  generation:${policy.generation},role:route.role,capability:route.capability,
                  document:documentId,event,sequence}); debug(raw); return raw;
              };
              ${ReplyProbeScripts.receiver(policy, "route", "documentId", "debug")}
              const first=send('start',1); debug(first);
              const end=()=>send('end',2), loaded=()=>send('load',3);
              if(document.readyState==='loading') document.addEventListener('DOMContentLoaded',end,{once:true}); else end();
              if(document.readyState==='complete') loaded(); else window.addEventListener('load',loaded,{once:true});
            })();
        """, policy.token)
    }

    fun forged(token: String, generation: Int): String = replay(token, listOf(
        JSONObject().put("channel", token).put("generation", generation).put("role", "top")
            .put("capability", "0".repeat(32)).put("document", "0".repeat(32))
            .put("event", "start").put("sequence", 1).toString(),
    ))

    fun replay(token: String, messages: List<String>): String = source(
        messages.joinToString(";") { "(window.__pqOriginalDebug || console.debug)(${quoted(prefix(token) + it)})" }, token,
    )

    fun inspect(): String = "if(window.__pqMessageReport)window.__pqMessageReport('all_frame');"
}
