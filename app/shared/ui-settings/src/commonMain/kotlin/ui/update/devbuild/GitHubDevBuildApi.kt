package com.wynime.app.ui.update.devbuild

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.contentLength
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.io.DEFAULT_BUFFER_SIZE
import com.wynime.utils.io.SystemPath
import com.wynime.utils.io.bufferedSink
import com.wynime.utils.logging.info
import com.wynime.utils.logging.logger
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_dev_build_redirect_no_location
import com.wynime.app.ui.lang.settings_dev_build_server_redirect_no_location
import com.wynime.app.ui.lang.settings_dev_build_too_many_redirects
import org.jetbrains.compose.resources.getString

class GitHubDevBuildApi(
    private val client: HttpClient,

    val repository: String = DEFAULT_REPOSITORY,
    private val branch: String = DEFAULT_BRANCH,
    private val workflowFileName: String = DEFAULT_WORKFLOW_FILE_NAME,
    private val apiBaseUrl: String = "https://api.github.com",
) {

    suspend fun listCommits(token: String?, perPage: Int = 30): List<GitHubCommit> {
        val text = getText(token, "$apiBaseUrl/repos/$repository/commits") {
            parameter("sha", branch)
            parameter("per_page", perPage)
        }
        return json.decodeFromString(ListSerializer(GitHubCommit.serializer()), text)
    }

    suspend fun getCommit(token: String?, ref: String): GitHubCommit {
        val text = getText(token, "$apiBaseUrl/repos/$repository/commits/$ref") {}
        return json.decodeFromString(GitHubCommit.serializer(), text)
    }

    suspend fun getPullRequest(token: String?, number: Int): GitHubPullRequest {
        val text = getText(token, "$apiBaseUrl/repos/$repository/pulls/$number") {}
        return json.decodeFromString(GitHubPullRequest.serializer(), text)
    }

    suspend fun listWorkflowRuns(token: String?, perPage: Int = 50): List<GitHubWorkflowRun> {
        val text = getText(token, "$apiBaseUrl/repos/$repository/actions/workflows/$workflowFileName/runs") {
            parameter("branch", branch)
            parameter("event", "push")
            parameter("per_page", perPage)
        }
        return json.decodeFromString(WorkflowRunsResponse.serializer(), text).workflowRuns
    }

    suspend fun listWorkflowRunsForCommit(token: String?, sha: String, perPage: Int = 20): List<GitHubWorkflowRun> {
        val text = getText(token, "$apiBaseUrl/repos/$repository/actions/workflows/$workflowFileName/runs") {
            parameter("head_sha", sha)
            parameter("per_page", perPage)
        }
        return json.decodeFromString(WorkflowRunsResponse.serializer(), text).workflowRuns
    }

    suspend fun getWorkflowRun(token: String?, runId: Long): GitHubWorkflowRun {
        val text = getText(token, "$apiBaseUrl/repos/$repository/actions/runs/$runId") {}
        return json.decodeFromString(GitHubWorkflowRun.serializer(), text)
    }

    suspend fun listRunArtifacts(token: String?, runId: Long, perPage: Int = 100): List<GitHubArtifact> {
        val text = getText(token, "$apiBaseUrl/repos/$repository/actions/runs/$runId/artifacts") {
            parameter("per_page", perPage)
        }
        return json.decodeFromString(ArtifactsResponse.serializer(), text).artifacts
    }

    suspend fun getArtifact(token: String?, artifactId: Long): GitHubArtifact {
        val text = getText(token, "$apiBaseUrl/repos/$repository/actions/artifacts/$artifactId") {}
        return json.decodeFromString(GitHubArtifact.serializer(), text)
    }

    suspend fun listArtifacts(token: String?, name: String, perPage: Int = 100): List<GitHubArtifact> {
        val text = getText(token, "$apiBaseUrl/repos/$repository/actions/artifacts") {
            parameter("name", name)
            parameter("per_page", perPage)
        }
        return json.decodeFromString(ArtifactsResponse.serializer(), text).artifacts
    }

    suspend fun resolveArtifactDownloadUrl(token: String, archiveDownloadUrl: String): String {
        val response = client.get(archiveDownloadUrl) {
            configureApiRequest(token)
        }
        if (response.status.value in 300..399) {
            return response.headers[HttpHeaders.Location]
                ?: throw GitHubApiException(response.status, getString(Lang.settings_dev_build_redirect_no_location))
        }
        throw response.toApiException()
    }

    suspend fun downloadFile(
        url: String,
        target: SystemPath,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> },
    ) {
        var currentUrl = url
        var redirects = 0
        while (true) {
            val redirectedTo = downloadFileOnce(currentUrl, target, onProgress) ?: return
            if (++redirects > MAX_DOWNLOAD_REDIRECTS) {
                throw GitHubApiException(HttpStatusCode.Found, getString(Lang.settings_dev_build_too_many_redirects, url))
            }
            currentUrl = resolveRedirect(currentUrl, redirectedTo)
        }
    }

    private fun resolveRedirect(base: String, location: String): String {
        if (ABSOLUTE_URL_REGEX.containsMatchIn(location)) return location
        return URLBuilder(base).apply {
            parameters.clear()
            fragment = ""
            takeFrom(location)
        }.buildString()
    }

    private suspend fun downloadFileOnce(
        url: String,
        target: SystemPath,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): String? {
        return client.prepareGet(url) {
            timeout {
                requestTimeoutMillis = DOWNLOAD_TIMEOUT_MILLIS
            }
        }.execute { response ->
            if (response.status.value in 300..399) {
                return@execute response.headers[HttpHeaders.Location]
                    ?: throw GitHubApiException(response.status, getString(Lang.settings_dev_build_server_redirect_no_location))
            }
            if (!response.status.isSuccess()) {
                throw response.toApiException()
            }
            val total = response.contentLength()
            logger.info { "Downloading dev build package, total=$total, target=$target" }
            val channel = response.bodyAsChannel()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var downloaded = 0L
            var lastReported = 0L
            withContext(Dispatchers.IO_) {
                target.bufferedSink().use { sink ->
                    while (true) {
                        val read = channel.readAvailable(buffer)
                        if (read == -1) break
                        sink.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= PROGRESS_REPORT_INTERVAL_BYTES) {
                            lastReported = downloaded
                            onProgress(downloaded, total)
                        }
                    }
                }
            }
            onProgress(downloaded, total ?: downloaded)
            null
        }
    }

    private suspend fun getText(
        token: String?,
        url: String,
        block: HttpRequestBuilder.() -> Unit,
    ): String {
        val response = client.get(url) {
            configureApiRequest(token)
            block()
        }
        if (!response.status.isSuccess()) {
            throw response.toApiException()
        }
        return response.bodyAsText()
    }

    private fun HttpRequestBuilder.configureApiRequest(token: String?) {
        header(HttpHeaders.Accept, "application/vnd.github+json")
        header("X-GitHub-Api-Version", "2022-11-28")
        if (!token.isNullOrBlank()) {
            header(HttpHeaders.Authorization, "Bearer ${token.trim()}")
        }
    }

    private suspend fun HttpResponse.toApiException(): GitHubApiException {
        val body = runCatching { bodyAsText() }.getOrDefault("")
        val message = runCatching {
            json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.content
        }.getOrNull()
        val rateLimitRemaining = headers["x-ratelimit-remaining"]
        val isRateLimited = status == HttpStatusCode.TooManyRequests ||
                (status == HttpStatusCode.Forbidden && rateLimitRemaining == "0")
        return GitHubApiException(
            status = status,
            message = message ?: body.take(200).ifBlank { status.toString() },
            isRateLimited = isRateLimited,
        )
    }

    private fun HttpStatusCode.isSuccess(): Boolean = value in 200..299

    companion object {
        const val DEFAULT_REPOSITORY = "william12233/Wynime"
        const val DEFAULT_BRANCH = "main"
        const val DEFAULT_WORKFLOW_FILE_NAME = "build.yml"

        private const val DOWNLOAD_TIMEOUT_MILLIS = 1_000_000L
        private const val MAX_DOWNLOAD_REDIRECTS = 5
        private val ABSOLUTE_URL_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://""")
        private const val PROGRESS_REPORT_INTERVAL_BYTES = 512 * 1024L

        private val logger = logger<GitHubDevBuildApi>()
        private val json = Json {
            ignoreUnknownKeys = true
        }
    }
}

