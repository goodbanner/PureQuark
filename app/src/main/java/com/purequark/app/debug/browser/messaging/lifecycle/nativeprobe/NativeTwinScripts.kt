package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import org.json.JSONObject

/** Identical URL children intentionally carry no role/index to be guessed from timing. */
internal object NativeTwinScripts {
    val PATHS = setOf("twin_top", "twin")
    fun url(token: String, port: Int, path: String): String = "http://127.0.0.1:$port/$token/$path"
    fun prefix(token: String): String = "PQ_NATIVE_TWIN_${token}:"
    fun isolated(token: String, port: Int, capability: String, routeCapability: String): String = """
        (()=>{
          const allowed=${JSONObject(PATHS.associateBy { url(token, port, it) })},path=allowed[location.href];if(!path)return;
          const values=new Uint32Array(4);crypto.getRandomValues(values);
          const documentId=Array.from(values,n=>n.toString(16).padStart(8,'0')).join('');
          ${NativeRouteScripts.report(token, routeCapability)}
          console.debug(${JSONObject.quote(prefix(token))}+JSON.stringify({capability:${JSONObject.quote(capability)},path,document:documentId}));
        })();
    """.trimIndent()
    fun html(path: String, token: String, port: Int): String {
        val child = JSONObject.quote(url(token, port, "twin"))
        val body = if (path == "twin_top") """
            const children=[];for(let i=0;i<2;i++){const f=document.createElement('iframe');f.src=$child;document.body.appendChild(f);children.push(f);}
            window.__pqReloadTwins=()=>{for(const child of children)child.src=$child;};
        """ else ""
        return "<!doctype html><meta charset=\"utf-8\"><title>同网址双frame对照</title><body><script>${NativeRouteScripts.mainControl(token)}$body</script></body>"
    }
}
