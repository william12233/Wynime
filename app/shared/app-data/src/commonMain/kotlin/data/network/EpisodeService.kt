package com.wynime.app.data.network

import io.ktor.client.plugins.*
import io.ktor.http.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import com.wynime.app.data.models.episode.EpisodeCollectionInfo
import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.repository.RepositoryRequestError
import com.wynime.app.data.repository.episode.toEpisodeCollectionInfo
import com.wynime.app.data.repository.subject.toEntity1
import com.wynime.datasources.api.EpisodeSort
import com.wynime.datasources.api.EpisodeType
import com.wynime.datasources.api.EpisodeType.*
import com.wynime.datasources.api.PackedDate
import com.wynime.datasources.api.paging.Paged
import com.wynime.datasources.api.topic.UnifiedCollectionType
import com.wynime.datasources.bangumi.models.BangumiEpType
import com.wynime.datasources.bangumi.models.BangumiEpisode
import com.wynime.datasources.bangumi.models.BangumiEpisodeDetail
import com.wynime.datasources.bangumi.models.BangumiPatchUserSubjectEpisodeCollectionRequest
import com.wynime.datasources.bangumi.models.BangumiUserEpisodeCollection
import com.wynime.datasources.bangumi.next.models.BangumiNextEpisode
import com.wynime.datasources.bangumi.next.models.BangumiNextEpisodeCollectionStatus
import com.wynime.datasources.bangumi.next.models.BangumiNextEpisodeType
import com.wynime.datasources.bangumi.processing.toCollectionType
import com.wynime.datasources.bangumi.processing.toEpisodeCollectionType
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import com.wynime.utils.platform.currentTimeMillis
import com.wynime.utils.serialization.BigNum
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

sealed interface EpisodeService {

    suspend fun getEpisodeInfosPaged(subjectId: Int, offset: Int): Paged<EpisodeInfo>

    suspend fun getEpisodeCollectionInfosPaged(
        subjectId: Int,
        offset: Int? = 0,
        limit: Int? = 100,
        episodeType: BangumiEpType? = null,
    ): Paged<EpisodeCollectionInfo>

    suspend fun getEpisodeInfoById(subjectId: Int, episodeId: Int): EpisodeInfo?

    suspend fun getEpisodeCollectionById(
        subjectId: Int,
        episodeId: Int,
        publicInfo: EpisodeInfo? = null,
    ): EpisodeCollectionInfo?

    suspend fun setEpisodeCollection(
        subjectId: Int,
        episodeId: List<Int>,
        type: UnifiedCollectionType,
    ): Boolean
}

