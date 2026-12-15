package com.purequark.app.debug.browser.messaging.lifecycle

import org.json.JSONObject

/** Commands operate on owned fixture frames only. Page reports are liveness observations. */
internal object LifecyclePages {
    fun html(path: String, token: String, port: Int): String {
        val policy = LifecyclePolicy(token, port)
        fun quote(value: String): String = JSONObject.quote(value)
        val controls = if (path == "top") """
            const frame=(name,url)=>{const f=document.createElement('iframe');f.id=name;f.src=url;document.body.appendChild(f);};
            window.__pqLifecycleStep=name=>{
              if(name==='same_reload')document.getElementById('same').src=${quote(policy.url("same"))};
              else if(name==='same_next')document.getElementById('same').src=${quote(policy.url("same_next"))};
              else if(name==='cross_next')document.getElementById('cross').src=${quote(policy.url("cross_next"))};
              else if(name==='remove')document.getElementById('dynamic').remove();
              else if(name==='recreate')frame('dynamic',${quote(policy.url("dynamic"))});
            };
            frame('same',${quote(policy.url("same"))});frame('cross',${quote(policy.url("cross"))});
            setTimeout(()=>frame('dynamic',${quote(policy.url("dynamic"))}),150);
        """ else ""
        return """
            <!doctype html><html><head><meta charset="utf-8"><script>
            window.__pqLifecycleReport=stage=>{try{window.PureQuarkBrowserProbe.report(${quote(token)},stage,JSON.stringify({
              path:${quote(path)},role:${quote(policy.role(path))},packets:window.__pqPackets||0,credentialSeen:window.__pqCredential===true,
              plaintextSeen:window.__pqPlaintext===true}));}catch(_){}};
            window.addEventListener('message',e=>{if(e.data&&e.data.channel===${quote(token + "_lifecycle_reply")}){
              window.__pqPackets=(window.__pqPackets||0)+1;
              if(JSON.stringify(e.data).includes('"outcome"'))window.__pqPlaintext=true;
            }});
            const debug=console.debug.bind(console);console.debug=(...args)=>{
              try{const s=String(args[0]),prefix=${quote(LifecycleScripts.prefix(token))};
                if(s.startsWith(prefix)&&JSON.parse(s.slice(prefix.length)).capability)window.__pqCredential=true;
              }catch(_){}debug(...args);
            };
            window.__pqLifecycleReport('page_first');
            window.addEventListener('load',()=>window.__pqLifecycleReport('page_ready'),{once:true});
            </script><title>消息生命周期验证</title></head><body><p>受控测试：$path</p><script>$controls</script></body></html>
        """.trimIndent()
    }
}
