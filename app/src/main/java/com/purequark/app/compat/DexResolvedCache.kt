package com.purequark.app.compat

import java.util.concurrent.ConcurrentHashMap

/** Cache-only callers never acquire the background scanner's lock. */
internal class DexResolvedCache<T : Any> {
    private val values = ConcurrentHashMap<String, T>()

    fun get(key: String, validate: (T) -> Boolean): T? {
        val value = values[key] ?: return null
        if (runCatching { validate(value) }.getOrDefault(false)) return value
        values.remove(key, value)
        return null
    }

    fun put(key: String, value: T) { values[key] = value }
    fun clear() { values.clear() }
}

/** Missing cache is a deferred installation, not a failed target search. */
internal class DexResolutionDeferred(val key: String) : RuntimeException("Target awaits background resolution: $key")
