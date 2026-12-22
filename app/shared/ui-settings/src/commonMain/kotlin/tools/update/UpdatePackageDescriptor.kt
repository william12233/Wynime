package com.wynime.app.tools.update

import com.wynime.utils.io.SystemPath

data class UpdatePackageDescriptor(
    val version: String,
    val filename: String,
    val downloadUrl: String,
    val abi: String? = null,
    /** Lowercase hex SHA-256 from the GitHub release asset digest, if any. */
    val sha256: String? = null,
    /** Release asset size in bytes from the GitHub API, if any. */
    val sizeBytes: Long? = null,
)

data class PendingInstallation(
    val file: SystemPath,
    val descriptor: UpdatePackageDescriptor?,
)
