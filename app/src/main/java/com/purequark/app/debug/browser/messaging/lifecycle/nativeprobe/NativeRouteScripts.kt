package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import org.json.JSONObject

/** Reports from the actual isolated document; no role index or URL-based frame assignment. */
internal object NativeRouteScripts {
    const val NAME = "PureQuarkNativeRouteProbe"
    fun unavailablePrefix(token: String): String = "PQ_NATIVE_ROUTE_UNAVAILABLE_${token}:"
    fun report(token: String, capability: String): String = """
        const routeBridge=globalThis[${JSONObject.quote(NAME)}];
        const routeReport=stage=>{try{if(routeBridge&&typeof routeBridge.report==='function')
          routeBridge.report(${JSONObject.quote(capability)},documentId,stage);
          else console.debug(${JSONObject.quote(unavailablePrefix(token))}+stage);}catch(_){}};
        routeReport('first');setTimeout(()=>routeReport('repeat'),120);
    """.trimIndent()
    fun mainControl(token: String): String = """
        setTimeout(()=>{try{
          const bridge=globalThis[${JSONObject.quote(NAME)}],values=new Uint32Array(4);crypto.getRandomValues(values);
          const id=Array.from(values,n=>n.toString(16).padStart(8,'0')).join('');
          if(bridge&&typeof bridge.report==='function')bridge.report(${JSONObject.quote(token)},id,'main_control');
        }catch(_){}},150);
    """.trimIndent()
}
