package com.purequark.app.feature.browser

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.View
import com.purequark.app.feature.browser.internal.BrowserInternalTabs
import com.purequark.app.feature.browser.internal.BrowserInternalTargets
import com.purequark.app.feature.browser.internal.BrowserInternalRoute
import com.purequark.app.compat.DexLocator
import com.purequark.app.feature.browser.host.BrowserHostHook
import com.purequark.app.feature.browser.host.BrowserHostLocator
import com.purequark.app.feature.browser.host.BrowserHostTargets
import com.purequark.app.feature.browser.host.BrowserViewportBinding
import com.purequark.app.feature.browser.host.BrowserWindowRegistry
import com.purequark.app.feature.browser.toolbar.BrowserTopBar
import com.purequark.app.feature.browser.runtime.BrowserTabLifecycleHook
import com.purequark.app.feature.browser.store.BrowserStoreHost
import com.purequark.app.feature.browser.store.BrowserStoreNetworkTargets
import com.purequark.app.feature.extension.store.ExtensionStoreService
import com.purequark.app.feature.extension.runtime.session.ExtensionProcessSessions
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.importer.ExtensionImportCoordinator
import com.purequark.app.feature.extension.permission.ExtensionAccessPolicy
import com.purequark.app.hook.ModuleMain
import com.purequark.app.ui.extension.ExtensionUiRouter
import java.lang.ref.WeakReference

internal class BrowserFeature(private val module:ModuleMain,private val context:Context,private val loader:ClassLoader){
    private val registry=BrowserWindowRegistry<Binding>()
    private val queued=java.util.WeakHashMap<View,Boolean>()
    private val known=java.util.WeakHashMap<View,Boolean>()
    private var hooks:BrowserHostHook?=null
    private var repository:ExtensionRepository?=null
    private var importer:ExtensionImportCoordinator?=null
    private var tabs:BrowserInternalTabs?=null
    private var tabLifecycle:BrowserTabLifecycleHook?=null
    private var storeHost:BrowserStoreHost?=null
    private var storeService:ExtensionStoreService?=null
    private var extensionTabs:com.purequark.app.feature.browser.runtime.BrowserExtensionTabs?=null
    private var managerDocument:String?=null
    private var installed=false
    private var failedReported=false

    fun install(){
        if(installed)return
        if(hooks==null){
            BrowserHostLocator.bootstrap(loader)?.let { early->
                hooks=BrowserHostHook(module).also { hook->
                    hook.install(early,{window->known[window]=true;schedule(window,early)},::destroy)
                }
            }
        }
        val targets=BrowserHostLocator.resolve(DexLocator.get(context,loader,module),loader)
        val internalTargets=if(tabs==null || tabLifecycle==null) BrowserInternalTargets.resolve(DexLocator.get(context,loader,module),loader) else null
        if(tabLifecycle==null) {
            val repo=repository()
            ExtensionProcessSessions.bind(context,repo,module)
            val service=storeService ?: ExtensionStoreService(module,repo) { id ->
                id?.let { tabLifecycle?.window(it) }?.let { activity(it.context) }
            }.also { storeService=it;repo.storeService=it }
            val networkTargets=runCatching {
                BrowserStoreNetworkTargets.resolve(DexLocator.get(context,loader,module),loader)
            }.onFailure { module.record(Log.WARN,ModuleMain.TAG,"EXTENSION_STORE_NETWORK_UNAVAILABLE",it) }.getOrNull()
            val store=storeHost ?: BrowserStoreHost(module,checkNotNull(internalTargets),service,{ window ->
                tabLifecycle?.let { lifecycle ->
                    lifecycle.tab(window) ?: run { lifecycle.observe(window);lifecycle.tab(window) }
                }
            }, { name -> asset("extension_store/$name") }, networkTargets).also { host ->
                try { host.install();storeHost=host }
                catch(error:Exception){
                    module.record(Log.WARN,ModuleMain.TAG,"EXTENSION_STORE_INSTALL_FAILED",error)
                }
            }.takeIf { storeHost===it }
            tabLifecycle=BrowserTabLifecycleHook(module,checkNotNull(internalTargets),ExtensionProcessSessions.tabs,store) { window -> tabs?.route(window)?.url }.also { it.install() }
        }
        val current=hooks
        if(current==null)hooks=BrowserHostHook(module).also { hook->
            hook.install(targets,{window->known[window]=true;schedule(window,targets)},::destroy)
        }else current.transition(targets){window->known[window]=true;schedule(window,targets)}
        known.keys.toList().forEach { schedule(it,targets) }
        if(tabs==null) {
            val repo=repository()
            tabs=BrowserInternalTabs(module,checkNotNull(internalTargets),repo,checkNotNull(importer)) { document() }.also { it.install() }
        }
        val cookieStore=runCatching { com.purequark.app.feature.browser.runtime.BrowserCookieStore(loader) }
            .onFailure { module.record(Log.WARN,ModuleMain.TAG,"EXTENSION_COOKIE_STORE_UNAVAILABLE",it) }.getOrNull()
        extensionTabs=com.purequark.app.feature.browser.runtime.BrowserExtensionTabs(checkNotNull(tabLifecycle),checkNotNull(tabs),ExtensionProcessSessions.tabs,cookieStore)
        ExtensionProcessSessions.browser=WeakReference(extensionTabs)
        installed=true
    }

