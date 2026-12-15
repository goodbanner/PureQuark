package com.purequark.app.debug.browser.messaging

import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** No credentials/plaintext in page transport. Unique 96-bit IV for each fixture reply. */
internal object ReplyProbeCipher {
    fun packet(policy: MessageProbePolicy, request: JSONObject): JSONObject {
        val role = request.getString("role")
        val document = request.getString("document")
        val id = MessageProbePolicy.random()
        val key = policy.capabilities.getValue(role).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val aad = "${policy.generation}|$role|$document|$id".toByteArray(Charsets.UTF_8)
        val plain = JSONObject().put("request", id).put("document", document).put("value", "probe_ok")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return JSONObject().put("generation", policy.generation).put("role", role).put("document", document)
            .put("request", id).put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            .put("cipher", Base64.encodeToString(cipher.doFinal(plain.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
            .put("mode", "encrypted").put("test", "encrypted")
    }
}
