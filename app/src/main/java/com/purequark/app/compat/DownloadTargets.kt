package com.purequark.app.compat

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Semantic strings, signatures and call relationships; no version or obfuscated method names. */
internal object DownloadTargets {
    const val RECORD = "com.uc.framework.fileupdown.download.FileDownloadRecord"
    const val CALLBACK = "com.uc.base.jssdk.IJsSDKCallback"
    private const val RESPONSE = "com.uc.base.net.unet.HttpResponse"
    class Targets(val dispatch: Method, val createRecord: Method, val initialize: Method, val decode: Method)

    fun dispatch(dex: DexLocator): Method = locate(dex, "dispatch", "boolean",
        listOf("java.lang.String", "org.json.JSONObject", CALLBACK),
        "clouddrive.createDownload", "clouddrive.getDownloadConfig")

    fun link(dex: DexLocator): Method = locate(dex, "link", "void", listOf(RECORD),
        "dl_url_empty", "download_url is empty")

    fun decode(dex: DexLocator, link: Method): Method = dex.resolve("download.decode", {
        Modifier.isStatic(it.modifiers) && it.returnType == String::class.java &&
                it.parameterTypes.map { type -> type.name } == listOf(RESPONSE)
    }) { bridges ->
        with(dex) {
            bridges.mapNotNull { it.getMethodData(link) }.flatMap { it.invokes }.filter {
                it.returnTypeName == "java.lang.String" && it.paramTypeNames == listOf(RESPONSE)
            }.mapNotNull { it.reflect() }
        }
    }

    fun resolve(dex: DexLocator): Targets = dex.batch {
        val dispatch = dispatch(dex)
        val link = link(dex)
        val create = dex.resolve("download.record", {
            !Modifier.isStatic(it.modifiers) && it.declaringClass == dispatch.declaringClass &&
                    it.returnType.name == RECORD && it.parameterTypes.map { type -> type.name } ==
                    listOf("org.json.JSONObject", "java.lang.String", "java.lang.String")
        }) { dispatch.declaringClass.declaredMethods.toList() }
        val initialize = locate(dex, "initialize", "void", listOf(RECORD),
            "updateDownloadInfo", "updateDownloadInfo_hotDownload")
        check(initialize.declaringClass == link.declaringClass)
        // Record initialization must reach the observed link-fetching method.
        dex.verifyCall(initialize, link)
        Targets(dispatch, create, initialize, decode(dex, link))
    }

    private fun locate(dex: DexLocator, key: String, result: String, params: List<String>,
                       vararg anchors: String): Method =
        dex.resolve("download.$key", { method ->
            !Modifier.isStatic(method.modifiers) && method.returnType.name == result &&
                    method.parameterTypes.map { it.name } == params
        }) { bridges ->
            with(dex) {
                strings(bridges, *anchors).filter { it.usingStrings.containsAll(anchors.toList()) }
                    .mapNotNull { it.reflect() }
            }
        }
}
