package com.purequark.app.feature.extension.packageio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

internal data class VerifiedCrx(
    val extensionId: String,
    val developerKeySha256: String,
    val sha256: String,
    val zipOffset: Long,
    val hasGooglePublisherProof: Boolean,
)

/** Verifies the exact bytes handed to the archive reader; CRX2 and raw ZIP are not store packages. */
internal object ExtensionCrxVerifier {
    private const val MAX_PACKAGE = 32 * 1024 * 1024
    private const val MAX_HEADER = 1024 * 1024
    private const val GOOGLE_PUBLISHER = "61f7f2a6bfcf74cd0bc1fe2497cc9b04254c658f79f2145392867ea8366367cf"
    private val context = "CRX3 SignedData\u0000".toByteArray(Charsets.US_ASCII)

    fun verify(
        file: File,
        expectedId: String? = null,
        requireGooglePublisher: Boolean = false,
        expectedDeveloperKeySha256: String? = null,
        expectedSha256: String? = null,
    ): VerifiedCrx {
        try {
            return verifyBytes(readPackage(file), expectedId, requireGooglePublisher, expectedDeveloperKeySha256, expectedSha256)
        } catch (error: SecurityException) { throw error }
        catch (error: Exception) { throw SecurityException("CRX 验证失败", error) }
    }

