package com.purequark.app.debug.browser.userscript

/** UC wire values are verified statically; lifecycle timing remains a runtime observation. */
internal enum class UserScriptProbeCase(
    val timing: String,
    val allFrames: Boolean,
    val isolated: Boolean,
    val blocked: Set<String> = emptySet(),
) {
    MAIN_TOP("t0", false, false),
    NATIVE_MISS("t0", true, true),
    NATIVE_BLOCK_ALL("t0", true, true),
    ISOLATED_BLOCKED("t0", true, true, setOf("cross")),
    ISOLATED_UPDATED("t0", true, true),
    TIMING_T1("t1", true, true),
    REMOVED("t0", true, true);

    val key: String get() = name.lowercase(java.util.Locale.ROOT)
    val expected: Set<String> get() = when {
        this in setOf(REMOVED, NATIVE_MISS, NATIVE_BLOCK_ALL) -> emptySet()
        allFrames -> setOf("top", "same", "cross", "dynamic") - blocked
        else -> setOf("top")
    }
}
