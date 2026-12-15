package com.purequark.app.debug.browser.messaging.lifecycle

import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** All routing fields are AAD-bound; no plaintext or capabilities in page packets. */
internal object LifecycleCipher {
    fun packet(policy: LifecyclePolicy, document: LifecycleLedger.Document, request: String, kind: String, outcome: String): JSONObject {
        val aad = listOf(document.role, document.id, document.session, request, kind).joinToString("|")
        val plain = JSONObject().put("document", document.id).put("session", document.session)
            .put("request", request).put("kind", kind).put("outcome", outcome)
        val key = policy.capabilities.getValue(document.path).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return JSONObject().put("role", document.role).put("document", document.id).put("session", document.session)
            .put("request", request).put("kind", kind).put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            .put("cipher", Base64.encodeToString(cipher.doFinal(plain.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
    }
}