class GitHubApiException(
    val status: HttpStatusCode,
    message: String,
    val isRateLimited: Boolean = false,
) : Exception("GitHub API ${status.value}: $message") {
    val isUnauthorized: Boolean get() = status == HttpStatusCode.Unauthorized
    val isNotFound: Boolean get() = status == HttpStatusCode.NotFound
}

@Serializable
data class GitHubCommit(
    val sha: String,
    val commit: Detail,
    @SerialName("html_url") val htmlUrl: String = "",
    val author: User? = null,
) {
    @Serializable
    data class Detail(
        val message: String = "",
        val author: Person? = null,
        val committer: Person? = null,
    )

    @Serializable
    data class Person(
        val name: String = "",

        val date: String = "",
    )

    @Serializable
    data class User(
        val login: String = "",
    )
}

@Serializable
data class GitHubWorkflowRun(
    val id: Long,
    @SerialName("head_sha") val headSha: String,
    @SerialName("head_branch") val headBranch: String? = null,

    val status: String? = null,

    val conclusion: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("run_attempt") val runAttempt: Int = 1,
)

@Serializable
data class GitHubPullRequest(
    val number: Int,
    val title: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val head: Head,
) {
    @Serializable
    data class Head(
        val sha: String,
        val ref: String = "",

        val repo: Repo? = null,
    )

    @Serializable
    data class Repo(
        @SerialName("full_name") val fullName: String = "",
    )
}

@Serializable
private data class WorkflowRunsResponse(
    @SerialName("workflow_runs") val workflowRuns: List<GitHubWorkflowRun> = emptyList(),
)

@Serializable
data class GitHubArtifact(
    val id: Long,
    val name: String,
    @SerialName("size_in_bytes") val sizeInBytes: Long = 0,
    @SerialName("archive_download_url") val archiveDownloadUrl: String,
    val expired: Boolean = false,
    @SerialName("workflow_run") val workflowRun: Run? = null,
) {
    @Serializable
    data class Run(
        val id: Long,
        @SerialName("head_sha") val headSha: String,
        @SerialName("head_branch") val headBranch: String? = null,
    )
}

@Serializable
private data class ArtifactsResponse(
    val artifacts: List<GitHubArtifact> = emptyList(),
)
