package com.wynime.app.domain.session

import java.security.MessageDigest
import java.security.SecureRandom

internal actual fun secureRandomBytes(size: Int): ByteArray =
    ByteArray(size).also { SecureRandom().nextBytes(it) }

internal actual fun sha256Digest(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(bytes)