class EpisodeServiceImpl(
    private val bangumiApi: BangumiApiProvider,
    private val ioDispatcher: CoroutineContext = Dispatchers.IO_,
) : EpisodeService {
    private val logger = logger<EpisodeServiceImpl>()

    override suspend fun getEpisodeCollectionInfosPaged(
        subjectId: Int,
        offset: Int?,
        limit: Int?,
        episodeType: BangumiEpType?,
    ): Paged<EpisodeCollectionInfo> {
        return withContext(ioDispatcher) {
            val page = loadPublicEpisodePage(subjectId, offset ?: 0, limit?.takeIf { it > 0 } ?: 100, episodeType)
            val collections = if (bangumiApi.hasAccessToken()) {
                loadUserEpisodeCollections(subjectId, episodeType)
            } else {
                emptyMap()
            }
            Paged(
                total = page.total,
                hasMore = page.hasMore,
                page = page.page.map { episode ->
                    collections[episode.id]?.toEpisodeCollectionInfo()
                        ?: episode.toEpisodeInfo().createNotCollected()
                },
            )
        }
    }

    override suspend fun getEpisodeInfosPaged(subjectId: Int, offset: Int): Paged<EpisodeInfo> =
        withContext(ioDispatcher) {
            val page = loadPublicEpisodePage(subjectId, offset, 100, episodeType = null, useAccessToken = false)
            Paged(page = page.page.map { it.toEpisodeInfo() }, total = page.total, hasMore = page.hasMore)
        }

    private suspend fun loadPublicEpisodePage(
        subjectId: Int,
        offset: Int,
        limit: Int,
        episodeType: BangumiEpType?,
        useAccessToken: Boolean = true,
    ): Paged<BangumiEpisode> {
        val result = bangumiApi.request(useAccessToken) {
            getEpisodes(subjectId = subjectId, type = episodeType, limit = limit, offset = offset)
        }
        val episodes = result.data.orEmpty()
        val responseOffset = result.offset ?: offset
        if (responseOffset != offset) {
            throw RepositoryRequestError("Bangumi 集數回傳 offset 不一致：要求 $offset，收到 $responseOffset")
        }
        val total = result.total
        if (total != null && (total < 0 || offset > total || episodes.size > total - offset)) {
            throw RepositoryRequestError("Bangumi 集數資料超過 total：offset=$offset，取得 ${episodes.size}，total=$total")
        }
        if (total != null && episodes.size < limit && episodes.size < total - offset) {
            throw RepositoryRequestError("Bangumi 集數分頁提前結束：offset=$offset，取得 ${episodes.size}，total=$total")
        }
        return Paged(
            total = total,
            hasMore = if (total != null) episodes.size < total - offset else episodes.size >= limit,
            page = episodes,
        )
    }

    override suspend fun getEpisodeInfoById(subjectId: Int, episodeId: Int): EpisodeInfo? = withContext(ioDispatcher) {
        val episode = try {
            bangumiApi.request(useAccessToken = false) { getEpisodeById(episodeId) }
        } catch (e: ClientRequestException) {
            if (e.response.status == HttpStatusCode.NotFound) return@withContext null
            throw e
        }
        if (episode.subjectId != subjectId || episode.id != episodeId) {
            throw RepositoryRequestError("Episode $episodeId does not belong to subject $subjectId")
        }
        episode.toEpisodeInfo()
    }

    override suspend fun getEpisodeCollectionById(
        subjectId: Int,
        episodeId: Int,
        publicInfo: EpisodeInfo?,
    ): EpisodeCollectionInfo? = withContext(ioDispatcher) {
        try {
            val episode = publicInfo ?: getEpisodeInfoById(subjectId, episodeId) ?: return@withContext null
            if (!bangumiApi.hasAccessToken()) return@withContext episode.createNotCollected()
            val collection = try {
                bangumiApi.request { getUserEpisodeCollection(episodeId) }
            } catch (e: ClientRequestException) {
                if (e.response.status == HttpStatusCode.NotFound) null else throw e
            }
            collection?.toEpisodeCollectionInfo()
                ?: episode.createNotCollected()
        } catch (e: ServerResponseException) {
            return@withContext getEpisodeCollectionFromNextOrThrow(subjectId, episodeId, e)
        } catch (e: IOException) {
            return@withContext getEpisodeCollectionFromNextOrThrow(subjectId, episodeId, e)
        }
    }

    private suspend fun getEpisodeCollectionFromNextOrThrow(
        subjectId: Int,
        episodeId: Int,
        originalError: Throwable,
    ): EpisodeCollectionInfo {
        return try {
            val episode = bangumiApi.nextEpisodeRequest { getEpisode(episodeId) }
            if (episode.subjectID != subjectId || episode.id != episodeId) throw originalError
            episode.toEpisodeCollectionInfoFromNext()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(e) { "Next-episode fallback failed for subject $subjectId episode $episodeId; rethrowing original error" }
            throw originalError
        }
    }

    private suspend fun loadUserEpisodeCollections(
        subjectId: Int,
        episodeType: BangumiEpType?,
    ): Map<Int, BangumiUserEpisodeCollection> {
        val result = HashMap<Int, BangumiUserEpisodeCollection>()
        val seenEpisodeIds = HashSet<Int>()
        val limit = 100
        var offset = 0
        while (true) {
            val page = try {
                bangumiApi.request {
                    getUserSubjectEpisodeCollection(
                        subjectId = subjectId,
                        offset = offset,
                        limit = limit,
                        episodeType = episodeType,
                    )
                }
            } catch (e: ClientRequestException) {
                if (e.response.status == HttpStatusCode.NotFound && offset == 0) {
                    return emptyMap()
                }
                throw e
            }
            val data = page.data.orEmpty()
            if (page.offset != offset || page.limit <= 0 || page.total < 0) {
                throw RepositoryRequestError(
                    "Bangumi 看過資料分頁欄位不一致：offset=$offset，回傳 offset=${page.offset} limit=${page.limit} total=${page.total}",
                )
            }
            if (data.any { !seenEpisodeIds.add(it.episode.id) }) {
                throw RepositoryRequestError(
                    "Bangumi 看過資料含有重複 episode：subject=$subjectId，offset=$offset",
                )
            }
            if (offset + data.size > page.total) {
                throw RepositoryRequestError(
                    "Bangumi 看過資料超過 total：subject=$subjectId，取得 ${offset + data.size}/${page.total}",
                )
            }
            result.putAll(data.associateBy { it.episode.id })
            if (offset + data.size >= page.total) break
            if (data.isEmpty() || data.size < limit) {
                throw RepositoryRequestError(
                    "Bangumi 看過資料分頁提前結束：subject=$subjectId，取得 ${offset + data.size}/${page.total}",
                )
            }
            val nextOffset = offset + data.size
            if (nextOffset <= offset) {
                throw RepositoryRequestError("Bangumi 看過資料 offset 未前進")
            }
            offset = nextOffset
        }
        return result
    }

    override suspend fun setEpisodeCollection(
        subjectId: Int,
        episodeId: List<Int>,
        type: UnifiedCollectionType,
    ): Boolean = withContext(ioDispatcher) {
        if (!bangumiApi.hasAccessToken()) {
            return@withContext false
        }
        try {
            bangumiApi.request {
                patchUserSubjectEpisodeCollection(
                    subjectId,
                    BangumiPatchUserSubjectEpisodeCollectionRequest(
                        episodeId = episodeId,
                        type = type.toEpisodeCollectionType(),
                    ),
                )
            }
            true
        } catch (e: ClientRequestException) {
            if (e.response.status == HttpStatusCode.NotFound) {
                return@withContext false
            }
            throw e
        }
    }

    private companion object {
        fun HttpStatusCode.isUnauthorized(): Boolean {
            return this == HttpStatusCode.Unauthorized || this == HttpStatusCode.Forbidden
        }

        fun HttpStatusCode.isServerError(): Boolean {
            return this.value in 500..599
        }
    }
}

