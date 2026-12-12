package com.purequark.app.feature.video.subtitle.locator

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import com.purequark.app.compat.DexLocator
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/** DexKit proves the host relationships. Reflection and per-instance Hooks execute UI changes. */
internal class SubtitleUiTargets(dex: DexLocator, val player: SubtitlePlayerTargets, loader: ClassLoader) {
    val inline: Class<*> = player.panel.declaringClass
    val info: Class<*> = player.panel.parameterTypes[1]
    val index: Method = info.getMethod("getIndex")
    private val inlineConstructor = inline.declaredConstructors.single {
        it.parameterCount == 5 && it.parameterTypes[0] == Context::class.java &&
                it.parameterTypes[1] == AttributeSet::class.java && it.parameterTypes[2] == Integer.TYPE &&
                it.parameterTypes[4] == Integer.TYPE
    }
    private val controller: Class<*> = inlineConstructor.parameterTypes[3]
    val mainPanel: Class<*> = dex.resolveClass("subtitle.ui.panel.v1", { owner ->
        ViewGroup::class.java.isAssignableFrom(owner) && owner.declaredFields.any { it.type == inline } &&
                owner.declaredFields.any { it.type == controller }
    }) { bridges ->
        with(dex) {
            strings(bridges, "pageStore", "itemStore", "showLevel2Panel").asSequence()
                .filter { it.name == "<init>" }.map { it.getClassInstance(loader) }
                .filter { owner -> ViewGroup::class.java.isAssignableFrom(owner) &&
                        owner.declaredFields.any { it.type == inline } && owner.declaredFields.any { it.type == controller } }
                .distinct().toList()
        }
    }
    private val panelBase: Class<*> = checkNotNull(mainPanel.superclass)
    private val controllerField = mainPanel.declaredFields.single { it.type == controller }.accessible()
    private val callback = mainPanel.declaredFields.single { it.type.name == "kotlin.jvm.functions.Function1" }.accessible()
    private val inlineController = inline.declaredFields.single { it.type == controller }.accessible()
    private val controllerConstructor = controller.declaredConstructors.single { it.parameterCount == 4 }
    private val controllerTypes = controllerConstructor.parameterTypes
    private val itemStore = controller.declaredFields.single { it.type == controllerTypes[1] }.accessible()
    private val pageStore = controller.declaredFields.single { it.type == controllerTypes[2] }.accessible()
    // The APK optimizer removed the concrete coordinator's constructor. Use the
    // controller's real notification interface; this picker owns its own adapter.
    private val viewCallbacks: Class<*> = controllerTypes[3].also { type ->
        check(type.isInterface && type.methods.all {
            Modifier.isStatic(it.modifiers) || it.returnType == Void.TYPE
        }) { "subtitle_view_callback_contract_changed" }
    }
    private val agent = Class.forName("com.quark.kmp.base.lifecycle.LifecycleAgent", false, loader)
        .declaredConstructors.single { it.parameterCount == 1 }
    val select: Method = controller.declaredMethods.single {
        !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && it.parameterCount == 3 &&
                it.parameterTypes[0] == info && it.parameterTypes[1] == java.lang.Boolean.TYPE
    }.apply { isAccessible = true }
    val update: Method = inline.declaredMethods.single {
        !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && it.parameterTypes.toList() == listOf(info)
    }.apply { isAccessible = true }
    private val adapter = inline.declaredFields.single {
        !Modifier.isStatic(it.modifiers) && it.type.declaredConstructors.any { ctor ->
            ctor.parameterCount == 3 && ctor.parameterTypes[0] == inline && ctor.parameterTypes[1] == List::class.java
        }
    }.accessible()
    private val adapterType = adapter.type
    private val adapterCallback = adapterType.declaredFields.single {
        it.type.name == "kotlin.jvm.functions.Function1"
    }.accessible()
    private val adapterSelect = adapterType.declaredMethods.single {
        !Modifier.isStatic(it.modifiers) && it.returnType == java.lang.Boolean.TYPE && it.parameterTypes.toList() == listOf(info)
    }.apply { isAccessible = true }
    private val shellType = dex.resolveClass("subtitle.ui.shell.v1", { owner ->
        panelBase.isAssignableFrom(owner) && owner.declaredConstructors.any {
            it.parameterTypes.toList() == listOf(Context::class.java)
        }
    }) { bridges ->
        with(dex) {
            strings(bridges, "languages", "confirmText", "onConfirm").asSequence()
                .filter { it.usingStrings.containsAll(listOf("languages", "confirmText", "onConfirm")) }
                .map { it.getClassInstance(loader) }.filter { panelBase.isAssignableFrom(it) &&
                        it.declaredConstructors.any { ctor -> ctor.parameterTypes.toList() == listOf(Context::class.java) } }
                .distinct().toList()
        }
    }
    // Derive the name from the host callback: R8 must not substitute the module's own Kotlin class.
    private val unit: Any = checkNotNull(checkNotNull(callback.type.classLoader)
        .loadClass(callback.type.name.substringBefore(".jvm.functions.") + ".Unit").getField("INSTANCE").get(null))
    private val dismissCallback = panelBase.declaredFields.single { it.type.name == "kotlin.jvm.functions.Function0" }.accessible()
    private val showFrom: Method = panelBase.getMethod("getShowFrom")
    private val theme: Method = panelBase.getMethod("getThemeType")
    val themeChanged: Method = dex.resolve("subtitle.ui.theme_changed.v1", { method ->
        method.declaringClass == mainPanel && !Modifier.isStatic(method.modifiers) &&
                method.returnType == Void.TYPE && method.parameterCount == 0
    }) { bridges ->
        mainPanel.declaredMethods.filter { method ->
            !Modifier.isStatic(method.modifiers) && method.returnType == Void.TYPE && method.parameterCount == 0 &&
                    bridges.mapNotNull { it.getMethodData(method) }.any { data ->
                        data.invokes.any { it.className == panelBase.name && it.name == "onThemeChanged" }
                    }
        }
    }
    val showMain: Method = dex.resolve("subtitle.ui.show_main.v1", {
        !Modifier.isStatic(it.modifiers) && View::class.java.isAssignableFrom(it.declaringClass) &&
                it.returnType == Void.TYPE && it.parameterCount == 5 &&
                it.parameterTypes[0] == showFrom.returnType && it.parameterTypes[1] == Integer.TYPE &&
                it.parameterTypes[4].isEnum
    }) { bridges ->
        with(dex) { strings(bridges, "showFrom", "pageStore", "itemStore", "scrollTo").mapNotNull { it.reflect() } }
    }
    private val close = dex.resolve("subtitle.ui.close.v1", { method ->
        method.declaringClass == panelBase && !Modifier.isStatic(method.modifiers) &&
                method.returnType == Void.TYPE && method.parameterCount == 0
    }) { bridges ->
        panelBase.declaredMethods.filter { method ->
            !Modifier.isStatic(method.modifiers) && method.returnType == Void.TYPE && method.parameterCount == 0 &&
                    bridges.mapNotNull { it.getMethodData(method) }.any { data ->
                        data.invokes.any { it.className == "kotlin.jvm.functions.Function0" && it.name == "invoke" }
                    }
        }
    }

