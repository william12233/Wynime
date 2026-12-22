package com.wynime.app.tools.update

import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.ContentType
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import com.wynime.datasources.api.topic.FileSize.Companion.bytes
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.coroutines.cancellableCoroutineScope
import com.wynime.utils.io.DEFAULT_BUFFER_SIZE
import com.wynime.utils.io.DigestAlgorithm
import com.wynime.utils.io.SystemPath
import com.wynime.utils.io.absolutePath
import com.wynime.utils.io.bufferedSink
import com.wynime.utils.io.bufferedSource
import com.wynime.utils.io.delete
import com.wynime.utils.io.exists
import com.wynime.utils.io.length
import com.wynime.utils.io.moveTo
import com.wynime.utils.io.name
import com.wynime.utils.io.readAndDigest
import com.wynime.utils.io.resolve
import com.wynime.utils.io.resolveSibling
import com.wynime.utils.ktor.ScopedHttpClient
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

interface FileDownloader {

    val progress: Flow<Float>
    val state: StateFlow<FileDownloaderState>

    /**
     * Reuses an already-downloaded [file]. When [expectedSha256] is given the
     * file is verified against it (and [expectedSize] when given) before it
     * may be reported as checked; a mismatch refuses reuse. Callers that
     * cannot supply a digest must pass `checked = false` explicitly, and
     * unchecked files must not be installed.
     */
    fun reuse(
        file: SystemPath,
        url: String,
        checked: Boolean = false,
        expectedSha256: String? = null,
        expectedSize: Long? = null,
    ): Boolean = false

    /**
     * Downloads from the first working URL in [alternativeUrls].
     *
     * Verification is fail-closed: when [expectedSha256] is given, every
     * candidate (pre-existing file and each downloaded copy) must match it
     * (and [expectedSize] when given); a mismatch deletes the copy and tries
     * the next URL, and if no URL yields a matching file the download fails.
     * Without [expectedSha256] the result is reported with `checked = false`
     * and must not be installed; update flows must refuse to download at all
     * when no digest is available.
     */
    suspend fun download(
        alternativeUrls: List<String>,
        filenameProvider: (url: String) -> String = { it.substringAfterLast("/", "") },
        saveDir: SystemPath,
        expectedSha256: String? = null,
        expectedSize: Long? = null,
    ): SystemPath?
}

sealed class FileDownloaderState {

    data object Idle : FileDownloaderState()

    data object Downloading : FileDownloaderState()

    sealed class Completed : FileDownloaderState()

    data class Succeed(
        val url: String,
        val file: SystemPath,
        val checked: Boolean,
    ) : Completed()

    data class Cancelled(val throwable: CancellationException) : Completed()

    data class Failed(val throwable: Throwable) : Completed()
}

