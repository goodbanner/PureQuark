package com.purequark.app.feature.extension.install

/** Chromium extension versions have one to four unsigned 16-bit numeric components. */
internal class ExtensionVersion private constructor(private val parts: List<Int>) : Comparable<ExtensionVersion> {
    override fun compareTo(other: ExtensionVersion): Int {
        for (index in 0..3) {
            val difference = (parts.getOrNull(index) ?: 0).compareTo(other.parts.getOrNull(index) ?: 0)
            if (difference != 0) return difference
        }
        return 0
    }

    override fun equals(other: Any?): Boolean = other is ExtensionVersion && compareTo(other) == 0
    override fun hashCode(): Int = parts.hashCode()
    override fun toString(): String = parts.joinToString(".")

    companion object {
        val ZERO: ExtensionVersion = ExtensionVersion(listOf(0))

        fun parse(value: String): ExtensionVersion {
            require(value.length in 1..23 && value.matches(Regex("[0-9]+(?:\\.[0-9]+){0,3}"))) {
                "扩展版本格式无效"
            }
            val components = value.split('.').map {
                require(it.length <= 5 && (it.length == 1 || it[0] != '0')) { "扩展版本字段无效" }
                requireNotNull(it.toIntOrNull()?.takeIf { number -> number in 0..65535 }) { "扩展版本字段超出范围" }
            }.toMutableList()
            while (components.size > 1 && components.last() == 0) components.removeAt(components.lastIndex)
            return ExtensionVersion(components)
        }
    }
}
