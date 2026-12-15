package com.purequark.app.debug.browser.messaging.relay

import org.json.JSONObject

/** Observe child-initiated navigation without writing the parent's iframe src attribute. */
internal object CrossRelayNavigation {
    const val PATH = "relay_other"
    val PHASES = setOf("self_reload", "self_cross")

    fun url(token: String, port: Int): String = "http://127.0.0.1:$port/$token/$PATH"

    fun page(): String = """
        let navigationWatch=null;
        globalThis.__pqRelayWatch=phase=>{
          const children=Array.from(document.querySelectorAll('iframe'));
          navigationWatch={phase,entries:children.map(frame=>({frame,src:frame.getAttribute('src'),win:frame.contentWindow})),loads:0};
          for(const frame of children)frame.onload=()=>{
            if(++navigationWatch.loads===children.length)report(phase);
          };
        };
        globalThis.__pqRelayInspectNavigation=()=>{
          if(!navigationWatch)return {missing:true};
          const w=navigationWatch;
          return {phase:w.phase,loads:w.loads,frames:document.querySelectorAll('iframe').length,
            srcUnchanged:w.entries.every(entry=>entry.frame.getAttribute('src')===entry.src),
            windowStable:w.entries.every(entry=>entry.frame.contentWindow===entry.win),
            connected:w.entries.every(entry=>entry.frame.isConnected)};
        };
    """.trimIndent()

    fun watch(phase: String): String {
        require(phase in PHASES)
        return "globalThis.__pqRelayWatch(${JSONObject.quote(phase)});'watching'"
    }

    fun inspect(): String = "JSON.stringify(globalThis.__pqRelayInspectNavigation())"
}
