package com.purequark.app.feature.extension.runtime.userscript

import org.json.JSONArray
import org.json.JSONObject

/** Source-order preserving functions; package scripts are embedded unchanged, never rewritten. */
internal object ExtensionUserScriptBundle {
    fun compile(template: String, config: JSONObject, scripts: JSONArray): String = buildString {
        append('(').append(template).append(")(").append(config).append(",[")
        for (index in 0 until scripts.length()) {
            if (index > 0) append(',')
            val item = scripts.getJSONObject(index)
            append("{id:").append(JSONObject.quote(item.getString("id")))
            append(",runAt:").append(JSONObject.quote(item.optString("runAt", "document_idle")))
            append(",matches:").append(matcher(item)).append(",run:function(){\n")
            val sources = item.getJSONArray("sources")
            for (source in 0 until sources.length()) append("(function(){\n").append(sources.getString(source)).append("\n}).call(globalThis);\n")
            append("}}")
        }
        append("]);\n")
    }
    private fun matcher(item: JSONObject): String = $$"""
        function(value){
          const spec=$${JSONObject(item.toString()).apply { remove("sources"); remove("js") }};
          const glob=(pattern,text,question=true)=>new RegExp('^'+Array.from(pattern,c=>c==='*'?'.*':c==='?'&&question?'.':c.replace(/[.*+?^${}()|[\]\\]/g,'\\$&')).join('')+'$').test(text);
          let url;try{url=new URL(value);}catch(_){return false;}
          if(!['http:','https:'].includes(url.protocol)||url.username||url.password)return false;
          const match=pattern=>{if(pattern==='<all_urls>')return true;const p=pattern.match(/^(\*|https?|file|ftp):\/\/([^/]*)(\/.*)$/);if(!p)return false;
            const host=p[2].toLowerCase();return (p[1]==='*'||url.protocol===p[1]+':')&&(host==='*'||host.startsWith('*.')&&(url.hostname===host.slice(2)||url.hostname.endsWith(host.slice(1)))||url.hostname===host)&&glob(p[3],url.pathname+url.search,false);};
          return spec.matches.some(match)&&!spec.excludeMatches?.some(match)&&(!spec.includeGlobs?.length||spec.includeGlobs.some(pattern=>glob(pattern,value)))&&!spec.excludeGlobs?.some(pattern=>glob(pattern,value));
        }
    """.trimIndent()
}
