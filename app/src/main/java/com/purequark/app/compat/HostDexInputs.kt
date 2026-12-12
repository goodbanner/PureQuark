package com.purequark.app.compat

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Metadata-only startup plan; nested APK extraction and verification run on the scan worker. */
internal class HostDexInputs private constructor(private val sources: List<Source>, private val problem: Throwable?) {
    private data class Source(val path: String, val entry: String?, val stamp: String, val dexCount: Int)
    val identity: String = sources.joinToString("\n") { it.stamp } +
        (problem?.let { "\ninput_error:${it.javaClass.simpleName}" } ?: "")

    fun materialize(cache: File, report: (String) -> Unit): List<String> {
        problem?.let { throw DexEnvironmentException("dex_inputs", it) }
        try {
            return sources.mapNotNull { source ->
                if (inspectPath(source.path).stamp != source.stamp) throw IOException("Host DEX input changed after fingerprinting")
                val file = if (source.entry == null) File(source.path) else ZipFile(source.path).use { zip ->
                    val entry = zip.getEntry(source.entry) ?: throw IOException("Nested original APK disappeared")
                    ModuleArtifactCache.extract(zip, entry, File(cache, "dex"),
                        "origin-${entry.crc}-${entry.size}.apk", 512L * 1024 * 1024)
                }
                ZipFile(file).use { zip ->
                    val dex = zip.entries().asSequence().filter { dexName.matches(it.name) }.toList()
                    if (source.entry != null && dex.isEmpty()) throw IOException("Nested original APK contains no DEX")
                    report("DEX_INPUT source=${if (source.entry == null) "host_apk" else "npatch_origin"} path=${file.absolutePath} dexCount=${dex.size} dexBytes=${dex.sumOf { it.size }}")
                    file.absolutePath.takeIf { dex.isNotEmpty() }
                }
            }.distinct().also { if (it.isEmpty()) throw IOException("No host DEX inputs") }
        } catch (error: Throwable) {
            if (error is DexEnvironmentException) throw error
            throw DexEnvironmentException("dex_inputs", error)
        }
    }

    companion object {
        private val dexName = Regex("classes[0-9]*\\.dex")
        private const val ORIGIN = "assets/npatch/origin.apk"

        fun inspect(context: Context): HostDexInputs {
            val info = context.applicationInfo
            // NPatch may expose a genuine code path here while spoofing ApplicationInfo.sourceDir.
            return inspect(listOfNotNull(context.packageCodePath, info.sourceDir), info.splitSourceDirs.orEmpty().toList())
        }

        internal fun inspect(candidates: List<String>, splits: List<String>): HostDexInputs {
            val sources = mutableListOf<Source>()
            var problem: Throwable? = null
            for (path in candidates.distinct()) {
                try {
                    val source = inspectPath(path)
                    if (source.entry != null || source.dexCount > 0) { sources += source; problem = null; break }
                } catch (error: Exception) { problem = error }
            }
            if (sources.isEmpty()) problem = problem ?: IOException("Host APK has no DEX or original payload")
            for (path in splits.distinct().filter { split -> sources.none { it.path == split } }) {
                try { sources += inspectPath(path) } catch (error: Exception) { problem = error }
            }
            return HostDexInputs(sources, problem)
        }

        private fun inspectPath(path: String): Source {
            val file = File(path)
            return ZipFile(file).use { zip ->
                val stamp = "$path:${file.length()}:${file.lastModified()}"
                val original = zip.getEntry(ORIGIN)
                if (original != null) {
                    if (original.size <= 0 || original.crc < 0) throw IOException("Invalid original APK metadata")
                    Source(path, ORIGIN, "$stamp|origin:${original.size}:${original.crc}", 0)
                } else {
                    val entries = zip.entries().asSequence().filter { dexName.matches(it.name) }.sortedBy { it.name }.toList()
                    val dex = entries.joinToString("") { "|dex:${it.name}:${it.crc}:${it.size}" }
                    Source(path, null, stamp + dex, entries.size)
                }
            }
        }
    }
}
