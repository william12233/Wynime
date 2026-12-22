package com.wynime.app.data.persistent

import com.sun.jna.platform.win32.Crypt32Util
import com.wynime.app.platform.Context

internal actual fun Context.createTokenCipher(storageName: String): TokenCipher =
    DpapiTokenCipher(storageName)

/**
 * Windows DPAPI (user scope) via JNA Crypt32. The storage name is passed
 * as optional entropy, so staging and production blobs cannot decrypt each
 * other and a blob copied to another Windows user/machine is useless.
 *
 * Non-Windows desktop has no backend: operations throw
 * [TokenCipherUnavailableException] rather than storing plaintext. The JNA
 * class is only touched after the OS check, so constructing this cipher on
 * other platforms does not load native code.
 */
private class DpapiTokenCipher(
    storageName: String,
) : TokenCipher {
    private val entropy = "wynime.tokenCipher.$storageName".encodeToByteArray()
    private val isWindows: Boolean =
        System.getProperty("os.name")?.lowercase()?.contains("win") == true

    override fun encrypt(plaintext: ByteArray): ByteArray {
        checkAvailable()
        return try {
            Crypt32Util.cryptProtectData(plaintext, entropy, CRYPTPROTECT_UI_FORBIDDEN, DESCRIPTION, null)
        } catch (e: Exception) {
            throw TokenCipherException("Failed to encrypt token store", e)
        }
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        checkAvailable()
        return try {
            Crypt32Util.cryptUnprotectData(ciphertext, entropy, CRYPTPROTECT_UI_FORBIDDEN, null)
        } catch (e: Exception) {
            throw TokenCipherException("Failed to decrypt token store", e)
        }
    }

    private fun checkAvailable() {
        if (!isWindows) {
            throw TokenCipherUnavailableException(
                "Token encryption requires Windows DPAPI; refusing to store tokens in plaintext",
            )
        }
    }

    private companion object {
        // CRYPTPROTECT_UI_FORBIDDEN: never prompt, so the startup read
        // cannot block on UI. User scope is the default (the
        // CRYPTPROTECT_LOCAL_MACHINE flag is not set).
        const val CRYPTPROTECT_UI_FORBIDDEN = 0x1
        const val DESCRIPTION = "Wynime auth session"
    }
}
