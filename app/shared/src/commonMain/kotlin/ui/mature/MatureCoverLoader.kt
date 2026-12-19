package com.wynime.app.ui.mature

import androidx.compose.ui.graphics.ImageBitmap

/**
 * Fetches an AES-CBC encrypted cover, decrypts it with the plugin-declared
 * key/IV (raw bytes) and decodes it. Returns null on any failure; the card
 * shows its placeholder instead.
 */
internal expect suspend fun loadEncryptedCover(
    url: String,
    key: ByteArray,
    iv: ByteArray,
): ImageBitmap?
