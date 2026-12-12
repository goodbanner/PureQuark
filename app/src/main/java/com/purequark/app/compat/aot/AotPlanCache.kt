package com.purequark.app.compat.aot

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream

/** Small plans survive code-cache cleanup; source hashes and instruction guards still decide validity. */
internal class AotPlanCache(
    private val directory: File,
    legacyDirectory: File,
    private val sourceSha: String,
    private val allowed: Set<String>,
    private val report: (String) -> Unit,
) {
    private val name = "purequark-${AotPlan.REVISION}-${sourceSha.take(24)}.plan"
    private val current = AtomicFile(File(directory, name))
    private val legacy = AtomicFile(File(legacyDirectory, name))

    fun read(original: ByteArray): AotPlan? {
        for ((location, file) in listOf("private" to current, "legacy" to legacy)) {
            try {
                val bytes = file.openRead().use { input ->
                    check(input.channel.size() in 1..512 * 1024) { "Invalid plan size" }
                    input.readBytes()
                }
                val plan = AotPlan.decode(bytes, sourceSha, allowed)
                if (!plan.groups.all { it.valid(original) }) {
                    report("AOT_PLAN_CACHE state=miss location=$location reason=guards")
                    continue
                }
                report("AOT_PLAN_CACHE state=hit location=$location bytes=${bytes.size}")
                if (location == "legacy") write(plan)
                return plan
            } catch (_: FileNotFoundException) {
                report("AOT_PLAN_CACHE state=miss location=$location reason=missing")
            } catch (error: Exception) {
                report("AOT_PLAN_CACHE state=miss location=$location reason=rejected type=${error.javaClass.simpleName}")
            }
        }
        return null
    }

    fun write(plan: AotPlan) {
        var stream: FileOutputStream? = null
        try {
            val bytes = plan.encode(sourceSha)
            check(bytes.size <= 512 * 1024)
            check(directory.isDirectory || directory.mkdirs())
            stream = current.startWrite()
            stream.write(bytes)
            current.finishWrite(stream)
            stream = null
            check(current.openRead().use { it.readBytes() }.contentEquals(bytes)) { "Plan write verification failed" }
            report("AOT_PLAN_CACHE state=written bytes=${bytes.size}")
        } catch (error: Exception) {
            if (stream != null) {
                try { current.failWrite(stream) } catch (_: Exception) { /* Keep the original failure. */ }
            }
            report("AOT_PLAN_CACHE state=write_failed type=${error.javaClass.simpleName}")
        }
    }
}
