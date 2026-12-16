package com.purequark.app.feature.extension.model

/** Authentication and update state belong to the installed package, never to store page JavaScript. */
internal data class ExtensionInstallMetadata(
    val provider: String? = null,
    val detailUrl: String? = null,
    val developerKeySha256: String? = null,
    val packageSha256: String? = null,
    val pendingApproval: Boolean = false,
    val lastCheck: Long = 0,
    val nextCheck: Long = 0,
    val failures: Int = 0,
    val updateError: String? = null,
    val event: String? = null,
    val previousVersion: String? = null,
)
