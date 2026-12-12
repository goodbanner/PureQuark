package com.purequark.app.feature.video.subtitle.locator

import android.view.View
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** The renderer is discovered by DexKit; following members are validated public Apollo ABI. */
internal class SubtitleLiveTargets(val callback: SubtitleRenderTargets) {
    private val subtitle: Class<*> = callback.render.parameterTypes.single()
    private val renderer: Class<*> = callback.render.declaringClass
    val text: Method = renderer.getMethod("renderText", CharSequence::class.java)
    val view: Method = renderer.getMethod("getSubtitleView").also { check(View::class.java.isAssignableFrom(it.returnType)) }
    val stop: Method = renderer.getMethod("stop")
    val subtitleText: Method = subtitle.getMethod("getText")
    val start: Method = subtitle.getMethod("getStartTimeUs")
    val end: Method = subtitle.getMethod("getEndTimeUs")
    val continuous: Method = subtitle.getMethod("isContinuousText")
    val bitmaps: Method = subtitle.getMethod("getBitmapInfos")
    val listener: Field = callback.execute.declaringClass.declaredFields.single { field ->
        !Modifier.isStatic(field.modifiers) && field.type.isInterface && field.type.methods.any {
            it.returnType == Void.TYPE && it.parameterTypes.toList() == listOf(subtitle)
        }
    }.apply { isAccessible = true }
    private val deliver = listener.type.methods.single {
        it.returnType == Void.TYPE && it.parameterTypes.toList() == listOf(subtitle)
    }
    fun delivery(receiver: Any): Method = receiver.javaClass.getMethod(deliver.name, subtitle)
    init {
        check(text.returnType == Void.TYPE && start.returnType == java.lang.Long.TYPE && end.returnType == java.lang.Long.TYPE)
        check(subtitleText.returnType == String::class.java && continuous.returnType == java.lang.Boolean.TYPE)
    }
}
