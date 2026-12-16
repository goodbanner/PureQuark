package com.purequark.app.ui.extension

import android.app.Activity
import android.content.Intent
import androidx.core.net.toUri
import androidx.core.text.htmlEncode
import android.util.Log
import android.view.View
import android.widget.Toast
import com.purequark.app.feature.browser.internal.BrowserInternalRoute
import com.purequark.app.feature.browser.internal.BrowserInternalTargets
import com.purequark.app.feature.browser.internal.BrowserInternalHistory
import com.purequark.app.feature.browser.internal.BrowserInternalDocumentPolicy
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.importer.ExtensionImportCoordinator
import com.purequark.app.feature.extension.model.HostAccess
import com.purequark.app.feature.extension.runtime.ExtensionRuntime
import com.purequark.app.feature.extension.runtime.session.ExtensionProcessSessions
import com.purequark.app.debug.browser.extension.ExtensionBackgroundProbe
import com.purequark.app.hook.ModuleMain
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.UUID

/** A document in an existing host tab. This class never owns a Dialog or an extra WebView. */
internal class ExtensionManagerHost(
    window: View,
    private val targets: BrowserInternalTargets,
    private val activity: Activity,
    private val module: ModuleMain,
    private val repository: ExtensionRepository,
    private val importer: ExtensionImportCoordinator,
    private val document: () -> String,
    private val openTab: (BrowserInternalRoute) -> Unit,
) : AutoCloseable {
    private val window = WeakReference(window)
    private var web = WeakReference<Any>(null)
    private var route = BrowserInternalRoute()
    private var token = ""
    private var ready = false
    private var closed = false
    private var subscription: AutoCloseable? = null
    private val history = BrowserInternalHistory()
    private var fallbackHistory = false
    private var console: Any? = null
    val address: BrowserInternalRoute get() = route

    fun visible(): Boolean = window.get()?.let {
        it.isAttachedToWindow && targets.window.getMethod("isCurrentWindow").invoke(it) == true
    } == true
    fun select(value: BrowserInternalRoute) { if (value != route) load(value) }

    fun load(value: BrowserInternalRoute, preserveHistory: Boolean = false) {
        val owner = window.get() ?: return
        console = null
        closed = false
        ready = false
        token = UUID.randomUUID().toString()
        route = value
        if (!preserveHistory) { history.reset(value); fallbackHistory = false }
        if (value.view in setOf("options", "page")) { loadConsole(owner, value); return }
        val html = document().replace("/*DOCUMENT_TOKEN*/", token)
        targets.recoveryUrl.invoke(owner, route.url)
        targets.recoveryTitle.invoke(owner, "扩展程序")
        // The fifth HTML-loading argument is the real history URL, not a display-only alias.
        targets.load(owner, route.url, html)
        web = WeakReference(targets.web(owner))
        if (subscription == null) subscription = repository.observe { render() }
        module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TAB_DOCUMENT revision=3 route=" + if (route.id == null) "list" else "detail")
    }

    fun owns(value: Any): Boolean = web.get() === value || window.get()?.let { targets.web(it) === value } == true

    fun prompt(value: Any, source: String, message: String): String? {
        if (closed || !owns(value) || !message.startsWith("PureQuarkManager:$token:")) return null
        val raw = message.substringAfter("PureQuarkManager:$token:")
        if (raw.length > 8192) return """{"ok":false}"""
        val input = runCatching { JSONObject(raw) }.getOrNull() ?: return """{"ok":false}"""
        val currentUrl = targets.url(value)
        val policy = BrowserInternalDocumentPolicy.check(source, currentUrl, input.optString("href"))
        if (policy != BrowserInternalDocumentPolicy.Result.ALLOW) {
            val event = if (policy == BrowserInternalDocumentPolicy.Result.WAIT_FOR_URL)
                "EXTENSION_TAB_URL_PENDING" else "EXTENSION_TAB_ORIGIN_REJECTED"
            module.record(Log.WARN, ModuleMain.TAG, "$event source=${BrowserInternalDocumentPolicy.kind(source)} current=${BrowserInternalDocumentPolicy.kind(currentUrl)} href=${BrowserInternalDocumentPolicy.kind(input.optString("href"))}")
            return if (policy == BrowserInternalDocumentPolicy.Result.WAIT_FOR_URL) """{"ok":false,"retry":true}"""
            else """{"ok":false,"message":"内部页面地址未通过校验"}"""
        }
        val action = input.optString("action")
        val id = input.optString("id")
        if (id.isNotEmpty() && !id.matches(Regex("[a-p]{32}"))) return """{"ok":false}"""
        when (action) {
            "ready" -> {
                ready = true
                module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TAB_READY revision=3 hrefMatches=" +
                        (BrowserInternalRoute.parse(input.optString("href")) != null) + " origin=" +
                        input.optString("origin").replace(Regex("[^A-Za-z0-9:/._-]"), "_").take(80))
                return ExtensionManagerBridge.snapshot(repository.state)
            }
            "route" -> {
                val next = BrowserInternalRoute.parse(input.optString("url")) ?: return """{"ok":false}"""
                route = next
                window.get()?.let {
                    targets.recoveryUrl.invoke(it, route.url)
                    targets.recoveryTitle.invoke(it, "扩展程序")
                }
            }
            "navigate" -> {
                val next = BrowserInternalRoute.parse(input.optString("url")) ?: return """{"ok":false}"""
                if (!fallbackHistory) { history.reset(route); fallbackHistory = true }
                history.push(next)
                module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TAB_HISTORY mode=host_fallback")
                window.get()?.post { load(next, preserveHistory = true) }
            }
            "import", "unpacked" -> importer.launch(activity)
            "probeBackground" -> {
                if (!repository.state.developerMode) return """{"ok":false}"""
                val record = repository.state.extensions.firstOrNull { it.id == id } ?: return """{"ok":false}"""
                window.get()?.post { ExtensionBackgroundProbe.show(activity, module, record, repository.packages) }
            }
            "options" -> {
                val record = repository.state.extensions.firstOrNull { it.id == id && it.enabled && it.options != null && it.packageGeneration != null }
                    ?: return """{"ok":false}"""
                if (!ExtensionRuntime.canEnable(repository.state,record)) return """{"ok":false}"""
                window.get()?.post { openTab(BrowserInternalRoute(record.id, view = "options")) }
            }
            "consoleReport" -> {
                if (route.view !in setOf("options", "page") || console == null) return """{"ok":false}"""
                val facts = input.optJSONObject("facts") ?: return """{"ok":false}"""
                fun labels(key: String): String {
                    val values = facts.optJSONArray(key) ?: return ""
                    return (0 until minOf(values.length(), 80)).mapNotNull { index -> values.optString(index)
                        .takeIf { it.matches(Regex("[A-Za-z._]{1,80}")) } }.joinToString(",")
                }
                val phase = facts.optString("phase").takeIf { it.matches(Regex("[a-z_]{1,48}")) } ?: "unknown"
                val faults = facts.optJSONArray("faults")
                val faultLabels = (0 until minOf(faults?.length() ?: 0, 24)).mapNotNull { index ->
                    val fault = faults?.optJSONObject(index) ?: return@mapNotNull null
                    fun safe(key: String): String = fault.optString(key).takeIf { it.matches(Regex("[A-Za-z_]{1,48}")) } ?: "unknown"
                    "${safe("source")}:${safe("code")}:${safe("type")}:${fault.optInt("line")}:${fault.optInt("column")}"
                }.joinToString(",")
                val backend = facts.optString("backendId").takeIf { it.matches(Regex("[a-f0-9-]{36}")) } ?: "none"
                module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_CONSOLE_SAMPLE revision=5 phase=$phase backend=$backend beats=${facts.optLong("backendBeats")} elapsedMs=${facts.optLong("elapsedMs")} backendReady=${facts.optBoolean("backendReady")} readyAttempts=${facts.optInt("readyAttempts")} readyMs=${facts.optLong("readyMs", -1)} firstContentMs=${facts.optLong("firstContentMs", -1)} secureContext=${facts.optBoolean("secureContext")} randomUUID=${facts.optBoolean("randomUUID")} randomValues=${facts.optBoolean("randomValues")} worker=${facts.optBoolean("worker")} page=${facts.optBoolean("page")} ports=${facts.optInt("ports")} replies=${facts.optInt("replies")} elements=${facts.optInt("elements")} errors=${facts.optJSONArray("errors")?.length() ?: 0} errorTotal=${facts.optLong("errorTotal")} faultGroups=${facts.optInt("faultGroupCount")} droppedFaults=${facts.optLong("droppedFaults")} steps=${labels("steps")} faults=$faultLabels unsupported=${labels("unsupported")} methods=${labels("methods")} rejected=${labels("errorApis")}")
            }
            "developer" -> repository.developer(input.optBoolean("value"))
            "enabled" -> {
                val record = repository.state.extensions.firstOrNull { it.id == id } ?: return """{"ok":false}"""
                if (input.optBoolean("value") && !ExtensionRuntime.canEnable(repository.state, record))
                    return """{"ok":false,"message":"请开启开发者模式并导入含原版控制台的完整扩展包"}"""
                if(input.getBoolean("value")) window.get()?.post { ExtensionInstallDialog.enable(activity,repository,record) }
                else repository.enable(id,false)
            }
            "userScripts" -> repository.allowUserScripts(id, input.getBoolean("value"))
            "pin" -> repository.pinAction(id, input.optBoolean("value"))
            "remove" -> ExtensionUiRouter.confirmRemove(activity, repository, id)
            "access" -> {
                val access = runCatching { HostAccess.valueOf(input.optString("access")) }.getOrNull()
                    ?: return """{"ok":false}"""
                val site = input.optString("site").takeIf { it.isNotBlank() }
                val origin = site?.let(com.purequark.app.feature.extension.permission.ExtensionAccessPolicy::origin)
                if (access == HostAccess.ON_SITE && origin == null) return """{"ok":false,"message":"请输入有效网站地址"}"""
                repository.access(id, access, origin)
            }
            "store" -> repository.state.extensions.firstOrNull { it.id == id }?.install?.detailUrl?.let { url ->
                activity.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())
                    .setPackage(activity.packageName))
            }
            "update" -> window.get()?.post { repository.storeService?.updates?.checkAll(force=true) { result ->
                if(!activity.isFinishing) Toast.makeText(activity,result,Toast.LENGTH_LONG).show()
            } ?: Toast.makeText(activity,"商店更新服务尚未就绪",Toast.LENGTH_LONG).show() }
            "inspect", "unsupported", "pack" ->
                Toast.makeText(activity, ExtensionRuntime.UNAVAILABLE_REASON, Toast.LENGTH_LONG).show()
            else -> return """{"ok":false}"""
        }
        return """{"ok":true}"""
    }

    private fun render() {
        if (!ready || closed || route.view in setOf("options", "page")) return
        val target = web.get() ?: return
        if (BrowserInternalRoute.parse(targets.url(target)) == null) { close(); return }
        targets.evaluate(target, "window.pqRender&&window.pqRender(" + ExtensionManagerBridge.snapshot(repository.state) + ")")
    }

    val handlesBack: Boolean get() = fallbackHistory && history.canBack
    val handlesForward: Boolean get() = fallbackHistory && history.canForward
    fun goBack() { history.back()?.let { load(it, preserveHistory = true) } }
    fun goForward() { history.forward()?.let { load(it, preserveHistory = true) } }
    fun reload() { load(route, preserveHistory = true) }
    fun restore(value: BrowserInternalRoute) {
        load(value, preserveHistory = fallbackHistory && history.current == value)
    }

    override fun close() {
        if (closed) return
        closed = true; ready = false; token = ""
        console = null
        subscription?.close(); subscription = null; web.clear()
    }

    private fun loadConsole(owner: View, value: BrowserInternalRoute) {
        subscription?.close(); subscription = null
        val record = repository.state.extensions.firstOrNull { it.id == value.id }
        fun show(html: String) {
            targets.recoveryUrl.invoke(owner, value.url)
            targets.recoveryTitle.invoke(owner, "原版管理控制台")
            targets.load(owner, value.url, html)
            web = WeakReference(targets.web(owner))
        }
        fun message(text: String) = "<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><p>${text.htmlEncode()}</p>"
        if (record == null || !record.enabled || !ExtensionRuntime.canEnable(repository.state,record)) { show(message("请先启用扩展，并确认完整扩展包已导入")); return }
        show(message("正在打开原版管理控制台…"))
        val session = Any()
        console = session
        ExtensionProcessSessions.acquire(activity, module, record, repository) { result ->
            if (closed || console !== session || route != value) return@acquire
            result.fold({ url ->
                val pageUrl = if (value.view == "page") try { ExtensionProcessSessions.page(record.id, checkNotNull(value.page)) }
                    catch (error: Exception) { show(message(error.message ?: "扩展页面打开失败")); return@fold } else url
                val origin = java.net.URI(pageUrl).let { "${it.scheme}://${it.rawAuthority}" }
                val reportPrefix = JSONObject.quote("PureQuarkManager:$token:")
                val href = JSONObject.quote(value.url)
                show("""<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-src $origin; base-uri 'none'; form-action 'none'"><title>扩展程序页面</title><style>html,body{margin:0;height:100%;overflow:hidden}body{display:flex;flex-direction:column;background:#fff;color:#333}iframe{flex:1;min-height:0;width:100%;border:0}</style></head><body><iframe id="console" title="扩展程序页面" src="$pageUrl"></iframe><script>
                const frame=document.getElementById('console');
                addEventListener('message',event=>{if(event.source!==frame.contentWindow||event.origin!==${JSONObject.quote(origin)}||event.data?.kind!=='pqConsoleReport')return;
                const f=event.data.facts||{},facts={phase:f.phase,backendId:f.backendId,backendBeats:Number(f.backendBeats)||0,elapsedMs:Number(f.elapsedMs)||0,backendReady:f.backendReady===true,readyAttempts:Number(f.readyAttempts)||0,readyMs:Number(f.readyMs)||0,firstContentMs:Number(f.firstContentMs)||0,errorTotal:Number(f.errorTotal)||0,faultGroupCount:Array.isArray(f.faultGroups)?f.faultGroups.length:0,droppedFaults:Number(f.droppedFaults)||0,steps:Array.isArray(f.steps)?f.steps.slice(0,24):[],faults:Array.isArray(f.faults)?f.faults.slice(0,24):[],secureContext:f.secureContext===true,randomUUID:f.randomUUID===true,randomValues:f.randomValues===true,worker:f.worker===true,page:f.page===true,ports:Number(f.ports)||0,replies:Number(f.replies)||0,elements:Number(f.elements)||0,errors:Array.isArray(f.errors)?f.errors.slice(0,32):[],unsupported:Array.isArray(f.unsupported)?f.unsupported.slice(0,80):[],methods:Array.isArray(f.methods)?f.methods.slice(0,64):[],errorApis:Array.isArray(f.errorApis)?f.errorApis.slice(0,80):[]};
                prompt($reportPrefix+JSON.stringify({action:'consoleReport',href:$href,facts}),'');});
                </script></body></html>""")
            }, { error -> console = null; show(message(error.message ?: "管理控制台启动失败，请导出日志")) })
        }
    }
}