    /** Historical local-import compatibility only; store downloads must always call verify() (CRX3). */
    fun verifyLocalCrx2(
        file: File,
        expectedId: String? = null,
        expectedDeveloperKeySha256: String? = null,
        expectedSha256: String? = null,
    ): VerifiedCrx {
        try {
            val bytes = readPackage(file)
            val prefix = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            ensure(bytes.size >= 20 && prefix.getInt(0) == 0x34327243 && prefix.getInt(4) == 2, "本地 CRX2 文件头无效")
            val keySize = prefix.getInt(8)
            val signatureSize = prefix.getInt(12)
            ensure(keySize in 1..16384 && signatureSize in 1..16384 && 16L + keySize + signatureSize + 4 <= bytes.size, "本地 CRX2 文件头无效")
            val offset = 16 + keySize + signatureSize
            ensure(bytes[offset] == 80.toByte() && bytes[offset + 1] == 75.toByte() && bytes[offset + 2] == 3.toByte() && bytes[offset + 3] == 4.toByte(), "CRX 缺少 ZIP 内容")
            val publicKey = bytes.copyOfRange(16, 16 + keySize)
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(publicKey))
            val verifier = Signature.getInstance("SHA1withRSA")
            verifier.initVerify(key)
            verifier.update(bytes, offset, bytes.size - offset)
            ensure(verifier.verify(bytes.copyOfRange(16 + keySize, offset)), "本地 CRX2 签名验证失败")
            val id = encodeId(digest(publicKey).copyOf(16))
            val developer = sha256(publicKey)
            val hash = sha256(bytes)
            ensure(expectedId == null || expectedId == id, "CRX ID 不匹配")
            expectedDeveloperKeySha256?.let { ensure(sameHash(developer, it), "CRX 开发者公钥已变更") }
            expectedSha256?.let { ensure(sameHash(hash, it), "CRX SHA-256 不匹配") }
            return VerifiedCrx(id, developer, hash, offset.toLong(), false)
        } catch (error: SecurityException) { throw error }
        catch (error: Exception) { throw SecurityException("本地 CRX2 验证失败", error) }
    }

    private fun readPackage(file: File): ByteArray {
        ensure(file.length() in 16..MAX_PACKAGE.toLong(), "CRX 包大小无效")
        return file.inputStream().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                ensure(output.size().toLong() + count <= MAX_PACKAGE, "CRX 包过大")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    internal fun verifyBytes(
        bytes: ByteArray,
        expectedId: String? = null,
        requireGooglePublisher: Boolean = false,
        expectedDeveloperKeySha256: String? = null,
        expectedSha256: String? = null,
    ): VerifiedCrx {
        try {
            ensure(bytes.size in 16..MAX_PACKAGE, "CRX 包大小无效")
            ensure(bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(67, 114, 50, 52)), "CRX 标记无效")
            val prefix = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            ensure(prefix.getInt(4) == 3, "商店仅接受 CRX3")
            val headerSize = prefix.getInt(8)
            ensure(headerSize in 1..MAX_HEADER && 12L + headerSize + 4 <= bytes.size, "CRX 文件头无效")
            val offset = 12 + headerSize
            ensure(bytes[offset] == 80.toByte() && bytes[offset + 1] == 75.toByte() &&
                    bytes[offset + 2] == 3.toByte() && bytes[offset + 3] == 4.toByte(), "CRX 缺少 ZIP 内容")
            val headerBytes = bytes.copyOfRange(12, offset)
            for (token in listOf(byteArrayOf(80, 75, 5, 6), byteArrayOf(80, 75, 6, 7), byteArrayOf(80, 75, 6, 6))) {
                ensure(!headerBytes.indices.any { start -> start + token.size <= headerBytes.size && token.indices.all { headerBytes[start + it] == token[it] } }, "CRX 文件头包含 ZIP 结束记录")
            }
            val fields = protobuf(headerBytes, setOf(2, 3, 10000))
            val signedData = fields.singleOrNull { it.number == 10000 }?.bytes
                ?: throw SecurityException("CRX 签名头缺失或重复")
            val idBytes = protobuf(signedData, setOf(1)).singleOrNull { it.number == 1 }?.bytes
                ?: throw SecurityException("CRX ID 缺失或重复")
            ensure(idBytes.size == 16, "CRX ID 长度无效")
            val id = encodeId(idBytes)
            ensure(expectedId == null || expectedId == id, "CRX ID 不匹配")
            val hash = sha256(bytes)
            expectedSha256?.let { ensure(sameHash(hash, it), "CRX SHA-256 不匹配") }
            val proofs = fields.filter { it.number == 2 || it.number == 3 }
            ensure(proofs.size in 1..32, "CRX 签名数量无效")
            var developerHash: String? = null
            var publisher = false
            for (proof in proofs) {
                val items = protobuf(proof.bytes, setOf(1, 2))
                val publicKey = items.singleOrNull { it.number == 1 }?.bytes ?: throw SecurityException("CRX 公钥无效")
                val signature = items.singleOrNull { it.number == 2 }?.bytes ?: throw SecurityException("CRX 签名无效")
                ensure(publicKey.size in 1..16384 && signature.size in 1..16384, "CRX 签名字段过大")
                val algorithm = if (proof.number == 2) "RSA" else "EC"
                val key = KeyFactory.getInstance(algorithm).generatePublic(X509EncodedKeySpec(publicKey))
                val verifier = Signature.getInstance(if (algorithm == "RSA") "SHA256withRSA" else "SHA256withECDSA")
                verifier.initVerify(key)
                verifier.update(context)
                verifier.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(signedData.size).array())
                verifier.update(signedData)
                verifier.update(bytes, offset, bytes.size - offset)
                ensure(verifier.verify(signature), "CRX 签名验证失败")
                val keyHash = sha256(publicKey)
                if (encodeId(digest(publicKey).copyOf(16)) == id) {
                    ensure(developerHash == null || developerHash == keyHash, "CRX 开发者公钥冲突")
                    developerHash = keyHash
                }
                if (keyHash == GOOGLE_PUBLISHER) publisher = true
            }
            val developer = developerHash ?: throw SecurityException("CRX 缺少与 ID 匹配的开发者签名")
            ensure(!requireGooglePublisher || publisher, "CRX 缺少受信 Chrome 商店签名")
            expectedDeveloperKeySha256?.let { ensure(sameHash(developer, it), "CRX 开发者公钥已变更") }
            return VerifiedCrx(id, developer, hash, offset.toLong(), publisher)
        } catch (error: SecurityException) { throw error }
        catch (error: Exception) { throw SecurityException("CRX 验证失败", error) }
    }

    private class Field(val number: Int, val bytes: ByteArray)
    private fun protobuf(bytes: ByteArray, knownFields: Set<Int>): List<Field> {
        var position = 0
        fun varint(): Long {
            var value = 0L
            for (index in 0..9) {
                ensure(position < bytes.size, "CRX protobuf 截断")
                val byte = bytes[position++].toInt() and 255
                ensure(index < 9 || byte <= 1, "CRX protobuf 整数溢出")
                value = value or ((byte and 127).toLong() shl (index * 7))
                if (byte and 128 == 0) return value
            }
            throw SecurityException("CRX protobuf 整数无效")
        }
        val result = ArrayList<Field>()
        var count = 0
        while (position < bytes.size) {
            ensure(++count <= 1024, "CRX protobuf 字段过多")
            val tag = varint()
            ensure(tag ushr 3 in 1..536870911L, "CRX protobuf 字段号无效")
            val number = (tag ushr 3).toInt()
            ensure(number !in knownFields || tag and 7 == 2L, "CRX protobuf 字段类型无效")
            when ((tag and 7).toInt()) {
                0 -> { varint() }
                1 -> { ensure(position + 8 <= bytes.size, "CRX protobuf 截断"); position += 8 }
                2 -> {
                    val length = varint()
                    ensure(length in 0..(bytes.size - position).toLong(), "CRX protobuf 长度无效")
                    result.add(Field(number, bytes.copyOfRange(position, position + length.toInt())))
                    position += length.toInt()
                }
                5 -> { ensure(position + 4 <= bytes.size, "CRX protobuf 截断"); position += 4 }
                else -> throw SecurityException("CRX protobuf wire 类型无效")
            }
        }
        return result
    }

    private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun sha256(bytes: ByteArray): String = digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun sameHash(actual: String, expected: String): Boolean = expected.matches(Regex("[0-9a-fA-F]{64}")) &&
            MessageDigest.isEqual(actual.toByteArray(Charsets.US_ASCII), expected.lowercase().toByteArray(Charsets.US_ASCII))
    private fun encodeId(bytes: ByteArray): String = buildString(bytes.size * 2) {
        bytes.forEach { append(('a'.code + ((it.toInt() and 255) shr 4)).toChar()); append(('a'.code + (it.toInt() and 15)).toChar()) }
    }
    private fun ensure(value: Boolean, message: String) { if (!value) throw SecurityException(message) }
}
