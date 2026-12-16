package com.purequark.app.feature.browser.store

import android.util.Log
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

internal class BrowserStoreNetworkHook(
    private val module: ModuleMain,
    private val targets: BrowserStoreNetworkTargets,
) : AutoCloseable {
    private val policy = BrowserStoreNetworkPolicy()
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private val requests = AtomicInteger()
    private val responses = AtomicInteger()
    private val failures = AtomicInteger()
    @Volatile private var closed = false

    fun navigate(web: Any, url: String, normal: Boolean, version: String) {
        policy.navigate(web, url, normal && !closed, version)
    }

    fun forget(web: Any) { policy.forget(web) }

    fun install() {
        try {
            handles += module.hook(targets.request).setId("purequark.store.network.request")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                    val result = chain.proceed()
                    if (!closed) try {
                        val data = chain.getArg(1)
                        if (data != null) {
                            val url = targets.requestUrl.invoke(data) as? String ?: ""
                            val extra = targets.requestExtra.invoke(data) as? Map<*, *>
                            val mainUrl = extra?.get("uc-main-url") as? String
                            val resourceType = extra?.get("uc-res-type") as? String
                            val applied = policy.apply(chain.getArg(0), url, mainUrl,
                                { targets.requestHeaders.invoke(data) as? Map<*, *> },
                                { name -> targets.removeHeader.invoke(data, name) },
                                { name, value -> targets.setHeader.invoke(data, name, value) }, resourceType)
                            if (applied != null)
                                record(requests, "REQUEST origin=${BrowserStoreBridge.origin(url)} resource=${resource(extra)} changed=${applied.changed} incomingMobile=${applied.incomingMobile} verified=${applied.verified}")
                            else if (BrowserStoreUserAgent.requiresDesktop(url))
                                record(requests, "REQUEST_SKIPPED origin=${BrowserStoreBridge.origin(url)} resource=${resource(extra)} reason=${policy.rejectionReason(chain.getArg(0), url, mainUrl, resourceType) ?: "headers_unavailable"} webPresent=${chain.getArg(0) != null}")
                        }
                    } catch (error: Exception) { failure("REQUEST_FAILED", error) }
                    result
                }
            handles += module.hook(targets.response).setId("purequark.store.network.response")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                    val result = chain.proceed()
                    if (!closed) try {
                        val data = chain.getArg(1)
                        if (data != null) {
                            val url = targets.responseUrl.invoke(data) as? String ?: ""
                            val extra = targets.responseExtra.invoke(data) as? Map<*, *>
                            if (BrowserStoreUserAgent.requiresDesktop(url) &&
                                policy.admits(chain.getArg(0), url, extra?.get("uc-main-url") as? String,
                                    extra?.get("uc-res-type") as? String)) {
                                val status = targets.status.invoke(data) as Int
                                if (extra?.get("uc-res-type") == "0" || status in 300..399) {
                                    val headers = targets.responseHeaders.invoke(data) as? Map<*, *>
                                    val location = headers?.entries?.firstOrNull { (it.key as? String)?.equals("Location", true) == true }?.value as? String
                                    val destination = runCatching { location?.let { URI(url).resolve(it).host } }.getOrNull()
                                    record(responses, "RESPONSE origin=${BrowserStoreBridge.origin(url)} resource=${resource(extra)} status=$status redirectHost=${destination ?: "none"}")
                                }
                            }
                        }
                    } catch (error: Exception) { failure("RESPONSE_FAILED", error) }
                    result
                }
            module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_STORE_NETWORK_INSTALLED revision=2 boundary=after_host_delegates identity=request_header mainFrame=pending_navigation")
        } catch (error: Throwable) { close(); throw error }
    }

    private fun resource(extra: Map<*, *>?): String = (extra?.get("uc-res-type") as? String)
        ?.takeIf { it.matches(Regex("[0-9]{1,2}")) } ?: "unknown"

    private fun record(counter: AtomicInteger, message: String) {
        if (counter.incrementAndGet() <= 40) module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_STORE_NETWORK_$message")
    }

    private fun failure(kind: String, error: Exception) {
        if (failures.incrementAndGet() <= 8) module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_STORE_NETWORK_$kind", error)
    }

    override fun close() {
        closed = true
        policy.clear()
        handles.asReversed().forEach { handle ->
            try { handle.unhook() } catch (error: Exception) { failure("UNHOOK_FAILED", error) }
        }
        handles.clear()
    }
}
