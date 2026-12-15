package com.purequark.app.debug.browser.userscript

import org.json.JSONArray

/** Apply the exact fixture policy before the payload. Native matching is tested separately. */
internal object UserScriptProbePolicy {
    fun address(token: String, port: Int, role: String): String =
        "http://${if (role == "top" || role == "same") "127.0.0.1" else "localhost"}:$port/$token/$role"

    fun whitelist(token: String, port: Int, case: UserScriptProbeCase): List<String> =
        if (case == UserScriptProbeCase.NATIVE_MISS) listOf(address(token, port, "never"))
        else listOf("top", "same", "cross", "dynamic").map { address(token, port, it) }

    fun blacklist(token: String, port: Int, case: UserScriptProbeCase): List<String> =
        if (case == UserScriptProbeCase.NATIVE_BLOCK_ALL) listOf("*")
        else case.blocked.map { address(token, port, it) }

    fun guard(token: String, port: Int, case: UserScriptProbeCase): String {
        val allowed = JSONArray(case.expected.sorted().map { address(token, port, it) })
        return """
            const allowed=$allowed;
            const admitted=allowed.includes(location.href) && ${if (case.allFrames) "true" else "window===window.top"};
            if (root) root.setAttribute(prefix+'gate',admitted ? 'allowed' : 'denied');
            if (!admitted) return;
        """.trimIndent()
    }
}
