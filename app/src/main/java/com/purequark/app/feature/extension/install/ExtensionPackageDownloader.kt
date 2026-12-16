package com.purequark.app.feature.extension.install

import com.purequark.app.feature.extension.store.ExtensionStoreProviderId
import com.purequark.app.feature.extension.store.ExtensionStoreUrls
import com.purequark.app.feature.extension.update.ExtensionUpdateManifest
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal data class DownloadedExtensionPackage(val file: File, val sha256: String, val finalUrl: String)

/** Blocking store-only transport, independent of browser cookies, proxies and global CookieHandler.
 * Downloads are untrusted staging files until ExtensionCrxVerifier and manifest checks succeed.
 */
internal class ExtensionPackageDownloader {
    fun fetchManifest(url: String, providerId: ExtensionStoreProviderId): ByteArray {
        validateManifestUrl(url, providerId)
        val output = ByteArrayOutputStream()
        transfer(url, ExtensionUpdateManifest.MAX_BYTES, { validateManifestUrl(it, providerId) }, output)
        return output.toByteArray()
    }

    fun fetchIcon(url: String, providerId: ExtensionStoreProviderId): ByteArray {
        val output = ByteArrayOutputStream()
        transfer(url, 256 * 1024, { validateIconUrl(it, providerId) }, output)
        return output.toByteArray()
    }

