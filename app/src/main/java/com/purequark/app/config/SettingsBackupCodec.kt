package com.purequark.app.config

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal object SettingsBackupCodec {
    private const val FORMAT = "PureQuark.settings"
    private const val VERSION = 1
    private const val MAX_BYTES = 1024 * 1024
    data class Preview(val source: String, val values: Map<String, Any>, val skipped: Int)
    fun write(values: Map<String, Any>, moduleVersion: String, output: OutputStream) {
        require(values.keys.all { it in ModuleSettings.ALL_KEYS })
        val encoded = JSONObject()
        values.forEach { (key, value) ->
            validate(key, value)
            encoded.put(key, JSONObject().put("type", if (value is String) "string" else "boolean").put("value", value))
        }
        val doc = JSONObject().put("format", FORMAT).put("version", VERSION)
            .put("sourcePackage", "com.quark.browser").put("moduleVersion", moduleVersion)
            .put("exportedAt", System.currentTimeMillis()).put("scope", JSONArray(values.keys.sorted()))
            .put("values", encoded)
        output.write(doc.toString(2).toByteArray(Charsets.UTF_8))
    }
    fun read(input: InputStream): Preview {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(bytes.size() + n <= MAX_BYTES) { "备份文件不能超过 1 MiB" }
            bytes.write(buffer,0,n)
        }
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        require('\u0000' !in text)
        val tokener = JSONTokener(text)
        val root = tokener.nextValue() as? JSONObject ?: error("不是模块设置备份")
        require(tokener.nextClean() == '\u0000')
        require(root.get("format") == FORMAT && root.get("version") == VERSION)
        val source = root.getString("sourcePackage")
        require(source == "com.quark.browser") { "不支持此备份来源" }
        val scope = linkedSetOf<String>()
        val names = root.getJSONArray("scope")
        repeat(names.length()) { i -> val key = names.get(i); require(key is String && scope.add(key)) }
        val entries = root.getJSONObject("values")
        val values = linkedMapOf<String,Any>()
        entries.keys().forEach { key ->
            require(key in scope)
            if (key in ModuleSettings.ALL_KEYS) {
                val item = entries.getJSONObject(key)
                val value = item.get("value")
                require(item.get("type") == if (key in ModuleSettings.STRING_KEYS) "string" else "boolean")
                validate(key,value)
                values[key] = value
            }
        }
        return Preview(source,values,scope.count { it !in ModuleSettings.ALL_KEYS })
    }
    private fun validate(key: String, value: Any) {
        require(ModuleSettings.validValue(key, value)) {
            "设置值类型或范围不正确"
        }
    }
}