    private fun schedule(window:View,targets:BrowserHostTargets){
        if(queued.put(window,true)!=null)return
        val reference=WeakReference(window)
        window.post {
            val view=reference.get() ?: return@post
            queued.remove(view)
            try { update(view,targets) }catch(error:Exception){
                registry.remove(view)?.close()
                if(!failedReported){
                    failedReported=true
                    module.record(Log.WARN,ModuleMain.TAG,"BROWSER_TOOLBAR_BIND_FAILED",error)
                }
            }
        }
    }

    private fun update(window:View,targets:BrowserHostTargets){
        tabLifecycle?.observe(window)
        val existing=registry.get(window)
        if(!targets.active(window)){
            existing?.hide()
            return
        }
        val url=targets.url(window)
        // Internal management pages use the same toolbar and real host tab.
        if(ExtensionAccessPolicy.origin(url)==null && BrowserInternalRoute.parse(url)==null){existing?.hide();return}
        val binding=existing ?: create(window,targets).also {
            registry.put(window,it)
            module.record(Log.INFO,ModuleMain.TAG,"BROWSER_TOOLBAR_BOUND revision=1 viewport=remaining_height")
        }
        binding.show(url)
        binding.render(repository().state)
    }

    private fun create(window:View,targets:BrowserHostTargets):Binding {
        val activity=activity(window.context) ?: error("Browser Activity is unavailable")
        val repo=repository()
        val reference=WeakReference(window)
        val router=ExtensionUiRouter(activity,module,repo,{id->
            val owner=reference.get() ?: error("网页已关闭")
            checkNotNull(tabs) { "内部标签路由尚未就绪，请稍后重试" }.open(owner,BrowserInternalRoute(id))
        }, { reference.get()?.let(targets::url).orEmpty() }, {
            reference.get()?.let { tabLifecycle?.tab(it) }
        })
        val bar=BrowserTopBar(activity,router::openPanel,router::openMenu,router::openAction) { view,record ->
            val action=ExtensionProcessSessions.action(record.id,reference.get()?.let { tabLifecycle?.tab(it) })
            view.isEnabled=action?.optBoolean("enabled",true)!=false && action?.optBoolean("available",true)!=false
            view.contentDescription=action?.optString("title")?.takeIf { it.isNotBlank() } ?: record.name
            val icon=action?.optString("icon")?.takeIf { it.isNotBlank()&&it!="null" }
            val data=action?.optString("iconData")?.takeIf { it.isNotBlank()&&it!="null" }
            com.purequark.app.ui.extension.ExtensionIconLoader.bind(view,if(data!=null)record.copy(iconData=data) else record,icon,repo.packages,action)
        }
        val viewport=BrowserViewportBinding.attach(checkNotNull(targets.root(window)),checkNotNull(targets.page(window)),bar)
        val binding=Binding(window,bar,viewport,router)
        val weakBar=WeakReference(bar)
        val weakRouter=WeakReference(router)
        binding.subscription=repo.observe { state -> weakBar.get()?.render(state);weakRouter.get()?.stateChanged() }
        binding.actionSubscription=ExtensionProcessSessions.observeActions { weakBar.get()?.render(repo.state) }
        window.addOnAttachStateChangeListener(binding)
        return binding
    }

    private fun repository():ExtensionRepository {
        val repo=repository ?: ExtensionRepository(context){event,error->
            module.record(Log.WARN,ModuleMain.TAG,event,error)
        }.also { repository=it }
        if(importer==null)importer=ExtensionImportCoordinator(module,repo)
        return repo
    }

    private fun document():String {
        managerDocument?.let { return it }
        fun read(name:String)=asset("extension_manager/$name")
        return read("index.html").replace("/*MODULE_CSS*/",read("mobile.css"))
            .replace("/*MODULE_JS*/",read("app.js")).also { managerDocument=it }
    }

    private fun asset(path:String):String {
        val info=android.content.pm.ApplicationInfo(module.moduleApplicationInfo).apply {
            publicSourceDir=sourceDir;splitPublicSourceDirs=splitSourceDirs
        }
        return context.packageManager.getResourcesForApplication(info).assets.open(path).bufferedReader().use { it.readText() }
    }

    private fun destroy(window:View){tabLifecycle?.destroy(window);known.remove(window);queued.remove(window);registry.remove(window)?.close()}

    private fun activity(context:Context):Activity?{
        var value=context
        repeat(16){
            if(value is Activity)return value
            val next=(value as? ContextWrapper)?.baseContext ?: return null
            if(next===value)return null
            value=next
        }
        return null
    }

    private class Binding(window:View,private val bar:BrowserTopBar,private val viewport:BrowserViewportBinding,
                          private val router:ExtensionUiRouter):AutoCloseable,View.OnAttachStateChangeListener {
        private val window=WeakReference(window)
        var subscription:AutoCloseable?=null
        var actionSubscription:AutoCloseable?=null
        fun render(state:com.purequark.app.feature.extension.model.ExtensionUiState){bar.render(state)}
        private var url=""
        fun show(value:String){
            if(url!=value){url=value;router.navigationChanged()}
            bar.refreshTheme()
            viewport.show(true)
        }
        fun hide(){viewport.show(false);router.close()}
        override fun onViewAttachedToWindow(view:View)=Unit
        override fun onViewDetachedFromWindow(view:View){hide();router.close()}
        override fun close(){
            window.get()?.removeOnAttachStateChangeListener(this)
            subscription?.close();subscription=null
            actionSubscription?.close();actionSubscription=null
            router.close();viewport.close()
            bar.setOnClickListener(null)
        }
    }
}
