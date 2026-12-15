package com.purequark.app.feature.browser.runtime

import android.os.Looper
import com.purequark.app.feature.browser.internal.BrowserInternalRoute
import com.purequark.app.feature.browser.internal.BrowserInternalTabs
import com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress
import com.purequark.app.feature.extension.runtime.tabs.ExtensionBrowserService
import com.purequark.app.feature.extension.runtime.tabs.ExtensionTabRegistry
import org.json.JSONObject

/** Quark window operations. ExtensionTabOperations validates URLs, properties and ownership. */
internal class BrowserExtensionTabs(
    private val lifecycle: BrowserTabLifecycleHook,
    private val internal: BrowserInternalTabs,
    private val tabs: ExtensionTabRegistry,
    override val cookies: com.purequark.app.feature.extension.runtime.network.ExtensionCookieStore?,
) : ExtensionBrowserService {
    override fun execute(extensionId: String, operation: String, argument: JSONObject): JSONObject {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (operation == "tabs.remove") {
            val ids = argument.getJSONArray("ids")
            val windows = (0 until ids.length()).map { index ->
                val id = ids.getInt(index)
                checkNotNull(lifecycle.window(id)) { "Tab is closed" }
            }
            windows.forEach { internal.remove(it); lifecycle.destroy(it) }
            return JSONObject()
        }
        val properties = argument.getJSONObject("properties")
        val input = properties.getString("url")
        val address = ExtensionPageAddress.fromUrl(extensionId, input)
        val url = if (address != null) BrowserInternalRoute(extensionId, view = "page", page = address.document).url else input
        val window = when (operation) {
            "tabs.create" -> {
                check(lifecycle.normalWindowAvailable()) { "A normal browser tab must be active" }
                internal.create(url, properties.optBoolean("active", true))
            }
            "tabs.update" -> {
                val id = argument.getInt("id")
                checkNotNull(lifecycle.window(id)) { "Tab has closed" }.also { internal.navigate(it, url) }
            }
            else -> error("Unsupported browser operation")
        }
        val active = if (operation == "tabs.create") properties.optBoolean("active", true)
            else properties.optBoolean("active", tabs.get(argument.getInt("id"), extensionId)?.optBoolean("active") == true)
        val id = lifecycle.publish(window, input, active)
        return checkNotNull(tabs.get(id, extensionId)) { "Host has not bound the new tab yet" }
    }
}
