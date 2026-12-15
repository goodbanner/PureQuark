package com.purequark.app.feature.extension.runtime.storage

import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** RPC responses expose stable error codes, never extension keys, values, or filesystem paths. */
internal class ExtensionStorageRpc(private val storage: ExtensionLocalStorage, private val report: (String) -> Unit) {
    private val requests = AtomicLong()

    fun handle(call: JSONObject): JSONObject {
        val sequence = requests.incrementAndGet()
        val method = call.optString("method")
        val validMethod = method in setOf("get", "getKeys", "set", "remove", "clear", "getBytesInUse")
        val label = method.takeIf { validMethod } ?: "invalid"
        val requestId = call.optLong("requestId", -1).takeIf { it in 0..9007199254740991L } ?: -1
        val started = System.nanoTime()
        val result = runCatching {
            require(validMethod) { "Unknown storage method" }
            storage.dispatch(method, call.opt("argument"))
        }
        val response = result.fold({ value -> JSONObject().put("ok", true).put("value", value) }, { error ->
            val code = when (error) {
                is IllegalArgumentException -> "invalid_argument"
                is IOException -> "disk_io"
                is org.json.JSONException -> "invalid_json"
                else -> "storage_failure"
            }
            report("RPC_FAILURE seq=$sequence request=$requestId method=$label code=$code type=${error.javaClass.simpleName}")
            JSONObject().put("ok", false).put("code", code)
        })
        response.put("requestId", requestId)
        // Only method, status, sequence and timing; no user data.
        report("RPC seq=$sequence request=$requestId method=$label ok=${result.isSuccess} elapsedMs=${(System.nanoTime()-started)/1000000}")
        return response
    }
}