    init {
        val dispatch = dex.resolve("subtitle.ui.select_dispatch.v1", { method ->
            method.declaringClass == controller && !Modifier.isStatic(method.modifiers) && method.parameterCount == 1
        }) { bridges ->
            bridges.asSequence().flatMap { it.getMethodData(select)?.callers.orEmpty().asSequence() }
                .mapNotNull { with(dex) { it.reflect() } }.filter {
                    it.declaringClass == controller && !Modifier.isStatic(it.modifiers) && it.parameterCount == 1
                }.distinct().toList()
        }
        dex.verifyCall(dispatch, select)
        check(panelBase.isAssignableFrom(shellType))
    }

    fun primary(panel: Any): Any = controllerField.get(panel) ?: error("controller_missing")
    fun inlineOwner(view: Any): Any = inlineController.get(view) ?: error("controller_missing")
    fun panelTheme(panel: Any): Int = theme.invoke(panel) as Int
    fun newRow(context: Context, owner: Any, panel: Any, track: Any): android.widget.TextView =
        makeRow(newInline(context, owner, panelTheme(panel)), track)
    fun trackIndex(track: Any): Int = index.invoke(track) as Int
    fun newShell(context: Context): ViewGroup = shellType.getConstructor(Context::class.java).newInstance(context) as ViewGroup
    fun newController(shell: Any, old: Any): Any {
        val lifecycle = panelBase.getMethod("getLifecycle").invoke(shell)
        val notifications = Proxy.newProxyInstance(viewCallbacks.classLoader, arrayOf(viewCallbacks)) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "PureQuarkSubtitlePickerNotifications"
                else -> {
                    check(method.returnType == Void.TYPE) { "subtitle_view_callback_contract_changed" }
                    null
                }
            }
        }
        return controllerConstructor.newInstance(agent.newInstance(lifecycle), itemStore.get(old), pageStore.get(old), notifications)
    }
    fun newInline(context: Context, owner: Any, theme: Int): ViewGroup =
        inlineConstructor.newInstance(context, null, 0, owner, theme) as ViewGroup
    fun bind(view: Any, tracks: List<Any>, selected: Any?): Any {
        player.panel.invoke(view, tracks, selected)
        return adapter.get(view) ?: error("adapter_missing")
    }
    fun selected(adapter: Any, value: Any) { adapterSelect.invoke(adapter, value) }
    fun adapterCount(value: Any): Int = adapterType.getMethod("getItemCount").invoke(value) as Int
    fun onSelect(adapter: Any, action: (Any) -> Unit) {
        adapterCallback.set(adapter, function(adapterCallback.type) { args ->
            args.firstOrNull()?.let(action)
        })
    }
    fun function(type: Class<*>, action: (Array<out Any?>) -> Unit): Any = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
        when (method.name) {
            "invoke" -> { action(args.orEmpty()); unit }
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.firstOrNull()
            "toString" -> "PureQuarkSubtitleCallback"
            else -> error("unsupported_callback_method")
        }
    }
    fun show(panel: Any, shell: View) {
        val value = callback.get(panel) ?: error("level2_callback_missing")
        callback.type.getMethod("invoke", Any::class.java).invoke(value, shell)
    }
    fun style(shell: Any, original: Any) {
        val style = panelBase.declaredMethods.single {
            it.returnType == Void.TYPE && it.parameterTypes.toList() == listOf(showFrom.returnType, Integer.TYPE)
        }
        style.invoke(shell, showFrom.invoke(original), theme.invoke(original))
    }
    fun dismissListener(shell: Any, action: () -> Unit) {
        val method = panelBase.getMethod("setOnDismissListener", dismissCallback.type)
        method.invoke(shell, function(method.parameterTypes[0]) { action() })
    }
    fun dismiss(shell: Any) { close.invoke(shell) }
    fun closeCallback(shell: Any): () -> Unit {
        val value = dismissCallback.get(shell) ?: error("dismiss_callback_missing")
        return { dismissCallback.type.getMethod("invoke").invoke(value) }
    }
    private fun makeRow(view: ViewGroup, track: Any): android.widget.TextView {
        val list = bind(view, listOf(track), null)
        val create = adapterType.declaredMethods.single { it.name == "onCreateViewHolder" && !it.isBridge }
        val holder = create.invoke(list, view, 0) ?: error("holder_missing")
        val bind = adapterType.declaredMethods.single { it.name == "onBindViewHolder" && !it.isBridge }
        bind.invoke(list, holder, 0)
        val item = holder.javaClass.getField("itemView").get(holder) as android.widget.TextView
        return item
    }
    @SuppressLint("DiscouragedApi")
    fun view(root: View, name: String): View = root.findViewById(root.resources.getIdentifier(name, "id", root.context.packageName))
        ?: error("host_view_missing_$name")
    private fun Field.accessible() = apply { isAccessible = true }
}