class DefaultFileDownloader(
    private val client: ScopedHttpClient,
) : FileDownloader {
    private companion object {
        private val logger = logger<DefaultFileDownloader>()
        private val SHA256_PATTERN = Regex("^[0-9a-f]{64}$")
        private const val DOWNLOAD_SOCKET_TIMEOUT_MILLIS = 30_000L
    }

    override val state = MutableStateFlow<FileDownloaderState>(FileDownloaderState.Idle)

    private val _progress = MutableStateFlow(0f)
    override val progress: Flow<Float> get() = _progress

    override fun reuse(
        file: SystemPath,
        url: String,
        checked: Boolean,
        expectedSha256: String?,
        expectedSize: Long?,
    ): Boolean {
        if (!file.exists() || file.length() <= 0) return false
        // Only a digest verified here counts as checked; a caller claiming
        // `checked` without a digest to verify against is not trusted.
        val verified = expectedSha256 != null && verifyFile(file, expectedSha256, expectedSize)
        if (expectedSha256 != null && !verified) {
            logger.info { "Refusing to reuse ${file.name}: SHA-256 verification failed" }
            return false
        }
        state.value = FileDownloaderState.Succeed(url, file, checked = verified)
        _progress.value = 1f
        return true
    }

    override suspend fun download(
        alternativeUrls: List<String>,
        filenameProvider: (url: String) -> String,
        saveDir: SystemPath,
        expectedSha256: String?,
        expectedSize: Long?,
    ): SystemPath? {
        require(alternativeUrls.isNotEmpty()) { "No URLs provided." }

        val expectedDigest = expectedSha256?.trim()?.lowercase()
        if (expectedDigest != null && !SHA256_PATTERN.matches(expectedDigest)) {
            // A malformed digest can never verify; fail closed instead of
            // downloading an unverifiable package.
            state.value = FileDownloaderState.Failed(
                IllegalArgumentException("Expected SHA-256 digest is malformed; refusing to download."),
            )
            return null
        }

        state.update {
            if (it != FileDownloaderState.Idle && it !is FileDownloaderState.Completed) {
                return null
            }
            FileDownloaderState.Downloading
        }

        _progress.value = 0f
        var lastFailure: Throwable? = null
        for (url in alternativeUrls) {
            try {
                val filename = filenameProvider(url)
                val targetFile = saveDir.resolve(filename)
                withContext(Dispatchers.IO_) {
                    targetFile.resolveSibling("${targetFile.name}.part").delete()
                }

                if (expectedDigest != null && targetFile.exists() && targetFile.length() > 0) {
                    if (verifyFile(targetFile, expectedDigest, expectedSize)) {
                        logger.info { "File $filename already exists and SHA-256 matches. Skipping download." }
                        state.value = FileDownloaderState.Succeed(url, targetFile, checked = true)
                        _progress.value = 1f
                        return targetFile
                    }
                    logger.info { "File $filename exists but SHA-256 mismatch. Deleting old file..." }
                    withContext(Dispatchers.IO_) { targetFile.delete() }
                }

                tryDownload(client, url, targetFile)

                if (expectedDigest != null && !verifyFile(targetFile, expectedDigest, expectedSize)) {
                    logger.info { "File $filename SHA-256 mismatch after download from $url. Deleting file..." }
                    withContext(Dispatchers.IO_) { targetFile.delete() }
                    throw IOException(
                        "Downloaded file $filename SHA-256 mismatch after download from $url.",
                    )
                }

                state.value = FileDownloaderState.Succeed(
                    url,
                    targetFile,
                    checked = expectedDigest != null,
                )
                return targetFile
            } catch (e: CancellationException) {
                state.value = FileDownloaderState.Cancelled(e)
                throw e
            } catch (e: Throwable) {
                // Includes SHA-256 mismatches: try the next alternative URL
                // instead of accepting or giving up on the first bad copy.
                lastFailure = e
                state.value = FileDownloaderState.Failed(e)
            }
        }

        state.value = FileDownloaderState.Failed(
            lastFailure ?: IllegalStateException("Download failed for all URLs."),
        )
        return null
    }

    @OptIn(ExperimentalStdlibApi::class)
    private fun verifyFile(file: SystemPath, expectedSha256: String, expectedSize: Long?): Boolean {
        val digest = expectedSha256.trim().lowercase()
        if (!SHA256_PATTERN.matches(digest)) return false
        if (!file.exists() || file.length() <= 0) return false
        if (expectedSize != null && expectedSize > 0 && file.length() != expectedSize) return false
        return computeLocalChecksum(file, DigestAlgorithm.SHA256) == digest
    }

    private suspend fun tryDownload(client: ScopedHttpClient, url: String, file: SystemPath) {
        val temporaryFile = file.resolveSibling("${file.name}.part")
        withContext(Dispatchers.IO_) {
            temporaryFile.delete()
        }

        try {
            cancellableCoroutineScope {
                logger.info { "Attempting download: $url" }
                try {
                    client.use {
                        prepareRequest(url) {
                            expectSuccess = true
                            configureReleaseAssetRequest(url)
                            timeout {
                                requestTimeoutMillis = 1_000_000
                                socketTimeoutMillis = DOWNLOAD_SOCKET_TIMEOUT_MILLIS
                            }
                        }.execute { resp ->
                            if (url.isGitHubReleaseAssetApiUrl() &&
                                resp.contentType()?.match(ContentType.Application.Json) == true
                            ) {
                                throw IOException("GitHub release asset endpoint returned JSON metadata instead of the binary")
                            }
                            val length = resp.contentLength()
                            logger.info { "Downloading $url to ${file.absolutePath}, length=${(length ?: 0).bytes}" }

                            val downloaded = object {
                                val value = atomic(0L)
                            }

                            val input = resp.bodyAsChannel()
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)

                            if (length != null && length > 0) {
                                this@cancellableCoroutineScope.launch {
                                    while (isActive) {
                                        delay(1.seconds)
                                        _progress.value = downloaded.value.value.toFloat() / length
                                    }
                                }
                            }

                            temporaryFile.bufferedSink().use { output ->
                                while (!input.isClosedForRead) {
                                    val read = input.readAvailable(buffer)
                                    if (read == -1) {
                                        break
                                    }
                                    downloaded.value.addAndGet(read.toLong())
                                    withContext(Dispatchers.IO_) {
                                        output.write(buffer, 0, read)
                                    }
                                }
                            }

                            if (length != null && downloaded.value.value != length) {
                                throw IOException(
                                    "Download ended early for $url: expected $length bytes, " +
                                        "received ${downloaded.value.value}",
                                )
                            }
                            _progress.value = 1f

                            logger.info { "Successfully downloaded: $url" }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logger.info(e) { "Failed to download $url" }
                    throw e
                } finally {
                    cancelScope()
                }
            }

            withContext(Dispatchers.IO_) {
                file.delete()
                temporaryFile.moveTo(file)
            }
        } finally {
            withContext(Dispatchers.IO_) {
                temporaryFile.delete()
            }
        }
    }

    private fun HttpRequestBuilder.configureReleaseAssetRequest(url: String) {
        if (url.isGitHubReleaseAssetApiUrl()) {
            header(HttpHeaders.Accept, "application/octet-stream")
        }
    }

    private fun String.isGitHubReleaseAssetApiUrl(): Boolean =
        startsWith("https://api.github.com/repos/") && contains("/releases/assets/")

    private fun computeLocalChecksum(file: SystemPath, algorithm: DigestAlgorithm): String {
        return file.bufferedSource().use {
            it.readAndDigest(algorithm).toHexString()
        }
    }
}
