package com.purequark.app.feature.video

import com.purequark.app.compat.DexLocator
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

/** One independently reversible installation group; no global reflection hooks. */
internal class VideoHookGroup(
    val module: ModuleMain,
    val loader: ClassLoader,
    private val name: String,
    val scanOnly: Boolean = false,
) {
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    fun type(name: String): Class<*> = when (name) {
        "boolean" -> Boolean::class.javaPrimitiveType!!
        "int" -> Int::class.javaPrimitiveType!!
        "long" -> Long::class.javaPrimitiveType!!
        else -> Class.forName(name, false, loader)
    }

    fun method(owner: String, name: String, vararg parameters: String): Method {
        val locator = DexLocator.current() ?: error("Dex locator has not been initialized")
        return locator.pinned(owner, name, parameters.toList())
    }

    @Synchronized
    fun hook(method: Method, action: (XposedInterface.Chain) -> Any?) {
        if (scanOnly) return
        method.isAccessible = true
        handles += module.hook(method)
            .setId("purequark.video.$name.${handles.size}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (name == "diagnostics" && !com.purequark.app.debug.ModuleLog.detailed) chain.proceed()
                else action(chain)
            }
    }

    @Synchronized
    fun rollback() {
        handles.asReversed().forEach { handle ->
            try { handle.unhook() } catch (_: Throwable) { /* Continue rollback. */ }
        }
        handles.clear()
    }
}