private fun EpisodeInfo.createNotCollected(): EpisodeCollectionInfo {
    return EpisodeCollectionInfo(
        episodeInfo = this,
        collectionType = UnifiedCollectionType.NOT_COLLECTED,
    )
}

private fun BangumiUserEpisodeCollection.toEpisodeCollectionInfo() =
    EpisodeCollectionInfo(episode.toEpisodeInfo(), type.toCollectionType())

private fun BangumiNextEpisode.toEpisodeCollectionInfoFromNext(): EpisodeCollectionInfo {
    val episodeType = type.toWynimeEpisodeType()
    return EpisodeCollectionInfo(
        episodeInfo = EpisodeInfo(
            episodeId = id,
            type = episodeType,
            name = name,
            nameCn = nameCN,
            airDate = runCatching { PackedDate.parseFromDate(airdate) }
                .getOrDefault(PackedDate.Invalid),
            comment = comment,
            desc = desc.orEmpty(),
            sort = EpisodeSort(sort, episodeType),
            ep = EpisodeSort(sort, episodeType),
        ),
        collectionType = status.toUnifiedCollectionTypeFromNext(),
    )
}

private fun BangumiNextEpisodeType.toWynimeEpisodeType(): EpisodeType? = when (this) {
    BangumiNextEpisodeType.Normal -> MainStory
    BangumiNextEpisodeType.Special -> SP
    BangumiNextEpisodeType.OP -> OP
    BangumiNextEpisodeType.ED -> ED
    BangumiNextEpisodeType.Pre -> PV
    BangumiNextEpisodeType.MAD -> MAD
    BangumiNextEpisodeType.Other -> null
}

private fun BangumiNextEpisodeCollectionStatus?.toUnifiedCollectionTypeFromNext(): UnifiedCollectionType = when (this) {
    BangumiNextEpisodeCollectionStatus.Wish -> UnifiedCollectionType.WISH
    BangumiNextEpisodeCollectionStatus.Done -> UnifiedCollectionType.DONE
    BangumiNextEpisodeCollectionStatus.Dropped -> UnifiedCollectionType.DROPPED
    null,
    BangumiNextEpisodeCollectionStatus.None,
    -> UnifiedCollectionType.NOT_COLLECTED
}

internal fun BangumiEpisode.toEpisodeInfo(): EpisodeInfo {
    return EpisodeInfo(
        episodeId = this.id,
        type = getEpisodeTypeByBangumiCode(this.type),
        name = this.name,
        nameCn = this.nameCn,
        airDate = PackedDate.parseFromDate(this.airdate),
        comment = this.comment,

        desc = this.desc,

        sort = EpisodeSort(this.sort, getEpisodeTypeByBangumiCode(this.type)),
        ep = EpisodeSort(this.ep ?: BigNum.ONE, getEpisodeTypeByBangumiCode(this.type)),

    )
}

internal fun BangumiEpisodeDetail.toEpisodeInfo(): EpisodeInfo {
    return EpisodeInfo(
        episodeId = id,
        type = getEpisodeTypeByBangumiCode(this.type),
        name = name,
        nameCn = nameCn,
        sort = EpisodeSort(this.sort, getEpisodeTypeByBangumiCode(this.type)),
        airDate = PackedDate.parseFromDate(this.airdate),
        comment = comment,

        desc = desc,

        ep = EpisodeSort(this.ep ?: BigNum.ONE, getEpisodeTypeByBangumiCode(this.type)),
    )
}

internal fun EpisodeType.toBangumiEpType(): BangumiEpType {
    return when (this) {
        MainStory -> BangumiEpType.MainStory
        SP -> BangumiEpType.SP
        OP -> BangumiEpType.OP
        ED -> BangumiEpType.ED
        PV -> BangumiEpType.PV
        MAD -> BangumiEpType.MAD
        EpisodeType.OVA -> BangumiEpType.Other
        EpisodeType.OAD -> BangumiEpType.Other
    }
}

internal fun BangumiEpType.toEpisodeType(): EpisodeType? {
    return when (this) {
        BangumiEpType.MainStory -> MainStory
        BangumiEpType.SP -> SP
        BangumiEpType.OP -> OP
        BangumiEpType.ED -> ED
        BangumiEpType.PV -> PV
        BangumiEpType.MAD -> MAD
        BangumiEpType.Other -> null
    }
}

private fun getEpisodeTypeByBangumiCode(code: Int): EpisodeType? {
    return when (code) {
        0 -> MainStory
        1 -> SP
        2 -> OP
        3 -> ED
        4 -> PV
        5 -> MAD
        else -> null
    }
}
