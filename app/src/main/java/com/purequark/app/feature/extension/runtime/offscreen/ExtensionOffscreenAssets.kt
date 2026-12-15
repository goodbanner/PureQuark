package com.purequark.app.feature.extension.runtime.offscreen

import com.purequark.app.feature.extension.packageio.ExtensionPackageStore
import com.purequark.app.feature.extension.resource.ExtensionResourcePath
import java.net.URI

/** Wraps a packaged HTML document; original package files remain untouched. */
internal class ExtensionOffscreenAssets(
    private val packages: ExtensionPackageStore,
    private val id: String,
    private val generation: String,
) {
    fun document(path: String, base: String): String {
        check(HTML.matches(path) && ExtensionResourcePath.entry(path) != null) { "Invalid offscreen path" }
        val original = checkNotNull(packages.resource(id, generation, path)) { "Offscreen document missing" }.readText()
        check(original.contains("<head>")) { "Offscreen head missing" }
        val mapped = Regex("\\b(src|href)=\"([^\"]+)\"").replace(original) { match ->
            val resolved = URI(path).resolve(match.groupValues[2]).toString()
            val resource = checkNotNull(ExtensionResourcePath.entry(resolved)) { "Invalid offscreen resource" }
            "${match.groupValues[1]}=\"${base}ext/$resource\""
        }
        return mapped.replaceFirst("<head>", "<head><script src=\"${base}_pq/offscreen-bridge/$path.js\"></script>")
    }

    private companion object {
        val HTML = Regex("[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*\\.html")
    }
}
