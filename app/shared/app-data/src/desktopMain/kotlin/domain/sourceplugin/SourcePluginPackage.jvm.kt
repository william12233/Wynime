package com.wynime.app.domain.sourceplugin

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.ZipInputStream
import kotlinx.io.files.Path
import com.wynime.utils.io.SystemPath
import com.wynime.utils.io.absolutePath
import com.wynime.utils.io.copyTo
import com.wynime.utils.io.createDirectories
import com.wynime.utils.io.inSystem
import com.wynime.utils.io.resolve

actual fun extractSourcePluginPackage(
    archive: SystemPath,
    format: SourcePluginArtifactFormat,
    destination: SystemPath,
): SystemPath {
    destination.createDirectories()
    return when (format) {
        SourcePluginArtifactFormat.JAR -> {
            val target = destination.resolve("plugin.jar")
            archive.copyTo(target)
            target
        }

        SourcePluginArtifactFormat.ZIP -> extractZip(archive, destination)
    }
}

actual fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes)
    .joinToString("") { byte -> "%02x".format(byte) }

private fun extractZip(archive: SystemPath, destination: SystemPath): SystemPath {
    val destinationFile = File(destination.absolutePath).canonicalFile
    destinationFile.mkdirs()
    var artifact: File? = null
    var entryCount = 0
    var totalBytes = 0L
    ZipInputStream(FileInputStream(File(archive.absolutePath))).use { input ->
        while (true) {
            val entry = input.nextEntry ?: break
            entryCount++
            require(entryCount <= SourcePluginLimits.MAX_ZIP_ENTRIES) {
                "Plugin archive has too many entries"
            }
            val entryName = entry.name.replace('\\', '/')
            require(entryName.isNotBlank() && !entryName.startsWith('/') && !entryName.contains(':')) {
                "Unsafe plugin archive entry: ${entry.name}"
            }
            val target = File(destinationFile, entryName).canonicalFile
            require(target.path == destinationFile.path || target.path.startsWith(destinationFile.path + File.separator)) {
                "Plugin archive entry escapes destination: ${entry.name}"
            }
            if (entry.isDirectory) {
                target.mkdirs()
            } else {
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var entryBytes = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        entryBytes += count
                        totalBytes += count
                        require(entryBytes <= SourcePluginLimits.MAX_ZIP_ENTRY_BYTES &&
                            totalBytes <= SourcePluginLimits.MAX_ZIP_TOTAL_BYTES) {
                            "Plugin archive exceeds extracted size limit"
                        }
                        output.write(buffer, 0, count)
                    }
                }
                if (target.name.lowercase() in LOADABLE_ARTIFACT_NAMES) artifact = target
            }
            input.closeEntry()
        }
    }
    return requireNotNull(artifact) {
        "Plugin package must contain plugin.jar, plugin.dex, or plugin.apk"
    }.let { file ->
        Path(file.path).inSystem
    }
}

private val LOADABLE_ARTIFACT_NAMES = setOf("plugin.jar", "plugin.dex", "plugin.apk")

actual fun verifyEcdsaP256Sha256(
    publicKeySpkiBase64: String,
    message: ByteArray,
    signatureDer: ByteArray,
): Boolean = runCatching {
    val keyBytes = java.util.Base64.getDecoder().decode(publicKeySpkiBase64)
    val publicKey = KeyFactory.getInstance("EC")
        .generatePublic(X509EncodedKeySpec(keyBytes))
    Signature.getInstance("SHA256withECDSA").run {
        initVerify(publicKey)
        update(message)
        verify(signatureDer)
    }
}.getOrDefault(false)

actual fun preparePluginPackageForDeletion(root: SystemPath) {
    File(root.absolutePath).walkBottomUp().forEach { it.setWritable(true, false) }
}
