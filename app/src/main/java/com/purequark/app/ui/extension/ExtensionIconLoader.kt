package com.purequark.app.ui.extension

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.purequark.app.feature.extension.model.ExtensionRecord
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import androidx.core.graphics.drawable.toDrawable

internal object ExtensionIconLoader {
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task,"PureQuark-ExtensionIcons").apply { isDaemon=true } }
    private val main=Handler(Looper.getMainLooper())
    private val cache=object:LruCache<String,Bitmap>(1024*1024) {
        override fun sizeOf(key:String,value:Bitmap):Int=value.byteCount
    }
    fun bind(view:ImageView,record:ExtensionRecord,path:String?=null,
        packages:com.purequark.app.feature.extension.packageio.ExtensionPackageStore?=null,
        action:org.json.JSONObject?=null) {
        val encoded=record.iconData
        if(encoded==null&&path.isNullOrBlank())return
        val key=record.id + ":" + record.packageGeneration + ":" + (path ?: encoded?.hashCode())
        val target=WeakReference(view)
        view.tag=key; view.scaleType=ImageView.ScaleType.FIT_CENTER
        worker.execute {
            val bitmap=cache.get(key) ?: runCatching {
                val bytes=if(!path.isNullOrBlank()&&packages!=null&&record.packageGeneration!=null)
                    packages.resource(record.id,record.packageGeneration,path)?.takeIf { it.length()<=512*1024 }?.readBytes()
                        ?: encoded?.let { java.util.Base64.getDecoder().decode(it) }
                else encoded?.let { java.util.Base64.getDecoder().decode(it) }
                if(bytes==null)return@runCatching null
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply { inScaled=false })
                    ?.apply { density=Bitmap.DENSITY_NONE }
            }.getOrNull()?.also { cache.put(key,it) }
            main.post { target.get()?.takeIf { it.tag==key }?.let {
                if(bitmap!=null) {
                    val icon=bitmap.toDrawable(it.resources)
                    it.setImageDrawable(if(action!=null)ExtensionActionIcon(icon,action) else icon)
                }
            } }
        }
    }
}