    /** HTTP Edge CDN bytes require the pinned HTTPS manifest hash AND subsequent CRX signature verification. */
    fun download(manifest: ExtensionUpdateManifest, destination: File): DownloadedExtensionPackage {
        validateManifestUrl(manifest.manifestUrl, manifest.providerId)
        require(ExtensionStoreUrls.validId(manifest.extensionId)) { "扩展 ID 无效" }
        require(ExtensionVersion.parse(manifest.version) > ExtensionVersion.ZERO) { "商店扩展版本无效" }
        require(manifest.sha256.matches(Regex("[0-9a-fA-F]{64}"))) { "商店未提供 SHA-256 校验值" }
        validatePackageUrl(manifest.packageUrl, manifest)
        val parent = requireNotNull(destination.absoluteFile.parentFile)
        require(parent.isDirectory && !destination.exists()) { "扩展下载暂存路径无效" }
        val temporary = File.createTempFile(".extension-", ".part", parent)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val finalUrl = temporary.outputStream().use { output ->
                val hashing = object : OutputStream() {
                    override fun write(value: Int) { output.write(value); digest.update(value.toByte()) }
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        output.write(bytes, offset, length); digest.update(bytes, offset, length)
                    }
                }
                transfer(manifest.packageUrl, MAX_PACKAGE, { validatePackageUrl(it, manifest) }, hashing)
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            if (!MessageDigest.isEqual(hash.toByteArray(Charsets.US_ASCII), manifest.sha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII))) {
                throw SecurityException("扩展下载 SHA-256 不匹配")
            }
            Files.move(temporary.toPath(), destination.toPath())
            return DownloadedExtensionPackage(destination, hash, finalUrl)
        } finally { temporary.delete() }
    }

    private fun transfer(initial: String, limit: Int, validate: (String) -> Unit, output: OutputStream): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        val active = AtomicReference<Socket?>()
        val timeout = watchdog.schedule({ try { active.get()?.close() } catch (_: Exception) { } }, 60, TimeUnit.SECONDS)
        try {
            var current = initial
            for (hop in 0..3) {
                checkDeadline(deadline)
                validate(current)
                val uri = URI(current)
                val host = requireNotNull(uri.host)
                // Connect to this exact validated DNS result; no second resolution inside TLS or HTTP.
                val lookup = resolver.submit<Array<InetAddress>> { InetAddress.getAllByName(host) }
                val addresses = try { lookup.get(remaining(deadline).toLong(), TimeUnit.MILLISECONDS) }
                finally { lookup.cancel(true) }
                require(addresses.isNotEmpty() && addresses.all(::isPublicAddress)) { "商店域名解析到不允许的网段" }
                Socket(Proxy.NO_PROXY).use { raw ->
                    active.set(raw)
                    try {
                        raw.connect(InetSocketAddress(addresses.first(), if (uri.scheme == "https") 443 else 80), minOf(10_000, remaining(deadline)))
                        raw.soTimeout = minOf(10_000, remaining(deadline))
                        val socket = if (uri.scheme == "https") {
                            val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, 443, true) as SSLSocket
                            active.set(secure)
                            secure.sslParameters = SSLParameters().apply {
                                endpointIdentificationAlgorithm = "HTTPS"
                                serverNames = listOf(SNIHostName(host))
                            }
                            secure.soTimeout = minOf(10_000, remaining(deadline))
                            secure.startHandshake()
                            secure
                        } else raw
                        socket.use {
                            checkDeadline(deadline)
                            val target = uri.rawPath.ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
                            val request = "GET $target HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n" +
                                "Accept-Encoding: identity\r\nUser-Agent: PureQuark-ExtensionStore/${ExtensionStoreUrls.ENGINE_VERSION}\r\nAccept: */*\r\n\r\n"
                            socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
                            socket.getOutputStream().flush()
                            val input = BufferedInputStream(socket.getInputStream())
                            val status = line(input, 4096, deadline)
                            require(status.matches(Regex("HTTP/1\\.[01] [0-9]{3}(?: .*)?"))) { "商店 HTTP 响应无效" }
                            val code = status.substring(9, 12).toInt()
                            val headers = linkedMapOf<String, String>()
                            var total = 0
                            while (true) {
                                val header = line(input, 8192, deadline)
                                total += header.length + 2
                                require(total <= 32 * 1024) { "商店 HTTP 响应头过大" }
                                if (header.isEmpty()) break
                                val separator = header.indexOf(':')
                                require(separator > 0 && !header[0].isWhitespace()) { "商店 HTTP 响应头无效" }
                                val name = header.substring(0, separator).lowercase(Locale.ROOT)
                                require(name.matches(Regex("[a-z0-9!#$%&'*+.^_`|~-]+"))) { "商店 HTTP 响应头无效" }
                                val value = header.substring(separator + 1).trim()
                                require(headers.put(name, value) == null || name !in setOf("content-length", "transfer-encoding", "location", "content-encoding")) {
                                    "商店 HTTP 响应头冲突"
                                }
                            }
                            if (code in listOf(301, 302, 303, 307, 308)) {
                                require(hop < 3) { "商店下载重定向过多" }
                                val location = requireNotNull(headers["location"]) { "商店重定向缺少地址" }
                                val next = uri.resolve(location).toASCIIString()
                                validate(next)
                                current = next
                            } else {
                                require(code == 200) { "商店请求失败 ($code)" }
                                require(headers["content-encoding"].orEmpty() in listOf("", "identity")) { "商店响应不接受压缩传输" }
                                readBody(input, headers, limit, output, deadline)
                                return current
                            }
                        }
                    } finally { active.getAndSet(null)?.close() }
                }
            }
            error("商店下载重定向过多")
        } finally { timeout.cancel(false); active.getAndSet(null)?.close() }
    }

    private fun readBody(input: InputStream, headers: Map<String, String>, limit: Int, output: OutputStream, deadline: Long) {
        var written = 0L
        fun copy(length: Long?) {
            var left = length
            val buffer = ByteArray(8192)
            while (left == null || left > 0) {
                checkDeadline(deadline)
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), left ?: buffer.size.toLong()).toInt())
                if (count < 0) { if (left != null) throw EOFException("商店下载被截断") else return }
                written += count
                require(written <= limit) { "商店下载超过大小限制" }
                output.write(buffer, 0, count)
                if (left != null) left -= count
            }
        }
        val encoding = headers["transfer-encoding"]?.lowercase(Locale.ROOT)
        if (encoding != null) {
            require(encoding == "chunked" && headers["content-length"] == null) { "商店传输编码无效" }
            while (true) {
                val token = line(input, 128, deadline).substringBefore(';')
                require(token.matches(Regex("[0-9a-fA-F]{1,8}"))) { "商店分块格式无效" }
                val size = token.toLong(16)
                require(size <= limit - written) { "商店下载超过大小限制" }
                if (size == 0L) {
                    var trailers = 0
                    while (true) {
                        val trailer = line(input, 8192, deadline)
                        trailers += trailer.length + 2
                        require(trailers <= 16384) { "商店响应尾部过大" }
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                copy(size)
                require(line(input, 2, deadline).isEmpty()) { "商店分块终止无效" }
            }
        } else {
            val length = headers["content-length"]?.let {
                require(it.matches(Regex("[0-9]{1,10}"))) { "商店包大小无效" }
                it.toLong().also { size -> require(size in 1..limit.toLong()) { "商店下载超过大小限制" } }
            }
            copy(length)
        }
        require(written > 0) { "商店返回空文件" }
    }

    private fun line(input: InputStream, limit: Int, deadline: Long): String {
        val output = ByteArrayOutputStream()
        while (true) {
            checkDeadline(deadline)
            val byte = input.read()
            if (byte < 0) throw EOFException("商店 HTTP 响应截断")
            if (byte == 13) { require(input.read() == 10) { "商店 HTTP 换行无效" }; return output.toString("ISO-8859-1") }
            require(byte in 32..126 || byte == 9) { "商店 HTTP 响应包含无效字符" }
            require(output.size() < limit) { "商店 HTTP 行过长" }
            output.write(byte)
        }
    }

    private fun remaining(deadline: Long): Int {
        checkDeadline(deadline)
        return TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceIn(1, 60_000).toInt()
    }
    private fun checkDeadline(deadline: Long) {
        if (Thread.currentThread().isInterrupted || System.nanoTime() >= deadline) throw java.io.InterruptedIOException("商店下载超时或已取消")
    }

    companion object {
        const val MAX_PACKAGE = 32 * 1024 * 1024
        private val resolver = ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8)) { task ->
            Thread(task, "PureQuark-StoreDNS").apply { isDaemon = true }
        }
        private val watchdog = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "PureQuark-StoreTimeout").apply { isDaemon = true } }
        private val edgeCdn = Regex("msedgeextensions\\.[a-z]\\.tlu\\.dl\\.delivery\\.mp\\.microsoft\\.com")

        fun isTrustedManifestUrl(url: String, providerId: ExtensionStoreProviderId): Boolean =
            try { validateManifestUrl(url, providerId); true } catch (_: Exception) { false }

        fun validateManifestUrl(url: String, providerId: ExtensionStoreProviderId) {
            val uri = safeUri(url)
            val endpoint = URI(ExtensionStoreUrls.endpoint(providerId))
            require(uri.scheme == "https" && uri.host == endpoint.host && uri.rawPath == endpoint.rawPath) { "扩展更新来源不受信任" }
        }

        internal fun validateIconUrl(url: String, providerId: ExtensionStoreProviderId) {
            val uri = safeUri(url)
            require(uri.scheme == "https" && when (providerId) {
                ExtensionStoreProviderId.CHROME -> uri.host in setOf("lh3.googleusercontent.com", "lh4.googleusercontent.com", "lh5.googleusercontent.com") ||
                    uri.host == "ssl.gstatic.com" && uri.rawPath.startsWith("/chrome/webstore/")
                ExtensionStoreProviderId.EDGE -> uri.host == "store-images.s-microsoft.com" && uri.rawPath.startsWith("/image/")
            }) { "扩展图标地址不受信任" }
        }

        fun validatePackageUrl(url: String, manifest: ExtensionUpdateManifest) {
            val uri = safeUri(url)
            val host = uri.host
            val trusted = when (manifest.providerId) {
                ExtensionStoreProviderId.CHROME -> uri.scheme == "https" && (
                    host == "clients2.googleusercontent.com" && uri.rawPath.startsWith("/crx/blobs/") ||
                        host == "clients2.google.com" && uri.rawPath == "/service/update2/crx")
                ExtensionStoreProviderId.EDGE ->
                    uri.scheme == "https" && host == "edge.microsoft.com" && uri.rawPath == "/extensionwebstorebase/v1/crx" ||
                        edgeCdn.matches(host) && uri.scheme in listOf("http", "https") &&
                        uri.rawPath.matches(Regex("/filestreamingservice/files/[A-Za-z0-9-]+")) &&
                        manifest.sha256.matches(Regex("[0-9a-fA-F]{64}")) &&
                        isTrustedManifestUrl(manifest.manifestUrl, manifest.providerId)
            }
            require(trusted) { "扩展包下载地址不受信任" }
        }

        private fun safeUri(url: String): URI {
            require(url.length in 1..8192 && url.all { it.code in 33..126 } && '\\' !in url) { "商店下载地址无效" }
            val uri = URI(url)
            require(uri.scheme in listOf("https", "http") && uri.host != null && uri.host == uri.host.lowercase(Locale.ROOT) &&
                uri.rawUserInfo == null && uri.rawFragment == null && uri.port == -1 && uri.rawPath.startsWith('/') &&
                uri.normalize().rawPath == uri.rawPath && !Regex("%0[ad]|%2[ef]|%5c", RegexOption.IGNORE_CASE).containsMatchIn(uri.rawPath)) { "商店下载地址无效" }
            return uri
        }

        internal fun isPublicAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
            val bytes = address.address.map { it.toInt() and 255 }
            if (bytes.size == 4) {
                val a = bytes[0]; val b = bytes[1]; val c = bytes[2]
                return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 169 && b == 254 ||
                    a == 172 && b in 16..31 || a == 192 && b == 168 || a == 100 && b in 64..127 ||
                    a == 192 && b == 0 || a == 192 && b == 88 && c == 99 ||
                    a == 198 && b in 18..19 || a == 198 && b == 51 && c == 100 || a == 203 && b == 0 && c == 113)
            }
            // Only globally routable IPv6 unicast; exclude documentation, transition and special-use prefixes.
            return bytes.size == 16 && bytes[0] in 0x20..0x3f &&
                !(bytes[0] == 0x20 && bytes[1] == 1 && (bytes[2] < 2 || bytes[2] == 0x0d && bytes[3] == 0xb8)) &&
                !(bytes[0] == 0x20 && bytes[1] == 2) && !(bytes[0] == 0x3f && bytes[1] == 0xff)
        }
    }
}
