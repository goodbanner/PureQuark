package com.purequark.app.compat

import java.io.IOException

internal class DexEnvironmentException(val stage: String, cause: Throwable) : RuntimeException(stage, cause)
internal class DexMatchException(message: String) : IllegalStateException(message)

/** Native/IO errors must not poison semantic target caches. Logs never include network payloads. */
internal object DexScanFailure {
    fun environment(error: Throwable): Boolean = error is DexEnvironmentException ||
            error is LinkageError || error is IOException || error is SecurityException

    fun restoredState(state: String?): String = when (state) {
        "success", "not_found" -> state
        else -> "pending" // One automatic attempt per process; no timer-driven retry loop.
    }

    fun detail(error: Throwable): String {
        val root = error.cause ?: error
        val stage = (error as? DexEnvironmentException)?.stage ?: "target_match"
        return "stage=$stage type=${root.javaClass.simpleName} message=${redact(root.message.orEmpty())}"
    }

    fun sanitized(error: Throwable): Throwable = RuntimeException(detail(error)).apply {
        stackTrace = error.stackTrace
        error.cause?.let { source ->
            initCause(RuntimeException("${source.javaClass.simpleName}: ${redact(source.message.orEmpty())}").apply {
                stackTrace = source.stackTrace
            })
        }
    }

    private fun redact(message: String): String = message
        .replace(Regex("(?i)https?://\\S+"), "<url>")
        .replace(Regex("(?i)(cookie|authorization|password|token)\\s*[:=][^\\r\\n]*"), "$1=<redacted>")
        .replace('\n', ' ').replace('\r', ' ').take(1000)
}
