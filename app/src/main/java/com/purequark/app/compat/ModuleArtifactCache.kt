package com.purequark.app.compat

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Only materialize explicitly selected entries from the framework-owned APK. */
internal object ModuleArtifactCache {
    fun extract(zip: ZipFile, entry: ZipEntry, directory: File, name: String, maximum: Long): File {
        require(name.matches(Regex("[A-Za-z0-9._-]+")))
        if (entry.size !in 1..maximum || entry.crc < 0) throw IOException("Invalid archive entry size or CRC")
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create private artifact cache")
        val target = File(directory, name)
        if (valid(target, entry)) return target
        val temporary = File.createTempFile("prepare-", ".tmp", directory)
        try {
            val crc = CRC32()
            var count = 0L
            zip.getInputStream(entry).use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        count += size
                        if (count > entry.size) throw IOException("Archive entry exceeds declared size")
                        output.write(buffer, 0, size)
                        crc.update(buffer, 0, size)
                    }
                    output.fd.sync()
                }
            }
            if (count != entry.size || crc.value != entry.crc) throw IOException("Archive entry CRC mismatch")
            if (!temporary.setReadOnly()) throw IOException("Cannot protect cached artifact")
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return target
        } finally {
            temporary.delete()
        }
    }

    private fun valid(file: File, entry: ZipEntry): Boolean {
        if (!file.isFile || file.length() != entry.size) return false
        return try {
            val crc = CRC32()
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    crc.update(buffer, 0, count)
                }
            }
            crc.value == entry.crc
        } catch (_: IOException) { false }
    }
}
