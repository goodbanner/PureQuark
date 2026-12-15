package com.purequark.app.feature.extension.packageio

import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.resource.ExtensionResourcePath
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

/** One validated import. Reading metadata alone never claims the payload is installed. */
internal class ExtensionArchive(val record: ExtensionRecord, private val bytes: ByteArray) {
    fun unpack(directory: File) {
        val seen = HashSet<String>()
        var total = 0L
        var count = 0
        val start = zipOffset(bytes)
        ZipInputStream(ByteArrayInputStream(bytes, start, bytes.size - start)).use { zip ->
            while (true) {
                val item = zip.nextEntry ?: break
                check(++count <= 10000) { "扩展包包含过多文件" }
                val name = ExtensionResourcePath.entry(item.name.removeSuffix("/")) ?: error("扩展包路径无效")
                check(seen.add(name)) { "扩展包包含重复路径" }
                val target = File(directory, name)
                check(target.canonicalPath.startsWith(directory.canonicalPath + File.separator)) { "扩展包路径越界" }
                if (item.isDirectory) check(target.isDirectory || target.mkdirs()) { "无法创建扩展目录" }
                else {
                    check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "无法创建扩展目录" }
                    target.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var fileBytes = 0L
                        while (true) {
                            val size = zip.read(buffer)
                            if (size < 0) break
                            total += size; fileBytes += size
                            check(total <= 128L * 1024 * 1024 && fileBytes <= 32L * 1024 * 1024) { "扩展包解压后过大" }
                            output.write(buffer, 0, size)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        check(File(directory, "manifest.json").isFile) { "扩展包缺少 manifest.json" }
    }

    companion object {
        fun zipOffset(bytes: ByteArray): Int {
            if (bytes.size < 4 || !bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(67, 114, 50, 52))) return 0
            check(bytes.size >= 12) { "CRX 文件头不完整" }
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val offset = when (header.getInt(4)) {
                2 -> {
                    check(bytes.size >= 16) { "CRX 文件头不完整" }
                    16L + (header.getInt(8).toLong() and 0xffffffffL) + (header.getInt(12).toLong() and 0xffffffffL)
                }
                3 -> 12L + (header.getInt(8).toLong() and 0xffffffffL)
                else -> error("不支持的 CRX 格式")
            }
            check(offset in 1 until bytes.size.toLong()) { "CRX 文件头无效" }
            return offset.toInt()
        }
    }
}
