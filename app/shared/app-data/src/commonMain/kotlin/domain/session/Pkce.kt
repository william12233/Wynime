package com.wynime.app.domain.session

/**
 * PKCE (RFC 7636, S256) for broker ticket flows.
 *
 * The challenge is sent when the flow starts; the verifier never leaves the
 * device until ticket exchange / link completion, where the broker checks
 * `base64url(SHA-256(verifier)) == challenge`. A leaked ticket or callback
 * URL alone therefore cannot be redeemed by another client.
 */
data class PkcePair(
    val codeVerifier: String,
    val codeChallenge: String,
)

object Pkce {
    const val METHOD = "S256"

    /** 32 random bytes -> 43-char verifier, the RFC 7636 minimum length. */
    fun generate(randomBytes: (Int) -> ByteArray = ::secureRandomBytes): PkcePair {
        val verifier = base64UrlEncode(randomBytes(32))
        return PkcePair(codeVerifier = verifier, codeChallenge = challengeFor(verifier))
    }

    fun challengeFor(codeVerifier: String): String =
        base64UrlEncode(sha256Digest(codeVerifier.encodeToByteArray()))

    internal fun base64UrlEncode(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        return buildString((bytes.size + 2) / 3 * 4) {
            var index = 0
            while (index + 3 <= bytes.size) {
                val value = (bytes[index].toInt() and 0xff shl 16) or
                    (bytes[index + 1].toInt() and 0xff shl 8) or
                    (bytes[index + 2].toInt() and 0xff)
                append(alphabet[value shr 18 and 0x3f])
                append(alphabet[value shr 12 and 0x3f])
                append(alphabet[value shr 6 and 0x3f])
                append(alphabet[value and 0x3f])
                index += 3
            }
            when (bytes.size - index) {
                1 -> {
                    val value = bytes[index].toInt() and 0xff shl 16
                    append(alphabet[value shr 18 and 0x3f])
                    append(alphabet[value shr 12 and 0x3f])
                }
                2 -> {
                    val value = (bytes[index].toInt() and 0xff shl 16) or
                        (bytes[index + 1].toInt() and 0xff shl 8)
                    append(alphabet[value shr 18 and 0x3f])
                    append(alphabet[value shr 12 and 0x3f])
                    append(alphabet[value shr 6 and 0x3f])
                }
            }
        }
    }
}

internal expect fun secureRandomBytes(size: Int): ByteArray

internal expect fun sha256Digest(bytes: ByteArray): ByteArray

/** Human-readable name of this device, e.g. phone model or computer name. */
internal expect fun currentDeviceDisplayName(): String
