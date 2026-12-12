package com.purequark.app.hook

internal class StartupGate(private val host: String) {
    private var claimed = false

    @Synchronized
    fun claim(packageName: String): Boolean {
        if (claimed || packageName != host) return false
        claimed = true
        return true
    }
}
