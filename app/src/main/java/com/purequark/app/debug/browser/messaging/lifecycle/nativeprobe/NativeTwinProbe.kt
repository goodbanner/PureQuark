package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import android.os.Handler
import android.util.Log
import com.purequark.app.debug.ModuleLog
import com.purequark.app.debug.browser.BrowserProbeTargets
import com.purequark.app.debug.browser.messaging.MessageProbePolicy
import com.purequark.app.debug.browser.messaging.MessageProbeRegistration
import org.json.JSONObject

/** Observe same-URL ambiguity without using role/order to authorize a frame. */
internal class NativeTwinProbe(
    private val token: String, private val port: Int, private val main: Handler,
    private val target: BrowserProbeTargets, private val registration: MessageProbeRegistration,
    private val native: NativeLifecycleProbe?, private val routes: NativeRouteProbe?,
    private val routeCapability: String, private val finish: (Boolean) -> Unit,
) {
    private val capability = MessageProbePolicy.random()
    private val documents = mutableSetOf<String>()
    private var phase = 5
    private var messages = 0
    private var attempts = 0
    private var top = 0
    private var children = 0
    private var errors = 0
    fun start() {
        native?.boundary(5); routes?.boundary(5)
        registration.apply(NativeTwinScripts.isolated(token, port, capability, routeCapability), NativeTwinScripts.PATHS.map { NativeTwinScripts.url(token, port, it) })
        main.postDelayed({
            safely {
                native?.sampleOwnership("before_twin_load")
                target.load(NativeTwinScripts.url(token, port, "twin_top"))
                native?.sampleOwnership("after_twin_load")
                waitForDocuments()
            }
        }, 500)
        log("START", "sameUrlChildren=2 reload=concurrent nativeBinding=false")
    }
    fun message(data: JSONObject) {
        if (++messages > 12) { errors++; return }
        val path = data.optString("path"); val document = data.optString("document")
        if (data.optString("capability") != capability || path !in NativeTwinScripts.PATHS ||
            !Regex("[a-f0-9]{32}").matches(document) || !documents.add(document)) { errors++; return }
        native?.sampleOwnership("twin_document")
        if (path == "twin_top") top++ else children++
        log("DOCUMENT", "phase=$phase path=$path ordinal=${documents.size} senderBinding=unproven")
    }
    private fun waitForDocuments() {
        main.postDelayed({ safely {
            val expected = if (phase == 5) 2 else 4
            if (top != 1 || children < expected) {
                if (++attempts <= 12 && errors == 0) waitForDocuments()
                else { log("RESULT", "complete=false top=$top children=$children errors=$errors nativeBinding=false"); finish(false) }
            } else if (phase == 5) {
                phase = 6; attempts = 0; native?.boundary(6); routes?.boundary(6)
                native?.sampleOwnership("before_twin_reload")
                target.evaluate("main", "if(window.__pqReloadTwins)window.__pqReloadTwins()") {
                    native?.sampleOwnership("after_twin_reload")
                }
                waitForDocuments()
            } else {
                val complete = children == 4 && documents.size == 5 && errors == 0
                main.postDelayed({
                    log("RESULT", "complete=$complete top=$top children=$children errors=$errors nativeBinding=false automaticInvalidation=false")
                    finish(complete)
                }, 350)
            }
        } }, 700)
    }
    private fun safely(action: () -> Unit) {
        try { action() } catch (error: Throwable) { log("ERROR", "type=${(error.cause ?: error).javaClass.simpleName}"); finish(false) }
    }
    private fun log(stage: String, facts: String) {
        val line = "BROWSER_NATIVE_TWIN_$stage revision=1 $facts"
        Log.i("PureQuark", line); ModuleLog.write(Log.INFO, line)
    }
}
