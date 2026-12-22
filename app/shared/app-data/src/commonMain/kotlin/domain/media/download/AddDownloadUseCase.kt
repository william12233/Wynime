package com.wynime.app.domain.media.download

import com.wynime.app.data.models.episode.EpisodeInfo
import com.wynime.app.data.models.subject.SubjectInfo
import com.wynime.app.domain.media.cache.MediaCache
import com.wynime.app.domain.media.resolver.toEpisodeMetadata
import com.wynime.app.domain.usecase.UseCase
import com.wynime.datasources.api.Media
import com.wynime.datasources.api.MediaCacheMetadata

interface AddDownloadUseCase : UseCase {

    suspend operator fun invoke(
        subject: SubjectInfo,
        episode: EpisodeInfo,
        media: Media,
        metadata: MediaCacheMetadata,
    ): MediaCache
}

class AddDownloadUseCaseImpl(
    private val downloadManager: MediaDownloadManager,
) : AddDownloadUseCase {
    override suspend fun invoke(
        subject: SubjectInfo,
        episode: EpisodeInfo,
        media: Media,
        metadata: MediaCacheMetadata,
    ): MediaCache {
        require(metadata.subjectId == subject.subjectId.toString()) { "metadata.subjectId does not match subject" }
        require(metadata.episodeId == episode.episodeId.toString()) { "metadata.episodeId does not match episode" }
        val cache = downloadManager.createDownload(media, metadata, episode.toEpisodeMetadata())

        return cache
    }

}
