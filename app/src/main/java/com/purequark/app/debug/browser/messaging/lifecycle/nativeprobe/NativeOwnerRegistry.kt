package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import java.util.Collections
import java.util.IdentityHashMap

/** Bounded diagnostic owners proven by this SDK instance's direct object chain, never by URL. */
internal class NativeOwnerRegistry(
    private val ownership: NativeOwnershipProbe,
    private val changed: (String) -> Unit,
) {
    internal class Owner(val generation: Int, val targets: NativeLifecycleTargets) {
        private val proxies: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
        fun refreshProxy() {
            val current = targets.currentProxy() ?: return
            check(proxies.contains(current) || proxies.size < 8) { "proxy_budget" }
            if (proxies.add(current)) check(targets.proxy.isInstance(current)) { "proxy_contract" }
        }
        fun ownsProxy(value: Any?): Boolean = value != null && proxies.contains(value)
    }
    private val owners = mutableListOf<Owner>()
    private var sealed = false
    private var route = "initial"
    private var observed = 0
    private var gaps = 0
    private var destroyedState = "none"
    val initial: NativeLifecycleTargets
    val generations: Int get() = owners.size

    init {
        val targets = NativeLifecycleTargets(ownership.contents)
        targets.checkContracts()
        initial = targets
        add(targets, "bridge_capture", "installed")
    }

    fun refresh(stage: String) {
        try {
            if (!sealed) {
                val current = ownership.currentContents()
                val owner = admit(current, "direct_sdk_chain", stage)
                observed = owner.generation
                transition("resolved", stage)
            }
            owners.forEach { it.refreshProxy() }
        } catch (error: Throwable) {
            val reason = error.message?.takeIf { Regex("[a-z_]{1,64}").matches(it) } ?: error.javaClass.simpleName
            transition(reason, stage)
        }
    }

    fun match(receiver: Any?, arguments: Array<Any?>, method: String): Owner? {
        val matches = owners.filter { owner ->
            val targets = owner.targets
            when {
                receiver === targets.contents || owner.ownsProxy(receiver) -> true
                targets.navigation.isInstance(receiver) -> targets.ownsNavigation(receiver) ||
                    method == "didStart" && arguments.lastOrNull() === targets.contents
                receiver == null && method == "create" -> arguments.getOrNull(1) === targets.contents
                else -> false
            }
        }
        return matches.singleOrNull()
    }

    fun copied(receiver: Any, stage: String): Int {
        check(!sealed) { "registry_sealed" }
        return admit(ownership.copiedContents(receiver), "bridge_copy_same_instance", stage).generation
    }

    fun seal() { sealed = true }
    fun disposal(): Pair<Boolean?, String> {
        val values = owners.map { owner ->
            owner.generation to runCatching { owner.targets.destroyed() }.getOrNull()
        }
        val all = when {
            values.isEmpty() -> null
            values.any { it.second == false } -> false
            values.all { it.second == true } -> true
            else -> null
        }
        val state = values.joinToString(",") { "${it.first}:${it.second ?: "unknown"}" }
        if (state != destroyedState) {
            destroyedState = state
            changed("stage=disposal generations=${owners.size} states=$state allDestroyed=${all ?: "unknown"}")
        }
        return all to state
    }
    fun summary(): String = "generations=$generations currentGeneration=$observed route=$route routeGaps=$gaps sealed=$sealed"
    fun clear() { owners.clear() }

    private fun admit(current: Any, proof: String, stage: String): Owner {
        owners.singleOrNull { it.targets.contents === current }?.let { return it }
        check(current.javaClass === initial.contents.javaClass) { "contents_class_changed" }
        check(owners.size < 4) { "generation_budget" }
        val targets = NativeLifecycleTargets(current)
        targets.checkContracts()
        check(targets.destroyed() == false) { "contents_not_live" }
        return add(targets, proof, stage)
    }

    private fun add(targets: NativeLifecycleTargets, proof: String, stage: String): Owner {
        val owner = Owner(owners.size + 1, targets)
        owner.refreshProxy()
        owners += owner
        changed("stage=admitted generation=${owner.generation} proof=$proof observedAt=$stage")
        return owner
    }
    private fun transition(next: String, stage: String) {
        if (next != route) {
            route = next
            if (next != "resolved") gaps++
            changed("stage=$stage route=$next currentGeneration=$observed")
        }
    }
}
