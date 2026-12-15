package com.purequark.app.feature.extension.metadata

import com.purequark.app.feature.extension.model.ExtensionRecord
import java.util.Locale

/** Extension message catalogs are separate from the manager's own UI strings. */
internal object ExtensionLocaleResolver {
    private val reference = Regex("__MSG_([A-Za-z0-9_@]+)__", RegexOption.IGNORE_CASE)

    fun resolve(record: ExtensionRecord, locales: List<Locale>): ExtensionRecord {
        val metadata = record.metadata ?: return record
        val catalogs = candidates(locales, metadata.defaultLocale).mapNotNull { candidate ->
            metadata.messages.entries.firstOrNull { it.key.equals(candidate, ignoreCase = true) }?.value
        }
        fun text(value: String): String = reference.replace(value) { match ->
            catalogs.firstNotNullOfOrNull { catalog ->
                catalog.entries.firstOrNull { it.key.equals(match.groupValues[1], ignoreCase = true) }?.value
            } ?: match.value
        }
        return record.copy(name = text(metadata.name).take(300), description = text(metadata.description).take(4000))
    }

    fun candidates(locales: List<Locale>, fallback: String): List<String> = buildList {
        for (locale in locales) {
            val language = locale.language.lowercase(Locale.ROOT)
            if (language.isBlank()) continue
            if (language == "zh") {
                when {
                    locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO") -> add("zh_TW")
                    locale.script == "Hans" || locale.country in setOf("CN", "SG") -> add("zh_CN")
                }
            }
            if (locale.country.isNotBlank()) add(language + "_" + locale.country)
            add(language)
        }
        if (fallback.matches(Regex("[A-Za-z0-9_@-]+"))) add(fallback)
    }.distinct()

    /** Keep only metadata translations, not the extension's entire message database. */
    fun keys(name: String, description: String): Set<String> =
        reference.findAll("$name $description").map { it.groupValues[1].lowercase(Locale.ROOT) }.toSet()
}
