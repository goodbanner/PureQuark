package com.purequark.app.ui.extension

import android.app.Activity
import android.content.Intent
import androidx.core.net.toUri
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.permission.ExtensionAccessPolicy
import com.purequark.app.feature.extension.runtime.ExtensionRuntime
import com.purequark.app.hook.ModuleMain
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

internal class ExtensionUiRouter(private val activity:Activity,private val module:ModuleMain,
                                 private val repository:ExtensionRepository,private val openTab:(String?)->Unit,
                                 private val url:()->String, private val tab:()->Int?) : AutoCloseable {
    private var actionPopup: ExtensionActionPopup? = null
    private var actionId: String? = null
    private var actionRequest = 0L
    private var actionGeneration: String? = null
    private var panelAnchor = java.lang.ref.WeakReference<View>(null)
    private var popup:PopupWindow?=null
    private var child:PopupWindow?=null
    private var body:FrameLayout?=null
    private var subscription:AutoCloseable?=null
    private var selected:String?=null
    private var origin:String?=null

    fun openPanel(anchor:View) {
        closeAction()
        if(popup?.isShowing==true){dismissPopup();return}
        dismissPopup()
        origin=ExtensionAccessPolicy.origin(url());selected=null
        panelAnchor=java.lang.ref.WeakReference(anchor)
        body=FrameLayout(activity)
        val scroll=ScrollView(activity).apply { isFillViewport=false;addView(body,FrameLayout.LayoutParams(-1,-2)) }
        val window=createPopup(scroll,anchor,480)
        popup=window
        window.contentView.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_->resizePanel() }
        window.setOnDismissListener {
            if(popup!==window)return@setOnDismissListener
            child?.dismiss();child=null;subscription?.close();subscription=null
            popup=null;body=null
        }
        subscription=repository.observe { render() }
        window.show()
    }

    fun openMenu(anchor:View) {
        closeAction()
        dismissPopup()
        val content=Theme.column(activity).apply {
            addView(ExtensionViews.action(activity,"扩展程序",ExtensionIconDrawable.Kind.EXTENSION){
                dismissPopup();openPanel(anchor)
            })
        }
        val window=createPopup(content,anchor,260)
        popup=window
        window.setOnDismissListener { if(popup===window)popup=null }
        window.show()
    }

    private fun render() {
        val container=body ?: return
        container.removeAllViews()
        val record=repository.state.extensions.firstOrNull { it.id==selected }
        val content=if(record!=null) ExtensionSitePermissionsPanel.create(activity,record,origin,repository,
            back={selected=null;render()},manage={openManager(record.id)})
        else ExtensionPanel.create(activity,repository.state,origin,repository,
            close=::dismissPopup,permissions={selected=it;render()},more=::more,manage=::openManager,
            explore=::explore,unavailable=::unavailable,activate=::openAction)
        container.addView(content)
        resizePanel()
    }

    private fun more(anchor:View,id:String) {
        val record=repository.state.extensions.firstOrNull { it.id==id } ?: return
        child?.dismiss()
        val content=ExtensionContextMenu.create(activity,record,repository,
            close={child?.dismiss();child=null},permissions={selected=id;render()},
            details={openManager(id)},remove={confirmRemove(activity,repository,id)},unavailable=::unavailable)
        val scroll=ExtensionMenuScrollView(activity).apply {
            addView(content,FrameLayout.LayoutParams(-1,-2))
        }
        child=ExtensionPopupSurface(activity,scroll,anchor,176,ExtensionPopupSurface.Kind.CONTEXT).also { it.show() }
    }

    fun openManager(id:String?) {
        dismissPopup()
        try {
            openTab(id)
        }catch(error:Exception){
            module.record(android.util.Log.WARN,ModuleMain.TAG,"EXTENSION_MANAGER_OPEN_FAILED",error)
            android.widget.Toast.makeText(activity,"扩展管理页面打开失败，请导出模块日志",android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun openAction(source: View, id: String) {
        val anchor=if(popup?.isShowing==true)panelAnchor.get() ?: source else source
        if (actionId == id) { closeAction(); return }
        closeAction(); dismissPopup()
        val record = repository.state.extensions.firstOrNull { it.id == id && it.enabled } ?: return
        val target = tab() ?: run { unavailable(); return }
        val request=++actionRequest
        com.purequark.app.feature.extension.runtime.session.ExtensionProcessSessions.acquire(activity,module,record,repository) { result ->
            if (request!=actionRequest || !anchor.isAttachedToWindow || tab()!=target ||
                repository.state.extensions.none { it.id==id&&it.enabled }) return@acquire
            result.onSuccess {
                try {
                    val page = com.purequark.app.feature.extension.runtime.session.ExtensionProcessSessions.activate(id,target)
                    if (page != null) {
                        actionId = id
                        actionGeneration=record.packageGeneration
                        val content = ExtensionActionPopup(activity,anchor,id,page, { error ->
                            module.record(android.util.Log.WARN,ModuleMain.TAG,"EXTENSION_ACTION_VIEW_FAILED",error)
                        }, { if(actionRequest==request){actionId=null;actionGeneration=null;actionPopup=null} })
                        actionPopup=content;content.show()
                    }
                } catch (error: Exception) {
                    closeAction(); module.record(android.util.Log.WARN,ModuleMain.TAG,"EXTENSION_ACTION_OPEN_FAILED",error)
                    android.widget.Toast.makeText(activity,error.message ?: "扩展面板打开失败",android.widget.Toast.LENGTH_LONG).show()
                }
            }.onFailure { android.widget.Toast.makeText(activity,it.message ?: "扩展后台未就绪",android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    fun stateChanged() {
        if (repository.state.extensions.none { it.id == actionId && it.enabled && it.packageGeneration==actionGeneration && ExtensionRuntime.canEnable(repository.state,it) }) closeAction()
    }
    private fun closeAction() {
        actionRequest++;actionId=null;actionGeneration=null;val shown=actionPopup;actionPopup=null
        try { shown?.close() } catch(error:Exception) { module.record(android.util.Log.WARN,ModuleMain.TAG,"EXTENSION_ACTION_CLOSE_FAILED",error) }
    }
    fun navigationChanged(){dismissPopup();closeAction()}
    fun unavailable(){android.widget.Toast.makeText(activity,ExtensionRuntime.UNAVAILABLE_REASON,android.widget.Toast.LENGTH_LONG).show()}
    private fun explore(){
        dismissPopup()
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW,"https://chromewebstore.google.com/category/extensions".toUri())
                .setPackage(activity.packageName))
        }.onFailure { android.widget.Toast.makeText(activity,"无法打开扩展商店",android.widget.Toast.LENGTH_LONG).show() }
    }

    private fun createPopup(content:View,anchor:View,maxDp:Int):ExtensionPopupSurface {
        val kind=if(maxDp==480)ExtensionPopupSurface.Kind.PANEL else ExtensionPopupSurface.Kind.OVERFLOW
        return ExtensionPopupSurface(activity,content,anchor,maxDp,kind)
    }
    private fun resizePanel(){ (popup as? ExtensionPopupSurface)?.updateSize() }
    private fun dismissPopup(){
        child?.dismiss();child=null
        subscription?.close();subscription=null
        popup?.dismiss();popup=null;body=null
    }
    override fun close(){
        closeAction()
        (child as? ExtensionPopupSurface)?.dismissImmediately()
        (popup as? ExtensionPopupSurface)?.dismissImmediately()
        dismissPopup()
    }

    companion object {
        fun confirmRemove(activity:Activity,repository:ExtensionRepository,id:String){
            val record=repository.state.extensions.firstOrNull { it.id==id } ?: return
            ExtensionRemoveDialog.show(activity,record) { approved, report ->
                if (approved) repository.remove(id) { result ->
                    if (result.isSuccess && report && !activity.isFinishing && !activity.isDestroyed) ExtensionRemoveDialog.report(activity,record)
                }
            }
        }
    }
}
