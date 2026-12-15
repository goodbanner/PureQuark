package com.purequark.app.debug.browser

import org.json.JSONObject

/** Only fixed probe expressions are evaluated, and only in the newly created probe WebView. */
internal object BrowserProbeScripts {
    fun head(token: String): String = """
        (() => {
          window.__pqProbeHead = ${JSONObject.quote(token)};
          window.__pqProbeHeadCount = (window.__pqProbeHeadCount || 0) + 1;
        })();
    """.trimIndent()

    fun mainInitialize(token: String): String = """
        (() => {
          window.__pqProbeWorld = 'main';
          return JSON.stringify({test:'main_init',ready:document.readyState,
            page:window.__pqProbePage === ${JSONObject.quote(token)},
            bridgeType:typeof window.PureQuarkBrowserProbe,
            methodType:window.PureQuarkBrowserProbe ? typeof window.PureQuarkBrowserProbe.report : 'missing',
            firstState:typeof window.__pqProbeFirst,headSeen:window.__pqProbeFirst === true,
            role:window.__pqProbeRole || 'unknown'});
        })()
    """.trimIndent()

    fun isolateInitialize(): String = """
        (() => {
          const prior = typeof window.__pqProbeWorld === 'undefined' ? 'undefined' : window.__pqProbeWorld;
          window.__pqProbeWorld = 'isolate';
          if (document.documentElement) document.documentElement.setAttribute('data-pq-probe-isolate','yes');
          return JSON.stringify({test:'isolate_init',prior,dom:!!document.documentElement,
            bridge:typeof window.PureQuarkBrowserProbe === 'object',ready:document.readyState});
        })()
    """.trimIndent()

    fun isolateRead(): String = """
        JSON.stringify({test:'isolate_read',value:window.__pqProbeWorld || 'undefined',
          dom:!!document.documentElement && document.documentElement.getAttribute('data-pq-probe-isolate') === 'yes'})
    """.trimIndent()

    fun mainRead(): String = """
        (() => {
          let crossBlocked = false;
          const frame = document.getElementById('cross');
          try { crossBlocked = !!frame && frame.contentDocument === null; } catch (_) { crossBlocked = true; }
          return JSON.stringify({test:'main_read',value:window.__pqProbeWorld || 'undefined',
            sharedDom:!!document.documentElement && document.documentElement.getAttribute('data-pq-probe-isolate') === 'yes',
            crossBlocked,frames:document.querySelectorAll('iframe').length});
        })()
    """.trimIndent()

    fun allFrames(token: String): String = """
        (() => {
          if (window.__pqProbePage !== ${JSONObject.quote(token)}) return 'not_probe';
          const role = window.__pqProbeRole || 'unknown';
          const payload = {role,top:window === window.top,ready:document.readyState};
          const ack = window.PureQuarkBrowserProbe.report(${JSONObject.quote(token)},'all_frame',JSON.stringify(payload));
          return JSON.stringify({test:'all_frame',role,ack:ack === 'ack:all_frame'});
        })()
    """.trimIndent()
}
