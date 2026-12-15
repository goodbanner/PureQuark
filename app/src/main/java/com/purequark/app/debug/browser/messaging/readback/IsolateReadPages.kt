package com.purequark.app.debug.browser.messaging.readback

import org.json.JSONObject

/** Same-URL twins plus cross-origin and dynamic frames; ordinary-page reports only gate readiness. */
internal object IsolateReadPages {
    val ROLES = setOf("top", "twin", "cross", "dynamic")
    fun html(role: String, token: String, port: Int): String {
        require(role in ROLES)
        val children = if (role == "top") """
            const roles=['twin','twin','cross','dynamic'];let completed=0;
            for(const [index,kind] of roles.entries()){
              const add=()=>{const frame=document.createElement('iframe');
                frame.src=kind==='cross'?${JSONObject.quote(IsolateReadScripts.url(token, port, "cross"))}:
                  ${JSONObject.quote("http://127.0.0.1:$port/$token/")}+kind;
                frame.onload=()=>{completed++;if(completed===4)report('page_ready',{role:'top',children:4});};
                document.body.appendChild(frame);};
              if(index===3)setTimeout(add,80);else add();
            }
            globalThis.__pqReadReloadTwins=()=>{
              const twins=Array.from(document.querySelectorAll('iframe')).slice(0,2);
              let done=0;for(const frame of twins){frame.onload=()=>{if(++done===2)report('page_ready',{role:'top',children:4,reloaded:true});};frame.src=frame.src;}
            };
        """.trimIndent() else "report('page_ready',{role,children:0});"
        return """
            <!doctype html><meta charset="utf-8"><title>隔离回调队列验证</title><body><script>
            const role=${JSONObject.quote(role)};
            const report=(stage,data)=>{try{PureQuarkBrowserProbe.report(${JSONObject.quote(token)},stage,JSON.stringify(data));}catch(_){}};
            report('page_first',{role,marker:!!document.documentElement&&document.documentElement.hasAttribute(${JSONObject.quote(IsolateReadScripts.attribute(token))})});
            $children
            </script></body>
        """.trimIndent()
    }
}
