package com.wynime.app.ui.mature

import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.wynime.app.ui.foundation.decodeImageBitmap
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private val sourceCovers = object : LruCache<String, ImageBitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
}

internal actual suspend fun loadEncryptedCover(
    url: String,
    key: ByteArray,
    iv: ByteArray,
): ImageBitmap? = withContext(Dispatchers.IO) {
    sourceCovers.get(url)?.let { return@withContext it }
    runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        val encrypted = try {
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        decodeImageBitmap(cipher.doFinal(encrypted))
    }.getOrNull()?.also { sourceCovers.put(url, it) }
}
