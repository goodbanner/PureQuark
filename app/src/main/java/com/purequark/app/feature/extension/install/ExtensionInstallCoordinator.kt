package com.purequark.app.feature.extension.install

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.importer.ExtensionPackageReader
import com.purequark.app.feature.extension.model.ExtensionInstallMetadata
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.packageio.ExtensionCrxVerifier
import com.purequark.app.feature.extension.store.ExtensionStoreProviderId
import com.purequark.app.feature.extension.update.ExtensionUpdateManifest
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** One staging/validation/commit path for stores, updates and local imports. No browser UI or shop protocol. */
internal class ExtensionInstallCoordinator(
    private val app: Context,
    private val repository: ExtensionRepository,
    private val report: (String, Throwable) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "PureQuark-ExtensionInstall").apply { isDaemon = true } }

    fun importLocal(uri: Uri, complete: (Result<ExtensionRecord>) -> Unit) {
        worker.execute {
            val temporary = File.createTempFile("extension-local-", ".pkg", app.cacheDir)
            try {
                app.contentResolver.openInputStream(uri).use { input ->
                    checkNotNull(input) { "无法读取文件" }
                    temporary.outputStream().use { output ->
                        val buffer = ByteArray(8192); var total = 0L
                        while (true) { val count = input.read(buffer); if (count < 0) break
                            total += count; check(total <= 32L * 1024 * 1024) { "扩展包过大" }; output.write(buffer, 0, count) }
                    }
                }
                install(temporary, null, null, null, false, complete)
            } catch (error: Exception) { main.post { complete(Result.failure(error)) } }
            finally { temporary.delete() }
        }
    }

    fun installStore(manifest: ExtensionUpdateManifest, detailUrl: String?, approvedManifest: JSONObject?,
                     freshEnabled: Boolean, valid: () -> Boolean = { true }, complete: (Result<ExtensionRecord>) -> Unit) {
        val expectedGeneration = repository.state.extensions.firstOrNull { it.id == manifest.extensionId }?.packageGeneration
        worker.execute {
            val temporary = File(app.cacheDir, "extension-store-${java.util.UUID.randomUUID()}.crx")
            try {
                check(valid()) { "安装已取消" }
                check(manifest.minimumBrowserVersion?.let { ExtensionVersion.parse(it) <= ExtensionVersion.parse(ExtensionInstallPolicy.ENGINE_VERSION) } != false) {
                    "此扩展需要更高版本的 Chromium 内核" }
                ExtensionPackageDownloader().download(manifest, temporary)
                check(valid()) { "安装已取消" }
                check(repository.state.extensions.firstOrNull { it.id == manifest.extensionId }?.packageGeneration == expectedGeneration) { "扩展在下载期间已被修改" }
                install(temporary, manifest, detailUrl, approvedManifest, freshEnabled, complete, expectedGeneration, valid)
            } catch (error: Exception) {
                report("EXTENSION_STORE_INSTALL_FAILED", error); main.post { complete(Result.failure(error)) }
            } finally { temporary.delete() }
        }
    }

    private fun install(file: File, update: ExtensionUpdateManifest?, detailUrl: String?, approved: JSONObject?,
                        freshEnabled: Boolean, complete: (Result<ExtensionRecord>) -> Unit,
                        expectedGeneration: String? = null, valid: () -> Boolean = { true }) {
        val previous = update?.let { value -> repository.state.extensions.firstOrNull { it.id == value.extensionId } }
        val crx = file.inputStream().use { input -> input.read() == 67 && input.read() == 114 && input.read() == 50 && input.read() == 52 }
        val localLegacy = update == null && crx && file.inputStream().use { input -> input.skip(4); input.read() == 2 }
        val verification = if (localLegacy) ExtensionCrxVerifier.verifyLocalCrx2(file)
        else if (crx) ExtensionCrxVerifier.verify(file, update?.extensionId,
            requireGooglePublisher = update?.providerId == ExtensionStoreProviderId.CHROME,
            expectedDeveloperKeySha256 = previous?.install?.developerKeySha256, expectedSha256 = update?.sha256) else null
        check(update == null || verification != null) { "商店必须提供有效的 CRX 签名包" }
        val archive = file.inputStream().use { ExtensionPackageReader.readPackage(it, listOf(Locale.getDefault())) }
        val old = repository.state.extensions.firstOrNull { it.id == archive.record.id }
        check(update == null || old?.packageGeneration == expectedGeneration) { "扩展状态已发生变化" }
        if (old?.install?.developerKeySha256 != null) check(verification?.developerKeySha256 == old.install.developerKeySha256) {
            "扩展签名密钥与已安装版本不一致" }
        check(old == null || ExtensionVersion.parse(archive.record.version) >= ExtensionVersion.parse(old.version)) { "拒绝降级扩展" }
        if (update != null) {
            check(old?.install?.provider == null || old.install.provider == update.providerId.wireName) { "不能用另一家商店覆盖此扩展" }
            check(ExtensionVersion.parse(archive.record.version) == ExtensionVersion.parse(update.version)) { "下载包版本与商店清单不一致" }
            check(old == null || ExtensionVersion.parse(archive.record.version) >= ExtensionVersion.parse(old.version)) { "拒绝降级扩展" }
        }
        val generation = repository.packages.prepare(archive)
        try {
            val manifest = repository.packages.manifest(archive.record.id, generation)
            ExtensionInstallPolicy.validate(manifest)
            if (update != null) ExtensionInstallPolicy.validateRuntime(manifest)
            check(approved == null || ExtensionInstallPolicy.matchesApproval(approved, manifest)) { "实际扩展配置与您确认的配置不同，请重新安装" }
            val provider = update?.providerId?.wireName ?: old?.install?.provider
            val record = archive.record.copy(packageGeneration = generation, source = provider ?: "local",
                enabled = freshEnabled,
                install = ExtensionInstallMetadata(provider = provider,
                    detailUrl = detailUrl ?: old?.install?.detailUrl, developerKeySha256 = verification?.developerKeySha256,
                    packageSha256 = verification?.sha256, event = "install"))
            repository.commitPrepared(record, old?.packageGeneration, valid, complete)
        } catch (error: Throwable) { repository.packages.discard(archive.record.id, generation); throw error }
    }
}
