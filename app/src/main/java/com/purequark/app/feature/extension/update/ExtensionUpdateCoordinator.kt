package com.purequark.app.feature.extension.update

import android.os.Handler
import android.os.Looper
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.install.ExtensionVersion
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.store.ExtensionStoreProviderId
import com.purequark.app.feature.extension.store.ExtensionStoreProviders
import java.util.concurrent.Executors
import kotlin.random.Random

/** Store-managed packages only. A failed update never changes the committed generation or enable flag. */
internal class ExtensionUpdateCoordinator(private val repository: ExtensionRepository, private val report: (String, Throwable) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "PureQuark-ExtensionUpdate").apply { isDaemon = true } }
    private var busy = false
    private var closed = false

    fun checkAll(force: Boolean = false, complete: (String) -> Unit = {}) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed || busy) { complete("正在检查扩展更新"); return }
        if (repository.state.loading) { complete("扩展信息尚未就绪"); return }
        val now = System.currentTimeMillis()
        val candidates = repository.state.extensions.filter { record -> record.install?.let {
            it.provider != null && it.developerKeySha256 != null && (force || it.nextCheck <= now)
        } == true }
        if (candidates.isEmpty()) { complete(if (force) "没有由商店管理的扩展" else "无需检查更新"); return }
        busy = true
        var updated = 0; var failed = 0
        fun next(index: Int) {
            if (closed || index >= candidates.size) { busy = false; complete("更新检查完成：已更新 $updated 个，失败 $failed 个"); return }
            val record = candidates[index]
            worker.execute {
                val result = runCatching {
                    val provider = ExtensionStoreProviders.get(checkNotNull(ExtensionStoreProviderId.fromWire(checkNotNull(record.install?.provider))))
                    provider.queryUpdate(record.id, record.version)?.also { update ->
                        check(ExtensionVersion.parse(update.version) > ExtensionVersion.parse(record.version)) { "商店返回的版本没有更新" }
                    }
                }
                main.post {
                    if (closed) { busy = false; return@post }
                    fun finish(error: Throwable? = null) {
                        if (error != null) { failed++; report("EXTENSION_UPDATE_FAILED", error) }
                        mark(record, error); next(index + 1)
                    }
                    result.fold({ update ->
                        if (update == null) finish()
                        else if (repository.state.extensions.none { it.id == record.id && it.packageGeneration == record.packageGeneration }) finish()
                        else repository.installs.installStore(update, record.install?.detailUrl, null, false) { installed ->
                            installed.fold({ current -> updated++; mark(current, null); next(index + 1) }, { finish(it) })
                        }
                    }, { finish(it) })
                }
            }
        }
        next(0)
    }

    private fun mark(record: ExtensionRecord, error: Throwable?) {
        val now = System.currentTimeMillis()
        val failures = if (error == null) 0 else ((record.install?.failures ?: 0) + 1).coerceAtMost(10)
        val delay = if (error == null) Random.nextLong(4 * 60 * 60_000L, 6 * 60 * 60_000L)
            else (30 * 60_000L * (1L shl (failures - 1))).coerceAtMost(24 * 60 * 60_000L)
        repository.updateCheck(record.id, record.packageGeneration, now, now + delay, failures, error?.message?.take(180))
    }
    fun close() { closed = true; worker.shutdownNow() }
}
