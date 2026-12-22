package com.wynime.app.data.persistent

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.wynime.app.platform.Context
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal actual fun Context.createTokenCipher(storageName: String): TokenCipher =
    AndroidKeystoreTokenCipher(storageName)

/**
 * AES-256-GCM with a non-exportable Android Keystore key. The alias carries
 * the (staging-prefixed) storage name so staging and production sessions
 * use separate keys. The key is not bound to biometrics or lockscreen, so
 * the startup read never prompts and lockscreen changes do not invalidate
 * it. Stored payload layout: 12-byte IV || ciphertext+tag.
 */
private class AndroidKeystoreTokenCipher(
    storageName: String,
) : TokenCipher {
    private val alias = "wynime.tokenCipher.$storageName"

    @Synchronized
    override fun encrypt(plaintext: ByteArray): ByteArray {
        try {
            return encryptOnce(plaintext)
        } catch (e: TokenCipherException) {
            throw e
        } catch (e: Exception) {
            // Transient Keystore failures get one retry with a freshly
            // loaded keystore before giving up on the existing key.
            try {
                return encryptOnce(plaintext)
            } catch (retryFailure: Exception) {
                // Last resort: the existing key is unusable for writing
                // (e.g. corrupted entry). Regenerating lets future writes
                // succeed; the write that triggered this replaces the file
                // under the new key, and any older ciphertext that remains
                // simply fails decryption into a logged-out session.
                try {
                    deleteKey()
                    return encryptOnce(plaintext)
                } catch (regenFailure: Exception) {
                    throw TokenCipherException("Failed to encrypt token store", regenFailure)
                }
            }
        }
    }

    @Synchronized
    override fun decrypt(ciphertext: ByteArray): ByteArray {
        try {
            return decryptOnce(ciphertext)
        } catch (e: TokenCipherException) {
            throw e
        } catch (e: AEADBadTagException) {
            // Tampered ciphertext or wrong key: retrying cannot help, and
            // the key must not be regenerated here or a later successful
            // read would become impossible.
            throw TokenCipherException("Failed to decrypt token store", e)
        } catch (e: Exception) {
            try {
                return decryptOnce(ciphertext)
            } catch (retryFailure: Exception) {
                throw TokenCipherException("Failed to decrypt token store", retryFailure)
            }
        }
    }

    private fun encryptOnce(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        check(iv.size == IV_LENGTH_BYTES) { "Unexpected GCM IV length: ${iv.size}" }
        return iv + cipher.doFinal(plaintext)
    }

    private fun decryptOnce(ciphertext: ByteArray): ByteArray {
        if (ciphertext.size <= IV_LENGTH_BYTES) {
            throw TokenCipherException("Encrypted token payload too short")
        }
        val iv = ciphertext.copyOfRange(0, IV_LENGTH_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, existingKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        return cipher.doFinal(ciphertext, IV_LENGTH_BYTES, ciphertext.size - IV_LENGTH_BYTES)
    }

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey =
        loadKeyStore().getKey(alias, null) as? SecretKey
            ?: throw TokenCipherException("Token cipher key missing")

    private fun getOrCreateKey(): SecretKey {
        (loadKeyStore().getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun deleteKey() {
        loadKeyStore().deleteEntry(alias)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH_BYTES = 12
        const val TAG_LENGTH_BITS = 128
    }
}
