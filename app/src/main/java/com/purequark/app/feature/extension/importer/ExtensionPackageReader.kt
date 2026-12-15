package com.purequark.app.feature.extension.importer

import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionMetadata
import com.purequark.app.feature.extension.metadata.ExtensionLocaleResolver
import com.purequark.app.feature.extension.packageio.ExtensionArchive
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Parses a local CRX/ZIP. Signature verification and runtime activation are separate operations. */
internal object ExtensionPackageReader {
    private const val MAX_PACKAGE = 32 * 1024 * 1024
    private const val MAX_EXPANDED = 128 * 1024 * 1024

    fun read(input: InputStream): ExtensionRecord = read(input, listOf(Locale.getDefault()))

    fun read(input: InputStream, locales: List<Locale>): ExtensionRecord = parse(limited(input, MAX_PACKAGE), locales)

    fun readPackage(input: InputStream, locales: List<Locale>): ExtensionArchive {
        val bytes = limited(input, MAX_PACKAGE)
        return ExtensionArchive(parse(bytes, locales), bytes)
    }

    private fun parse(bytes: ByteArray, locales: List<Locale>): ExtensionRecord {
        var start = 0
        var identity: ByteArray? = null
        if (bytes.size >= 12 && bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(67, 114, 50, 52))) {
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val version = buffer.getInt(4)
            start = when (version) {
                2 -> {
                    check(bytes.size >= 16) { "CRX 文件头不完整" }
                    val key = buffer.getInt(8).toLong() and 0xffffffffL
                    val signature = buffer.getInt(12).toLong() and 0xffffffffL
                    val offset = 16L + key + signature
                    check(offset <= bytes.size && key > 0) { "CRX 文件头无效" }
                    identity = MessageDigest.getInstance("SHA-256").digest(bytes.copyOfRange(16, 16 + key.toInt())).copyOf(16)
                    offset.toInt()
                }
                3 -> {
                    val header = buffer.getInt(8).toLong() and 0xffffffffL
                    check(header in 1..(bytes.size - 12).toLong()) { "CRX 文件头无效" }
                    identity = signedId(bytes.copyOfRange(12, 12 + header.toInt()))
                    12 + header.toInt()
                }
                else -> error("不支持的 CRX 格式")
            }
        }
        check(start < bytes.size - 4 && bytes[start] == 80.toByte() && bytes[start + 1] == 75.toByte()) { "请选择 CRX 或 ZIP 扩展包" }
        val entries = linkedMapOf<String, ByteArray>()
        var expanded = 0L
        var count = 0
        ZipInputStream(ByteArrayInputStream(bytes, start, bytes.size - start)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                check(++count <= 10000) { "扩展包包含过多文件" }
                val name = entry.name
                check(!name.startsWith("/") && '\\' !in name && ':' !in name &&
                        name.split('/').none { it == ".." }) { "扩展包路径无效" }
                if (!entry.isDirectory) {
                    val keep = name == "manifest.json" || name.startsWith("_locales/") && name.endsWith("/messages.json")
                    val output = if (keep) ByteArrayOutputStream() else null
                    val buffer = ByteArray(8192)
                    while (true) {
                        val size=zip.read(buffer)
                        if (size < 0) break
                        expanded += size
                        check(expanded <= MAX_EXPANDED) { "扩展包解压后过大" }
                        if (output != null) {
                            check(output.size() + size <= 2 * 1024 * 1024) { "扩展配置文件过大" }
                            output.write(buffer,0,size)
                        }
                    }
                    if (output != null) {
                        val data=output.toByteArray()
                        check(entries.put(name, data) == null) { "扩展配置文件重复" }
                    }
                }
                zip.closeEntry()
            }
        }
        val manifest = JSONObject(checkNotNull(entries["manifest.json"]) { "未找到根目录 manifest.json" }.toString(Charsets.UTF_8))
        check(manifest.optInt("manifest_version") in 2..3) { "仅支持 Manifest V2/V3 的信息导入" }
        val rawName = manifest.getString("name")
        val rawDescription = manifest.optString("description")
        val keys = ExtensionLocaleResolver.keys(rawName, rawDescription)
        val catalogs = entries.entries.asSequence().filter { it.key.startsWith("_locales/") }.associate { entry ->
            val language = entry.key.removePrefix("_locales/").removeSuffix("/messages.json")
            val messages = JSONObject(entry.value.toString(Charsets.UTF_8))
            language to messages.keys().asSequence().filter { it.lowercase(Locale.ROOT) in keys }
                .associateWith { messages.optJSONObject(it)?.optString("message").orEmpty() }
        }
        val background = manifest.optJSONObject("background")
        val backgrounds = background?.optString("service_worker")?.takeIf { it.isNotBlank() }
            ?.let { listOf("Service Worker") }
            ?: if (background != null && (background.has("page") || background.has("scripts"))) listOf("后台页") else emptyList()
        val metadata = ExtensionMetadata(rawName, rawDescription, manifest.optString("default_locale"),
            catalogs, backgrounds, manifest.optString("incognito") != "not_allowed",
            manifest.optString("homepage_url").takeIf { it.startsWith("https://") || it.startsWith("http://") })
        if (identity == null) {
            val key = manifest.optString("key")
            identity = if (key.isNotEmpty()) MessageDigest.getInstance("SHA-256")
                .digest(java.util.Base64.getMimeDecoder().decode(key)).copyOf(16)
            else MessageDigest.getInstance("SHA-256").digest(bytes).copyOf(16)
        }
        val id = identity.joinToString("") { byte ->
            val value = byte.toInt() and 255
            "${('a'.code + (value shr 4)).toChar()}${('a'.code + (value and 15)).toChar()}"
        }
        val permissions = strings(manifest.optJSONArray("permissions"))
        val scripts = manifest.optJSONArray("content_scripts")
        val scriptHosts = if (scripts == null) emptyList() else (0 until scripts.length())
            .flatMap { strings(scripts.getJSONObject(it).optJSONArray("matches")) }
        val action = manifest.optJSONObject("action") ?: manifest.optJSONObject("browser_action") ?: manifest.optJSONObject("page_action")
        return ExtensionLocaleResolver.resolve(ExtensionRecord(id, rawName.take(300), manifest.getString("version").take(100),
            rawDescription.take(4000), expanded,
            permissions.filterNot { it.contains("://") || it == "<all_urls>" },
            (strings(manifest.optJSONArray("host_permissions")) + permissions.filter { it.contains("://") || it == "<all_urls>" } + scriptHosts)
                .filterNot { it.startsWith("chrome://") }.distinct(),
            action?.optString("default_popup")?.takeIf { it.isNotBlank() },
            (manifest.optJSONObject("options_ui")?.optString("page") ?: manifest.optString("options_page")).takeIf { it.isNotBlank() },
            readIcon(bytes,start,manifest.optJSONObject("icons")), metadata = metadata), locales)
    }

    private fun readIcon(bytes:ByteArray,start:Int,icons:JSONObject?):String? {
        val paths=icons?.keys()?.asSequence()?.mapNotNull { key->
            key.toIntOrNull()?.let { it to icons.optString(key) }
        }?.sortedBy { kotlin.math.abs(it.first-48) }?.map { it.second }?.toList().orEmpty()
        for(path in paths){
            if(!path.endsWith(".png",ignoreCase=true))continue
            val image=runCatching {
                ZipInputStream(ByteArrayInputStream(bytes,start,bytes.size-start)).use { zip->
                    while(true){
                        val entry=zip.nextEntry ?: break
                        if(entry.name==path)return@use limited(zip,256*1024)
                        zip.closeEntry()
                    }
                    null
                }
            }.getOrNull() ?: continue
            if(image.size<24 || !image.copyOfRange(0,8).contentEquals(byteArrayOf(-119,80,78,71,13,10,26,10)))continue
            val header=ByteBuffer.wrap(image).order(ByteOrder.BIG_ENDIAN)
            if(header.getInt(16) !in 1..512 || header.getInt(20) !in 1..512)continue
            return java.util.Base64.getEncoder().encodeToString(image)
        }
        return null
    }

    private fun signedId(header: ByteArray): ByteArray? {
        val signed = fields(header).firstOrNull { it.first == 10000 }?.second ?: return null
        return fields(signed).firstOrNull { it.first == 1 && it.second.size == 16 }?.second
    }

    private fun fields(bytes: ByteArray): List<Pair<Int, ByteArray>> {
        var offset = 0
        fun variable(): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                check(offset < bytes.size) { "CRX 元数据不完整" }
                val next = bytes[offset++].toInt() and 255
                value = value or ((next and 127).toLong() shl shift)
                if (next and 128 == 0) return value
            }
            error("CRX 元数据无效")
        }
        val result = mutableListOf<Pair<Int, ByteArray>>()
        while (offset < bytes.size) {
            val tag = variable()
            when ((tag and 7).toInt()) {
                0 -> variable()
                1 -> offset += 8
                2 -> {
                    val length = variable()
                    check(length in 0..(bytes.size - offset).toLong()) { "CRX 元数据无效" }
                    result += (tag shr 3).toInt() to bytes.copyOfRange(offset, offset + length.toInt())
                    offset += length.toInt()
                }
                5 -> offset += 4
                else -> error("CRX 元数据格式不支持")
            }
            check(offset <= bytes.size) { "CRX 元数据越界" }
        }
        return result
    }

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else (0 until array.length()).map { array.getString(it) }

    private fun limited(input: InputStream, maximum: Int): ByteArray {
        check(maximum >= 0) { "扩展包过大" }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            check(output.size().toLong() + size <= maximum) { "扩展包过大" }
            output.write(buffer, 0, size)
        }
        return output.toByteArray()
    }
}
