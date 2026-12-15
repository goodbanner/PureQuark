package com.purequark.app.debug.browser

import org.json.JSONObject

/** Local fixtures contain no user URLs, cookies, external scripts, or persistent browser state. */
internal object BrowserProbePages {
    val roles = setOf("top", "same", "cross", "dynamic")

    fun html(role: String, token: String, port: Int): String {
        require(role in roles)
        val capability = JSONObject.quote(token)
        val name = JSONObject.quote(role)
        val frames = if (role == "top") """
            <iframe id="same" title="同源框架" src="http://127.0.0.1:$port/$token/same"></iframe>
            <iframe id="cross" title="跨源框架" src="http://localhost:$port/$token/cross"></iframe>
        """.trimIndent() else ""
        val dynamic = if (role == "top") """
            setTimeout(() => {
              const frame = document.createElement('iframe');
              frame.id = 'dynamic'; frame.title = '动态跨源框架';
              frame.src = 'http://localhost:$port/$token/dynamic';
              document.body.appendChild(frame);
            }, 250);
        """.trimIndent() else ""
        return """
            <!doctype html><html><head><meta charset="utf-8">
            <script>
            window.__pqProbePage = $capability;
            window.__pqProbeRole = $name;
            window.__pqProbeFirst = window.__pqProbeHead === $capability;
            window.__pqProbeReport = (stage, extra) => {
              try {
                return window.PureQuarkBrowserProbe.report($capability,stage,JSON.stringify({
                  role:$name,top:window === window.top,ready:document.readyState,...extra
                }));
              } catch (_) { return 'bridge_missing'; }
            };
            window.__pqProbeReport('page_first',{headSeen:window.__pqProbeFirst,
              headCount:window.__pqProbeHeadCount || 0});
            </script>
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>PureQuark 内核测试页</title>
            <style>body{font:14px sans-serif;margin:12px}iframe{display:block;width:95%;height:55px;margin:8px 0;border:1px solid #888}</style>
            </head><body><p>测试框架：$role</p>$frames
            <script>
            window.addEventListener('load', () => {
              const ack = window.__pqProbeReport('page_ready',{headSeen:window.__pqProbeFirst});
              window.__pqProbeReport('bridge_ack',{ack:ack === 'ack:page_ready'});
              $dynamic
            }, {once:true});
            </script></body></html>
        """.trimIndent()
    }
}
