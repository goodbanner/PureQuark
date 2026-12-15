package com.purequark.app.feature.extension.importer

import android.app.Activity
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

internal class ExtensionImportCoordinator(private val module: ModuleMain, private val repository: ExtensionRepository) {
    private val pending = WeakHashMap<Activity,Int>()
    private val hooks = mutableMapOf<Method,XposedInterface.HookHandle>()
    private var nextCode = 0x5e00

    @Suppress("DEPRECATION")
    fun launch(activity: Activity) {
        if (pending.containsKey(activity)) return
        try {
            val owner=generateSequence<Class<*>>(activity.javaClass) { it.superclass }
                .firstNotNullOf { type -> runCatching { type.getDeclaredMethod("onActivityResult",
                    Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Intent::class.java) }.getOrNull() }
            if(owner !in hooks) hooks[owner]=module.hook(owner.apply { isAccessible=true })
                .setId("purequark.extensions.picker.${hooks.size}")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                    val host=chain.thisObject as? Activity
                    val code=chain.getArg(0) as Int
                    if(host==null || pending[host]!=code) chain.proceed() else {
                        pending.remove(host)
                        val uri=(chain.getArg(2) as? Intent)?.data
                        if(chain.getArg(1)==Activity.RESULT_OK && uri!=null) {
                            val reference=WeakReference(host)
                            repository.importPackage(uri) { message ->
                                reference.get()?.takeUnless { it.isDestroyed || it.isFinishing }?.let {
                                    Toast.makeText(it,message,Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        null
                    }
                }
            val code=nextCode++
            if(nextCode>0x5eff)nextCode=0x5e00
            pending[activity]=code
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE);type="*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("application/x-chrome-extension","application/zip","application/octet-stream"))
            },code)
        } catch(error:Exception) {
            pending.remove(activity)
            module.record(Log.WARN,ModuleMain.TAG,"EXTENSION_IMPORT_PICKER_FAILED",error)
            Toast.makeText(activity,"无法打开扩展包选择器",Toast.LENGTH_LONG).show()
        }
    }
}
