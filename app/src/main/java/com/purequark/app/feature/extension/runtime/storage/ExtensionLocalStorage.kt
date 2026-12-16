package com.purequark.app.feature.extension.runtime.storage

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Serialized per-extension local storage. No access to host preferences, cookies or sync data. */
internal class ExtensionLocalStorage(private val directory: File, private val id: String) {
    init { require(id.matches(Regex("[a-p]{32}"))) }
    private val file = File(directory, "$id.json")

    private val lock = locks.getOrPut(file.absolutePath) { Any() }

    fun dispatch(method: String, argument: Any?): Any = synchronized(lock) {
        val value = if (file.isFile) JSONObject(file.readText()) else JSONObject()
        val result = JSONObject()
        when (method) {
            "getKeys" -> return@synchronized JSONArray(value.keys().asSequence().toList())
            "get" -> when (argument) {
                null, JSONObject.NULL -> value.keys().forEach { result.put(it, value.get(it)) }
                is String -> if (value.has(argument)) result.put(argument, value.get(argument))
                is JSONArray -> (0 until argument.length()).forEach { index ->
                    val key = argument.getString(index); if (value.has(key)) result.put(key, value.get(key))
                }
                is JSONObject -> argument.keys().forEach { key -> result.put(key, value.opt(key) ?: argument.get(key)) }
                else -> error("Invalid storage keys")
            }
            "set", "remove", "clear" -> {
                val before = JSONObject(value.toString())
                when (method) {
                    "set" -> (argument as? JSONObject ?: throw IllegalArgumentException("Invalid storage values")).let { input ->
                        input.keys().forEach { value.put(it, input.get(it)) }
                    }
                    "remove" -> {
                        val keys = if (argument is String) listOf(argument) else (argument as? JSONArray)?.let { array ->
                            (0 until array.length()).map(array::getString)
                        } ?: throw IllegalArgumentException("Invalid storage keys")
                        keys.forEach(value::remove)
                    }
                    else -> value.keys().asSequence().toList().forEach(value::remove)
                }
                val keys = (before.keys().asSequence() + value.keys().asSequence()).toSet()
                keys.forEach { key ->
                    if (before.has(key) != value.has(key) ||
                        before.opt(key)?.toString() != value.opt(key)?.toString() ||
                        before.opt(key)?.javaClass != value.opt(key)?.javaClass) {
                        result.put(key, JSONObject().apply {
                            if (before.has(key)) put("oldValue", before.get(key))
                            if (value.has(key)) put("newValue", value.get(key))
                        })
                    }
                }
                val bytes = value.toString().toByteArray()
                check(bytes.size <= 10 * 1024 * 1024) { "storage.local quota exceeded" }
                check(directory.isDirectory || directory.mkdirs())
                val pending = File(directory, "$id.pending")
                try {
                    java.io.FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
                    java.nio.file.Files.move(pending.toPath(),file.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                } finally { pending.delete() }
            }
            "getBytesInUse" -> {
                val keys = when (argument) {
                    null, JSONObject.NULL -> value.keys().asSequence().toList()
                    is String -> listOf(argument)
                    is JSONArray -> (0 until argument.length()).map(argument::getString)
                    else -> error("Invalid storage keys")
                }
                var total = 0
                for (key in keys.filter(value::has)) total += key.toByteArray().size +
                    JSONArray().put(value.get(key)).toString().removePrefix("[").removeSuffix("]").toByteArray().size
                return@synchronized total
            }
            else -> error("Unsupported storage method")
        }
        result
    }

    fun reopened(): ExtensionLocalStorage = ExtensionLocalStorage(directory, id)

    private companion object {
        val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    }
}
