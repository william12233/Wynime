package com.wynime.source.plugin.api

// Compile-only API 3 interface for plugins that must also load on API 3 hosts.
interface SourcePlugin : AutoCloseable {
    val metadata: SourcePluginMetadata

    suspend fun checkConnection(): SourceConnectionStatus

    suspend fun search(request: SourceSearchRequest): List<SourceSubject>

    suspend fun getSubject(subjectId: String): SourceSubjectDetails

    suspend fun resolve(request: SourceResolveRequest): ResolvedMedia

    fun matchWebResource(url: String): SourceWebResourceMatch = SourceWebResourceMatch.Continue

    override fun close()
}
