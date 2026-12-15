package com.purequark.app.feature.extension.runtime.tabs

import org.json.JSONObject

/** Browser engines implement this boundary. No extension-specific page or install command lives here. */
internal interface ExtensionBrowserService {
    val cookies: com.purequark.app.feature.extension.runtime.network.ExtensionCookieStore?
    fun execute(extensionId: String, operation: String, argument: JSONObject): JSONObject
}
