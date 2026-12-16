package com.purequark.app.feature.extension.packageio

import com.purequark.app.feature.extension.resource.ExtensionResourcePath
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Immutable generations; the catalogue commits the generation only after extraction succeeds. */
internal class ExtensionPackageStore(private val directory: File) {
    fun prepare(archive: ExtensionArchive): String {
        val generation = UUID.randomUUID().toString()
        val target = root(archive.record.id, generation)
        check(target.mkdirs()) { "无法创建扩展包目录" }
        try { archive.unpack(target) }
        catch (error: Throwable) { target.deleteRecursively(); throw error }
        return generation
    }

    fun root(id: String, generation: String): File {
        require(id.matches(Regex("[a-p]{32}")) && generation.matches(Regex("[a-f0-9-]{36}")))
        return File(directory, "$id/$generation")
    }

    fun resource(id: String, generation: String, name: String): File? {
        val path = ExtensionResourcePath.entry(name) ?: return null
        val base = root(id, generation).canonicalFile
        val target = File(base, path).canonicalFile
        return target.takeIf { it.path.startsWith(base.path + File.separator) && it.isFile }
    }

    fun manifest(id: String, generation: String): JSONObject = JSONObject(
        checkNotNull(resource(id, generation, "manifest.json")) { "扩展文件缺失，请重新导入原扩展包" }.readText())

    fun discard(id: String, generation: String) { root(id, generation).deleteRecursively() }

    /** Only at cold start: active sessions in this process may still serve the previous generation. */
    fun prune(records: List<com.purequark.app.feature.extension.model.ExtensionRecord>) {
        val keep = records.mapNotNull { record -> record.packageGeneration?.let { "${record.id}/$it" } }.toSet()
        directory.listFiles()?.filter { it.name.matches(Regex("[a-p]{32}")) && it.isDirectory }?.forEach { extension ->
            extension.listFiles()?.filter { it.name.matches(Regex("[a-f0-9-]{36}")) }?.forEach { generation ->
                if ("${extension.name}/${generation.name}" !in keep) generation.deleteRecursively()
            }
        }
    }
}
