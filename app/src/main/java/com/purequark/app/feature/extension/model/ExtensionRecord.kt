package com.purequark.app.feature.extension.model

internal enum class HostAccess { ON_CLICK, ON_SITE, ALL_SITES }

internal data class ExtensionMetadata(
    val name: String,
    val description: String,
    val defaultLocale: String = "",
    val messages: Map<String, Map<String, String>> = emptyMap(),
    val backgrounds: List<String> = emptyList(),
    val incognitoAllowed: Boolean = true,
    val homepage: String? = null,
)

internal data class ExtensionRecord(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val bytes: Long,
    val permissions: List<String>,
    val hosts: List<String>,
    val action: String?,
    val options: String?,
    val iconData: String? = null,
    val pinned: Boolean = false,
    val access: HostAccess = HostAccess.ON_CLICK,
    val sites: Set<String> = emptySet(),
    val metadata: ExtensionMetadata? = null,
    val source: String = "local",
    val packageGeneration: String? = null,
    val enabled: Boolean = false,
    val userScriptsAllowed: Boolean = false,
    val install: ExtensionInstallMetadata? = null,
)

internal data class ExtensionUiState(
    val loading: Boolean = true,
    val menuPinned: Boolean = true,
    val developerMode: Boolean = false,
    val blockedSites: Set<String> = emptySet(),
    val extensions: List<ExtensionRecord> = emptyList(),
    val error: String? = null,
)
