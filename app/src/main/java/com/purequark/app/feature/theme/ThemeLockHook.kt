package com.purequark.app.feature.theme

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.util.Log
import com.purequark.app.compat.DexLocator
import com.purequark.app.compat.DexResolutionDeferred
import com.purequark.app.config.ModuleSettings
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

internal class ThemeLockHook(private val module: ModuleMain, private val loader: ClassLoader) {
    private var configured = false
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    fun install(context: Context) {
        if (configured || context.packageName != ModuleMain.HOST) return
        runCatching { configure(context) }.onFailure { error ->
            handles.asReversed().forEach { handle ->
                try { handle.unhook() } catch (_: Throwable) { /* Continue rollback. */ }
            }
            handles.clear()
            if (error is DexResolutionDeferred) {
                status = "主题目标待后台解析，完成后自动安装"
                throw error
            }
            status = "主题初始化失败：${error.javaClass.simpleName}；查看 THEME_INSTALL_FAILED 日志"
            module.record(Log.WARN, ModuleMain.TAG, "THEME_INSTALL_FAILED", error)
            throw error
        }
    }

    private fun configure(context: Context) {
        val settings = ModuleSettings.fromHost(context).snapshot()
        val mode = settings.themeMode
        module.record(Log.INFO, ModuleMain.TAG, "THEME_CONFIG enabled=${settings.themeLocking} mode=${mode.value}")
        if (!settings.themeLocking) {
            status = "当前未接管主题；修改后重启夸克生效"
            return
        }
        val locator = DexLocator.get(context, loader, module)
        val targets = locator.batch { ThemeTargets.resolve(locator) }
        fun hook(method: Method, key: String, value: () -> Any, write: Boolean) {
            handles += module.hook(method).setId("purequark.theme.${handles.size}")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    if (chain.getArg(0) != key) chain.proceed()
                    else if (!write) value()
                    else {
                        val arguments = chain.args.toTypedArray()
                        arguments[1] = value()
                        chain.proceed(arguments)
                    }
                }
        }
        hook(targets.readMode, ThemeTargets.MODE_KEY, { mode.hostValue }, false)
        hook(targets.writeMode, ThemeTargets.MODE_KEY, { mode.hostValue }, true)
        val night = {
            val bits = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            mode.night(bits == Configuration.UI_MODE_NIGHT_YES)
        }
        hook(targets.readNight, ThemeTargets.NIGHT_KEY, night, false)
        hook(targets.writeNight, ThemeTargets.NIGHT_KEY, night, true)
        status = "主题已锁定：${mode.title}；已使用 DexKit 校验设置读写链"
        configured = true
        module.record(Log.INFO, ModuleMain.TAG, "THEME_INSTALLED mode=${mode.value}")
    }

    companion object {
        @Volatile var status: String = "主题状态尚未初始化"
            private set
    }
}
