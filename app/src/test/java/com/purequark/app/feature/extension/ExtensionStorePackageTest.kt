package com.purequark.app.feature.extension

import com.purequark.app.feature.extension.install.ExtensionPackageDownloader
import com.purequark.app.feature.extension.install.ExtensionVersion
import com.purequark.app.feature.extension.packageio.ExtensionCrxVerifier
import com.purequark.app.feature.extension.store.ChromeWebStoreProvider
import com.purequark.app.feature.extension.store.EdgeAddonsProvider
import com.purequark.app.feature.extension.store.ExtensionStoreProviderId
import com.purequark.app.feature.extension.store.ExtensionStoreUrls
import com.purequark.app.feature.extension.update.ExtensionUpdateManifest
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExtensionStorePackageTest {
    @Test fun extensionVersionsHaveNumericOrderingAndCanonicalEquality() {
        assertEquals(ExtensionVersion.parse("5.6.6242"), ExtensionVersion.parse("5.6.6242.0"))
        assertEquals(ExtensionVersion.parse("1" ).hashCode(), ExtensionVersion.parse("1.0.0.0").hashCode())
        assertTrue(ExtensionVersion.parse("1.10") > ExtensionVersion.parse("1.9.65535"))
        assertEquals("0", ExtensionVersion.ZERO.toString())
        assertEquals("65535.65535.65535.65535", ExtensionVersion.parse("65535.65535.65535.65535").toString())
        listOf("", "1.", "1.2.3.4.5", "65536", "-1", "1.01", " 1", "1e2", "１", "00000").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { ExtensionVersion.parse(it) }
        }
    }

    @Test fun storeUrlsCannotSpoofHostsPathsOrExtensionIds() {
        val id = "a".repeat(32)
        val chrome = ChromeWebStoreProvider()
        val edge = EdgeAddonsProvider()
        assertEquals(id, chrome.parseDetailUrl("https://chromewebstore.google.com/detail/slug/$id")?.extensionId)
        assertEquals(id, edge.parseDetailUrl("https://microsoftedge.microsoft.com/addons/detail/$id")?.extensionId)
        assertEquals(ExtensionStoreProviderId.EDGE, edge.parseDetailUrl("https://microsoftedge.microsoft.com/addons/detail/name/$id")?.providerId)
        listOf("https://chromewebstore.google.com.evil.test/detail/$id", "http://chromewebstore.google.com/detail/$id",
            "https://user@chromewebstore.google.com/detail/$id", "https://chromewebstore.google.com/detail/%61$id",
            "https://chromewebstore.google.com/detail/$id?next=evil", "https://chromewebstore.google.com/detail/${"q".repeat(32)}").forEach {
            assertNull(it, chrome.parseDetailUrl(it))
        }
        val query = chrome.buildUpdateUrl(id)
        assertTrue(query.contains("prodversion=144.0.7559.86"))
        assertFalse(query.contains("159."))
        assertTrue(query.contains("v%3D0"))
        assertEquals(ExtensionStoreProviderId.CHROME, ExtensionStoreProviderId.fromWire("chrome"))
        assertNull(ExtensionStoreProviderId.fromWire("CHROME"))
    }

    @Test fun updateXmlRejectsWrongIdentityMissingHashAndEntities() {
        val id = "a".repeat(32)
        fun parse(body: String) = ExtensionUpdateManifest.parse(body.toByteArray(), ExtensionStoreProviderId.CHROME, id, ExtensionStoreUrls.CHROME_UPDATE)
        val valid = xml(id, "https://clients2.googleusercontent.com/crx/blobs/package.crx", "ab".repeat(32), "2.1.0")
        assertEquals("2.1", parse(valid)?.version)
        assertNull(parse(valid.replace("status=\"ok\" codebase", "status=\"noupdate\" codebase")))
        assertThrows(IllegalArgumentException::class.java) { parse(valid.replace(id, "b".repeat(32))) }
        assertThrows(IllegalArgumentException::class.java) { parse(valid.replace("hash_sha256=\"${"ab".repeat(32)}\"", "")) }
        assertThrows(IllegalArgumentException::class.java) { parse(valid.replace("<gupdate", "<!DOCTYPE gupdate [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><gupdate")) }
        assertThrows(IllegalArgumentException::class.java) { parse(" ".repeat(65537)) }
        assertThrows(IllegalArgumentException::class.java) { parse(valid.replace("/crx/blobs/package.crx", "/other/package.crx")) }
        assertThrows(IllegalArgumentException::class.java) { parse(valid.replace("<app ", "<app appid=\"duplicate\" ")) }
    }

    @Test fun downloadsOnlyUseFixedEndpointsAndPublicAddresses() {
        val edge = ExtensionStoreProviderId.EDGE
        assertTrue(ExtensionPackageDownloader.isTrustedManifestUrl(ExtensionStoreUrls.EDGE_UPDATE + "?response=updatecheck", edge))
        listOf("http://edge.microsoft.com/extensionwebstorebase/v1/crx", "https://edge.microsoft.com.evil.test/extensionwebstorebase/v1/crx",
            "https://edge.microsoft.com:444/extensionwebstorebase/v1/crx", "https://edge.microsoft.com/other", "https://127.0.0.1/extensionwebstorebase/v1/crx").forEach {
            assertFalse(it, ExtensionPackageDownloader.isTrustedManifestUrl(it, edge))
        }
        val manifest = ExtensionUpdateManifest(edge, "a".repeat(32), "1", "http://msedgeextensions.f.tlu.dl.delivery.mp.microsoft.com/filestreamingservice/files/abc-123", "00".repeat(32))
        ExtensionPackageDownloader.validatePackageUrl(manifest.packageUrl, manifest)
        listOf("http://msedgeextensions.f.tlu.dl.delivery.mp.microsoft.com.evil.test/filestreamingservice/files/x",
            "http://127.0.0.1/filestreamingservice/files/x", "https://edge.microsoft.com/extensionwebstorebase/v1/../v1/crx").forEach {
            assertThrows(IllegalArgumentException::class.java) { ExtensionPackageDownloader.validatePackageUrl(it, manifest) }
        }
        assertThrows(IllegalArgumentException::class.java) { ExtensionPackageDownloader.validatePackageUrl(manifest.packageUrl, manifest.copy(sha256 = "")) }
        listOf("127.0.0.1", "10.2.3.4", "169.254.1.2", "172.16.0.1", "192.168.1.1", "100.64.0.1", "198.19.0.1", "203.0.113.1", "::1", "fc00::1", "2001:db8::1").forEach {
            assertFalse(it, ExtensionPackageDownloader.isPublicAddress(InetAddress.getByName(it)))
        }
        assertTrue(ExtensionPackageDownloader.isPublicAddress(InetAddress.getByName("8.8.8.8")))
        assertTrue(ExtensionPackageDownloader.isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")))
    }

    @Test fun previewIconsCannotFetchArbitraryOriginsOrChangePackageTrust() {
        val provider = ExtensionStoreProviderId.CHROME
        ExtensionPackageDownloader.validateIconUrl("https://lh3.googleusercontent.com/icon=s60", provider)
        listOf("https://lh3.googleusercontent.com.evil.org/icon", "https://127.0.0.1/icon", "http://lh3.googleusercontent.com/icon",
            "https://user@lh3.googleusercontent.com/icon", "https://lh3.googleusercontent.com:444/icon").forEach { url ->
            assertThrows(IllegalArgumentException::class.java) { ExtensionPackageDownloader.validateIconUrl(url, provider) }
        }
        assertFalse(ExtensionPackageDownloader.isTrustedManifestUrl("https://lh3.googleusercontent.com/icon", provider))
    }

    @Test fun httpFramingRejectsOversizeTruncationAndConflictingLength() {
        val method = ExtensionPackageDownloader::class.java.getDeclaredMethod("readBody", java.io.InputStream::class.java,
            Map::class.java, Int::class.javaPrimitiveType, java.io.OutputStream::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
        fun body(text: String, headers: Map<String, String>, max: Int = 16): String {
            val output = ByteArrayOutputStream()
            try { method.invoke(ExtensionPackageDownloader(), ByteArrayInputStream(text.toByteArray()), headers, max, output, System.nanoTime() + 1_000_000_000L) }
            catch (error: java.lang.reflect.InvocationTargetException) { throw error.targetException }
            return output.toString("UTF-8")
        }
        assertEquals("sample", body("sample", mapOf("content-length" to "6")))
        assertEquals("abcde", body("3\r\nabc\r\n2\r\nde\r\n0\r\n\r\n", mapOf("transfer-encoding" to "chunked")))
        assertThrows(java.io.EOFException::class.java) { body("abc", mapOf("content-length" to "9")) }
        assertThrows(IllegalArgumentException::class.java) { body("abc", mapOf("content-length" to "100")) }
        assertThrows(IllegalArgumentException::class.java) { body("0\r\n\r\n", mapOf("transfer-encoding" to "chunked", "content-length" to "1")) }
        assertThrows(IllegalArgumentException::class.java) { body("FFFFFFFF\r\n", mapOf("transfer-encoding" to "chunked")) }
        assertThrows(IllegalArgumentException::class.java) { body("123456789", emptyMap(), 8) }
    }

    @Test fun verifiesEveryRsaAndEcProofAndBindsFullDeveloperKey() {
        val rsa = key("RSA")
        val ec = key("EC")
        val bytes = crx(rsa, listOf(rsa to 2, ec to 3))
        val result = ExtensionCrxVerifier.verifyBytes(bytes)
        assertEquals(id(rsa.public.encoded), result.extensionId)
        assertEquals(hash(rsa.public.encoded), result.developerKeySha256)
        assertFalse(result.hasGooglePublisherProof)
        ExtensionCrxVerifier.verifyBytes(bytes, result.extensionId, expectedDeveloperKeySha256 = result.developerKeySha256, expectedSha256 = hash(bytes))
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(bytes, "b".repeat(32)) }
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(bytes, requireGooglePublisher = true) }
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(bytes, expectedDeveloperKeySha256 = "00".repeat(32)) }
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(bytes, expectedSha256 = "00".repeat(32)) }
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(crx(rsa, listOf(rsa to 2, ec to 3), corruptLastProof = true)) }
        val altered = bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(altered) }
    }

    @Test fun rejectsUnsignedMalformedAndNonCrx3Packages() {
        val rsa = key("RSA")
        val bytes = crx(rsa, listOf(rsa to 2))
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(bytes.copyOf().also { it[4] = 2 }) }
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(bytes.copyOf(20)) }
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(crx(rsa, emptyList())) }
        assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyBytes(crx(rsa, listOf(key("RSA") to 2))) }
    }

    @Test fun localCrx2IsVerifiedButNeverAcceptedAsAStorePackage() {
        val key = key("RSA")
        val zip = ByteArrayOutputStream().also { bytes -> ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry("manifest.json")); it.write("{}".toByteArray()); it.closeEntry()
        } }.toByteArray()
        val signature = Signature.getInstance("SHA1withRSA").apply { initSign(key.private); update(zip) }.sign()
        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).put(byteArrayOf(67,114,50,52)).putInt(2)
            .putInt(key.public.encoded.size).putInt(signature.size).array()
        val file = File.createTempFile("local-extension-", ".crx")
        try {
            file.writeBytes(header + key.public.encoded + signature + zip)
            val result = ExtensionCrxVerifier.verifyLocalCrx2(file, expectedDeveloperKeySha256 = hash(key.public.encoded))
            assertEquals(id(key.public.encoded), result.extensionId)
            assertFalse(result.hasGooglePublisherProof)
            assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verify(file) }
            file.writeBytes(file.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            assertThrows(SecurityException::class.java) { ExtensionCrxVerifier.verifyLocalCrx2(file) }
        } finally { file.delete() }
    }

    @Test fun verifiesCapturedChromeAndEdgePackagesWithoutInstallingThem() {
        val evidence = System.getProperty("purequark.storeEvidence")?.let(::File)
        assumeTrue("Set -Dpurequark.storeEvidence to verify optional captured packages", evidence?.isDirectory == true)
        val root = requireNotNull(evidence)
        listOf(Triple("cws", "live-cws-tampermonkey.crx", "cws-old-update-result.json"),
            Triple("edge", "live-edge-tampermonkey.crx", "edge-updatecheck-result.json")).forEach { (name, fileName, manifestName) ->
            val metadata = JSONObject(File(root, "$name-crx3-validation.json").readText())
            val provider = if (name == "cws") ExtensionStoreProviderId.CHROME else ExtensionStoreProviderId.EDGE
            val response = JSONObject(File(root, manifestName).readText())
            val manifest = requireNotNull(ExtensionUpdateManifest.parse(response.getString("body").toByteArray(), provider, metadata.getString("id"), response.getString("url")))
            val signatures = metadata.getJSONArray("signatures")
            val developer = (0 until signatures.length()).map { signatures.getJSONObject(it) }.single { it.getBoolean("matches_extension_id") }.getString("key_sha256")
            val result = ExtensionCrxVerifier.verify(File(root, fileName), manifest.extensionId, provider == ExtensionStoreProviderId.CHROME, developer, manifest.sha256)
            assertEquals(metadata.getString("sha256"), result.sha256)
            assertEquals(developer, result.developerKeySha256)
        }
    }

    @Test fun optionalLiveStoreDownloadStaysInStagingAndVerifiesSignatures() {
        val staging = System.getProperty("purequark.storeNetworkStaging")?.let(::File)
        assumeTrue("Explicit network staging property enables live read-only download", staging?.isDirectory == true)
        val root = requireNotNull(staging)
        listOf(ChromeWebStoreProvider() to "gcalenpjmijncebpfijmoaglllgpjagf",
            EdgeAddonsProvider() to "fcmfnpggmnlmfebfghbfnillijihnkoh").forEach { (provider, id) ->
            val manifest = requireNotNull(provider.queryUpdate(id, "0"))
            val destination = File(root, "${provider.id.wireName}-${System.nanoTime()}.crx")
            try {
                val downloaded = ExtensionPackageDownloader().download(manifest, destination)
                val verified = ExtensionCrxVerifier.verify(downloaded.file, id, provider.id == ExtensionStoreProviderId.CHROME, expectedSha256 = manifest.sha256)
                assertEquals(id, verified.extensionId)
                assertEquals(manifest.sha256, verified.sha256)
            } finally { destination.delete() }
        }
    }

    private fun xml(id: String, url: String, hash: String, version: String) =
        """<gupdate xmlns="http://www.google.com/update2/response" protocol="2.0"><app appid="$id" status="ok"><updatecheck status="ok" codebase="$url" version="$version" hash_sha256="$hash"/></app></gupdate>"""
    private fun key(algorithm: String): KeyPair = KeyPairGenerator.getInstance(algorithm).apply { initialize(if (algorithm == "RSA") 2048 else 256) }.generateKeyPair()
    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun id(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).copyOf(16).joinToString("") {
        "${('a'.code + ((it.toInt() and 255) shr 4)).toChar()}${('a'.code + (it.toInt() and 15)).toChar()}"
    }
    private fun field(number: Int, value: ByteArray): ByteArray = varint((number.toLong() shl 3) or 2) + varint(value.size.toLong()) + value
    private fun varint(number: Long): ByteArray {
        var value = number
        val output = ByteArrayOutputStream()
        do { var byte = (value and 127).toInt(); value = value ushr 7; if (value != 0L) byte = byte or 128; output.write(byte) } while (value != 0L)
        return output.toByteArray()
    }
    private fun crx(developer: KeyPair, keys: List<Pair<KeyPair, Int>>, corruptLastProof: Boolean = false): ByteArray {
        val zip = ByteArrayOutputStream().also { bytes -> ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry("manifest.json")); it.write("""{"manifest_version":3,"name":"Sample","version":"1"}""".toByteArray()); it.closeEntry()
        } }.toByteArray()
        val signedData = field(1, MessageDigest.getInstance("SHA-256").digest(developer.public.encoded).copyOf(16))
        val signed = "CRX3 SignedData\u0000".toByteArray(Charsets.US_ASCII) + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(signedData.size).array() + signedData + zip
        val proofs = keys.mapIndexed { index, (key, type) ->
            val signature = Signature.getInstance(if (type == 2) "SHA256withRSA" else "SHA256withECDSA").apply { initSign(key.private); update(signed) }.sign()
            if (corruptLastProof && index == keys.lastIndex) signature[signature.lastIndex] = (signature.last().toInt() xor 1).toByte()
            field(type, field(1, key.public.encoded) + field(2, signature))
        }.fold(ByteArray(0)) { a, b -> a + b }
        val header = proofs + field(10000, signedData)
        return ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).put(byteArrayOf(67, 114, 50, 52)).putInt(3).putInt(header.size).array() + header + zip
    }
}
