package com.purequark.app.debug.browser.userscript

import org.json.JSONObject

/** Report-only fixtures. DOM evidence is observable by the page and is not a secure IPC design. */
internal object UserScriptProbePages {
    fun injection(token: String, tag: String, port: Int): String = """
        (() => {
          const parts = location.pathname.split('/');
          if (parts[1] !== ${JSONObject.quote(token)} || !['top','same','cross','dynamic','outside'].includes(parts[2])) return;
          const root = document.documentElement;
          const prefix = 'data-pq-${token.take(8)}-';
          if (root) root.setAttribute(prefix+'native',(root.getAttribute(prefix+'native') || '')+${JSONObject.quote("$tag,")});
          ${UserScriptProbePolicy.guard(token, port, UserScriptProbeCase.entries.single { it.key == tag })}
          window.__pqRegisteredScript = ${JSONObject.quote(tag)};
          if (root) {
            root.setAttribute(prefix+'trace',(root.getAttribute(prefix+'trace') || '')+${JSONObject.quote("$tag,")});
            root.setAttribute(prefix+'state',document.readyState);
            root.setAttribute(prefix+'body',String(!!document.body));
          }
        })();
    """.trimIndent()

    private fun facts(token: String): String = """
        const root=document.documentElement, prefix='data-pq-${token.take(8)}-';
        const facts={trace:root.getAttribute(prefix+'trace') || 'none',
          nativeTrace:root.getAttribute(prefix+'native') || 'none',gate:root.getAttribute(prefix+'gate') || 'none',
          injectionState:root.getAttribute(prefix+'state') || 'none',
          injectionBody:root.getAttribute(prefix+'body') || 'none',
          global:window.__pqRegisteredScript || 'none'};
    """.trimIndent()

    fun html(role: String, token: String, port: Int, case: UserScriptProbeCase): String {
        val base = "http://localhost:$port/$token/"
        val frames = if (role == "top") """
            <iframe src="http://127.0.0.1:$port/$token/same"></iframe>
            <iframe src="${base}cross"></iframe>
            <iframe src="${base}outside"></iframe>
        """ else ""
        val dynamic = if (role == "top") """
            setTimeout(()=>{const f=document.createElement('iframe');f.src='${base}dynamic';document.body.appendChild(f)},150);
        """ else ""
        return """
            <!doctype html><html><head><meta charset="utf-8"><script>
            window.__pqProbeRole=${JSONObject.quote(role)};
            window.__pqRegistrationReport=(stage)=>{
              ${facts(token)}
              try { return window.PureQuarkBrowserProbe.report(${JSONObject.quote(token)},stage,
                JSON.stringify({role:${JSONObject.quote(role)},caseKey:${JSONObject.quote(case.key)},
                  ready:document.readyState,...facts})); } catch (_) { return 'bridge_missing'; }
            };
            window.__pqRegistrationReport('page_first');
            </script><title>用户脚本注册测试</title></head><body><p>测试框架：$role</p>$frames<script>
            window.addEventListener('load',()=>{window.__pqRegistrationReport('page_ready');$dynamic},{once:true});
            </script></body></html>
        """.trimIndent()
    }

    fun inspect(): String = """
        (()=>{if(window.__pqRegistrationReport)window.__pqRegistrationReport('all_frame');return 'sample_requested'})()
    """.trimIndent()

    fun isolate(): String = """
        JSON.stringify({value:window.__pqRegisteredScript || 'none'})
    """.trimIndent()
}
