package com.wynime.datasources.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import com.wynime.datasources.api.source.MediaFetchRequest
import kotlin.time.Clock

@Serializable
data class MediaCacheMetadata(

    val subjectId: String,

    val episodeId: String,

    val subjectNameCN: String? = null,

    val subjectNames: List<String>,

    val episodeSort: EpisodeSort,

    val episodeEp: EpisodeSort? = episodeSort,

    val episodeName: String,

    val creationTime: Long = Clock.System.now().toEpochMilliseconds(),

    val autoCached: Boolean = false,

    /**
     * 成熟模式快取標記。快取頁只列當前模式的項目：
     * 一般模式只顯示 mature=false，成熟模式只顯示 mature=true。
     * 舊快取紀錄沒有此欄位，預設為一般模式。
     */
    val mature: Boolean = false,

    @Transient @Suppress("unused") private val _primaryConstructorMarker: Byte = 0,
) {
    constructor(
        request: MediaFetchRequest,
        autoCached: Boolean = false,
        mature: Boolean = false,
    ) : this(
        subjectId = request.subjectId,
        episodeId = request.episodeId,
        subjectNameCN = request.subjectNameCN,
        subjectNames = request.subjectNames,
        episodeSort = request.episodeSort,
        episodeEp = request.episodeEp,
        episodeName = request.episodeName,
        creationTime = Clock.System.now().toEpochMilliseconds(),
        autoCached = autoCached,
        mature = mature,
    )
}