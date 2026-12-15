package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import android.view.View
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.lang.reflect.Method
import java.util.IdentityHashMap

/** Read only the dedicated SDK object's typed ownership chain; never scan ordinary tabs. */
internal class NativeOwnershipProbe(private val captured: Any, private val implementation: Any) {
    private val fieldCache = mutableMapOf<Class<*>, List<Field>>()
    val contents: Any = checkNotNull(readContents(captured)) { "Diagnostic WebContents is not ready" }
    private val identities = IdentityHashMap<Any, Int>()
    private var sequence = 0
    private var samples = 0

    fun snapshot(stage: String): String {
        check(++samples <= 32) { "Ownership observation budget exhausted" }
        val baseline = number(contents)
        val capturedNow = readContents(captured)
        val route = runCatching { currentAwContents() }
        val candidates = route.getOrDefault(emptyList())
        val states = candidates.joinToString(";") { aw ->
            val value = readContents(aw)
            "aw:${number(aw)},contents:${number(value)},proxy:${number(proxy(value))},destroyed:${destroyed(value)}"
        }.ifEmpty { "none" }
        val status = route.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName } ?: "resolved"
        return "stage=$stage baselineContents=$baseline capturedAw=${number(captured)} " +
            "capturedContents=${number(capturedNow)} capturedProxy=${number(proxy(capturedNow))} " +
            "routeCandidates=${candidates.size} routeStates=$states capturedOnRoute=${candidates.any { it === captured }} " +
            "baselineOnRoute=${candidates.any { readContents(it) === contents }} " +
            "baselineDestroyed=${destroyed(contents)} capturedDestroyed=${destroyed(capturedNow)} route=$status"
    }

    /** Only a single directly reachable AwContents can establish a new diagnostic owner. */
    fun currentContents(): Any {
        val aw = currentAwContents().singleOrNull() ?: error("aw_missing_or_ambiguous")
        return checkNotNull(readContents(aw)) { "current_contents_unavailable" }
    }

    fun registrationMethod(): Method {
        val signature = arrayOf(Any::class.java, String::class.java, Class::class.java)
        return captured.javaClass.declaredMethods.singleOrNull {
            it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) &&
                it.parameterTypes.contentEquals(signature)
        }?.apply { isAccessible = true } ?: error("bridge_contract_missing_or_ambiguous")
    }

    /** Call only after the session bridge object and its name match exactly. */
    fun copiedContents(receiver: Any): Any {
        check(receiver.javaClass === captured.javaClass) { "copied_aw_class_changed" }
        val (view, holder) = coreRoute()
        check(read(unique(receiver.javaClass, "android.view.ViewGroup"), receiver) === view) { "copied_view_mismatch" }
        val delegateField = fields(receiver.javaClass).singleOrNull { candidate ->
            candidate.type.name.startsWith("com.uc.webkit.impl.") &&
                fields(candidate.type).count { it.type === holder.javaClass } == 1
        } ?: error("copied_delegate_missing_or_ambiguous")
        val delegate = checkNotNull(read(delegateField, receiver)) { "copied_delegate_unavailable" }
        check(read(unique(delegate.javaClass, holder.javaClass.name), delegate) === holder) { "copied_holder_mismatch" }
        return checkNotNull(readContents(receiver)) { "copied_contents_unavailable" }
    }

    private fun currentAwContents(): List<Any> {
        val holder = coreRoute().second
        val candidates = fields(holder.javaClass).filter { it.type.name == AW_CONTENTS }
            .mapNotNull { read(it, holder) }
        val unique = IdentityHashMap<Any, Boolean>()
        candidates.forEach { unique[it] = true }
        check(unique.size <= 4) { "aw_candidate_budget" }
        return unique.keys.toList()
    }

    private fun coreRoute(): Pair<Any, Any> {
        // Read the live values on every call; cache declared field metadata only.
        val viewField = fields(implementation.javaClass).singleOrNull { View::class.java.isAssignableFrom(it.type) }
            ?: error("core_view_missing_or_ambiguous")
        val coreView = checkNotNull(read(viewField, implementation)) { "core_view_unavailable" }
        val holderField = fields(coreView.javaClass).singleOrNull { candidate ->
            candidate.type.name.startsWith("com.uc.webkit.impl.") &&
                fields(candidate.type).any { it.type.name == AW_CONTENTS }
        } ?: error("core_holder_missing_or_ambiguous")
        val holder = checkNotNull(read(holderField, coreView)) { "core_holder_unavailable" }
        return coreView to holder
    }

    private fun readContents(aw: Any): Any? = read(unique(aw.javaClass, WEB_CONTENTS), aw)
    private fun proxy(value: Any?): Any? = value?.let { read(unique(it.javaClass, PROXY), it) }
    private fun destroyed(value: Any?): String = value?.let { owner ->
        owner.javaClass.methods.singleOrNull {
            it.name == "isDestroyed" && it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType
        }?.invoke(owner)?.toString()
    } ?: "unknown"
    private fun number(value: Any?): Int =
        if (value == null) 0 else identities[value] ?: (++sequence).also { identities[value] = it }
    private fun unique(type: Class<*>, name: String): Field =
        fields(type).singleOrNull { it.type.name == name } ?: error("Typed owner field missing or ambiguous")
    private fun fields(type: Class<*>): List<Field> = fieldCache.getOrPut(type) {
        generateSequence(type) { it.superclass }.take(8).flatMap { it.declaredFields.asSequence() }
            .filterNot { Modifier.isStatic(it.modifiers) }.toList()
    }
    private fun read(field: Field, owner: Any): Any? {
        field.isAccessible = true
        return field.get(owner)
    }

    private companion object {
        const val AW_CONTENTS = "org.chromium.android_webview.AwContents"
        const val WEB_CONTENTS = "org.chromium.content_public.browser.WebContents"
        const val PROXY = "org.chromium.content.browser.webcontents.WebContentsObserverProxy"
    }
}
