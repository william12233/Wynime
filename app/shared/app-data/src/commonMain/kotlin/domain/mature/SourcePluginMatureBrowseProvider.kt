package com.wynime.app.domain.mature

import kotlinx.coroutines.CancellationException
import com.wynime.app.domain.sourceplugin.SourcePluginRegistry
import com.wynime.source.plugin.api.ResolvedMediaFormat
import com.wynime.source.plugin.api.SourceBrowseRequest
import com.wynime.source.plugin.api.SourceCoverTransform
import com.wynime.source.plugin.api.SourceResolveRequest
import com.wynime.source.plugin.api.SourceSearchRequest
import com.wynime.source.plugin.api.SourceSubject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * 以已安裝的 mature 來源插件實作成熟模式內容來源。
 *
 * 搜尋、詳情選集與播放解析使用插件 API（search / getSubject / resolve），
 * 首頁分區與分類使用 browseHome / listCategories / browse，
 * 只納入 manifest 標記 mature 的插件；一般插件不進成熟模式。
 */
class SourcePluginMatureBrowseProvider(
    private val registry: SourcePluginRegistry,
) : MatureBrowseProvider {
    override suspend fun hasSource(): Boolean =
        registry.loadedPluginIds(mature = true).isNotEmpty()

    override suspend fun homeSections(): List<MatureHomeSection> {
        val sections = mutableListOf<MatureHomeSection>()
        for (pluginId in registry.loadedPluginIds(mature = true)) {
            val plugin = registry.plugin(pluginId) ?: continue
            val home = try {
                plugin.browseHome()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            } ?: continue
            home.sections.mapTo(sections) { section ->
                MatureHomeSection(
                    id = pluginId + ":" + section.id,
                    title = section.title,
                    subjects = section.items.map { it.toCard(pluginId) },
                )
            }
        }
        return sections
    }

    override suspend fun categories(): List<MatureCategory> {
        val categories = mutableListOf<MatureCategory>()
        for (pluginId in registry.loadedPluginIds(mature = true)) {
            val plugin = registry.plugin(pluginId) ?: continue
            val list = try {
                plugin.listCategories()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyList()
            }
            list.mapTo(categories) { category ->
                MatureCategory(id = pluginId + ":" + category.id, title = category.displayName)
            }
        }
        return categories
    }

    override suspend fun categorySubjects(categoryId: String): List<MatureSubjectCard> {
        val pluginId = categoryId.substringBefore(':', "")
        val rawCategoryId = categoryId.substringAfter(':', categoryId)
        val plugin = registry.plugin(pluginId) ?: return emptyList()
        val page = try {
            plugin.browse(SourceBrowseRequest(categoryId = rawCategoryId, limit = 60))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        } ?: return emptyList()
        return page.items.map { it.toCard(pluginId) }
    }

    override suspend fun search(keyword: String): List<MatureSubjectCard> {
        val results = mutableListOf<MatureSubjectCard>()
        for (pluginId in registry.loadedPluginIds(mature = true)) {
            val plugin = registry.plugin(pluginId) ?: continue
            val subjects = try {
                plugin.search(SourceSearchRequest(query = keyword, limit = 30))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                emptyList()
            }
            subjects.mapTo(results) { subject -> subject.toCard(pluginId) }
        }
        return results
    }

    override suspend fun subjectDetail(ref: MatureSubjectRef): MatureSubjectDetail? {
        val plugin = registry.plugin(ref.pluginId) ?: return null
        val details = try {
            plugin.getSubject(ref.subjectId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return null
        }
        return MatureSubjectDetail(
            card = details.subject.toCard(ref.pluginId),
            channels = details.channels.map { channelEpisodes ->
                MatureChannel(
                    id = channelEpisodes.channel.id,
                    name = channelEpisodes.channel.displayName,
                    episodes = channelEpisodes.episodes.map { episode ->
                        MatureEpisode(id = episode.id, name = episode.displayName)
                    },
                )
            },
        )
    }

    override suspend fun resolve(
        ref: MatureSubjectRef,
        channelId: String,
        episodeId: String,
    ): MatureResolvedMedia? {
        val plugin = registry.plugin(ref.pluginId) ?: return null
        val resolved = try {
            plugin.resolve(
                SourceResolveRequest(
                    subjectId = ref.subjectId,
                    channelId = channelId,
                    episodeId = episodeId,
                    pluginId = ref.pluginId,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return null
        }
        return MatureResolvedMedia(
            url = resolved.url,
            format = when (resolved.format) {
                ResolvedMediaFormat.HLS -> MatureMediaFormat.HLS
                ResolvedMediaFormat.MP4 -> MatureMediaFormat.MP4
                ResolvedMediaFormat.WEB -> MatureMediaFormat.WEB
                ResolvedMediaFormat.UNKNOWN -> MatureMediaFormat.UNKNOWN
            },
            headers = resolved.requestContext.toHeaders(),
        )
    }

    private fun SourceSubject.toCard(pluginId: String): MatureSubjectCard =
        MatureSubjectCard(
            ref = MatureSubjectRef(pluginId, id),
            title = title,
            coverUrl = coverUrl,
            coverTransform = coverTransform?.toMatureCoverTransform(),
            episodeText = episodeCount?.let { "全 " + it + " 集" },
        )

    @OptIn(ExperimentalEncodingApi::class)
    private fun SourceCoverTransform.toMatureCoverTransform(): MatureCoverTransform? =
        when (this) {
            is SourceCoverTransform.AesCbc -> MatureCoverTransform(
                kind = MatureCoverTransform.Kind.AES_128_CBC,
                keyBase64 = Base64.encode(key.encodeToByteArray()),
                ivBase64 = Base64.encode(iv.encodeToByteArray()),
            )
        }
}
