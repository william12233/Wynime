package com.wynime.app.domain.mature

import kotlinx.serialization.Serializable

/**
 * 成熟模式作品身分：插件 ID 加插件內的作品 ID（字串）。
 * 收藏、歷史與快取只保存身分與顯示用快照，播放時重新向插件解析短期媒體網址。
 */
@Serializable
data class MatureSubjectRef(
    val pluginId: String,
    val subjectId: String,
) {
    /** 同步紀錄的鍵，命名空間為 mature.favorite / mature.history。 */
    val syncKey: String get() = "$pluginId:$subjectId"
}

/**
 * 封面圖片的轉換描述，由來源插件宣告、主程式圖片管線執行
 * （例如 AES-128-CBC 解密）。[keyBase64] 與 [ivBase64] 依 [kind] 解讀。
 */
@Serializable
data class MatureCoverTransform(
    val kind: Kind,
    val keyBase64: String? = null,
    val ivBase64: String? = null,
) {
    @Serializable
    enum class Kind {
        AES_128_CBC,
    }
}

/** 首頁、分類、搜尋與收藏共用的作品卡片資料。 */
@Serializable
data class MatureSubjectCard(
    val ref: MatureSubjectRef,
    val title: String,
    val coverUrl: String? = null,
    val coverTransform: MatureCoverTransform? = null,
    /** 集數或狀態文字，例如「全 24 集」；由來源提供。 */
    val episodeText: String? = null,
    /** 觀看進度 0f..1f，繼續觀看卡片使用。 */
    val progress: Float? = null,
    /** 繼續觀看卡片對應的集數 ID，點擊直接續播該集。 */
    val episodeId: String? = null,
)

/** 首頁分區，例如最新上線、熱門榜單。 */
data class MatureHomeSection(
    val id: String,
    val title: String,
    val subjects: List<MatureSubjectCard>,
    val pageSize: Int = subjects.size.coerceAtLeast(1),
    val categoryId: String? = null,
    val nextCursor: String? = null,
    val failed: Boolean = false,
)

data class MatureCategory(
    val id: String,
    val title: String,
)

@Serializable
enum class MatureFavoriteCategory { WISH, DOING, DONE }

fun reachedWatchedThreshold(positionMs: Long, durationMs: Long): Boolean =
    durationMs > 0 && positionMs >= durationMs - durationMs / 5

/**
 * 收藏紀錄。[deleted] 為同步墓碑：刪除先寫墓碑再同步，
 * 避免其他裝置的舊資料把已刪除收藏帶回來。
 */
@Serializable
data class MatureFavorite(
    val ref: MatureSubjectRef,
    val title: String,
    val coverUrl: String? = null,
    val coverTransform: MatureCoverTransform? = null,
    val addedAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val category: MatureFavoriteCategory = MatureFavoriteCategory.WISH,
) {
    fun toCard(): MatureSubjectCard = MatureSubjectCard(
        ref = ref,
        title = title,
        coverUrl = coverUrl,
        coverTransform = coverTransform,
    )
}

@Serializable
data class MatureHistoryEntry(
    val ref: MatureSubjectRef,
    val title: String,
    val coverUrl: String? = null,
    val coverTransform: MatureCoverTransform? = null,
    val episodeId: String? = null,
    val episodeTitle: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val updatedAt: Long,
    val deleted: Boolean = false,
) {
    fun toCard(): MatureSubjectCard = MatureSubjectCard(
        ref = ref,
        title = title,
        coverUrl = coverUrl,
        coverTransform = coverTransform,
        episodeText = episodeTitle,
        episodeId = episodeId,
        progress = if (durationMs > 0) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        },
    )
}

/** 同步紀錄種類，對應後端 mature 命名空間的 favorite / history。 */
@Serializable
enum class MatureSyncKind {
    FAVORITE,
    HISTORY,
}

/**
 * 同步 payload 快照：收藏或歷史的顯示資料，封面 transform 整包帶上，
 * 其他裝置可直接解密顯示封面。收藏使用 [addedAt]，歷史使用集數與進度欄位。
 */
@Serializable
data class MatureSyncPayload(
    val title: String,
    val coverUrl: String? = null,
    val coverTransform: MatureCoverTransform? = null,
    val addedAt: Long? = null,
    val episodeId: String? = null,
    val episodeTitle: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
)

/**
 * 待傳同步變更，持久化在本機資料中：離線變更、程序被殺後重開仍可補傳。
 * [mutationId] 供伺服器冪等判定；身分以結構化 [MatureSubjectRef] 保存。
 */
@Serializable
data class MaturePendingOp(
    val mutationId: String,
    val kind: MatureSyncKind,
    val ref: MatureSubjectRef,
    val modifiedAt: Long,
    val deleted: Boolean,
    val payload: MatureSyncPayload? = null,
)

/**
 * 成熟模式本地資料：收藏、歷史與搜尋紀錄，與一般模式完全分開存放。
 * 同步欄位（待傳佇列、cursor、綁定帳號）與收藏/歷史同檔持久化；
 * 搜尋紀錄不同步，只存在本機。
 */
@Serializable
data class MatureLibraryData(
    val favorites: List<MatureFavorite> = emptyList(),
    val history: List<MatureHistoryEntry> = emptyList(),
    val searchHistory: List<String> = emptyList(),
    val pendingOps: List<MaturePendingOp> = emptyList(),
    val syncCursor: Long = 0,
    val lastSyncAt: Long? = null,
    /** 本機資料綁定的 Wynime 帳號；null 表示尚未與任何帳號合併過。 */
    val ownerAccountId: String? = null,
    val syncEnabled: Boolean = true,
    /** 首次同步明示（同步到 Wynime 帳號、不傳 Bangumi）是否已向使用者顯示並確認。 */
    val firstSyncNoticeShown: Boolean = false,
    val watchedEpisodes: Map<String, Set<String>> = emptyMap(),
) {
    companion object {
        val Empty = MatureLibraryData()
    }
}

fun MatureFavorite.toSyncPayload(): MatureSyncPayload = MatureSyncPayload(
    title = title,
    coverUrl = coverUrl,
    coverTransform = coverTransform,
    addedAt = addedAt,
)

fun MatureHistoryEntry.toSyncPayload(): MatureSyncPayload = MatureSyncPayload(
    title = title,
    coverUrl = coverUrl,
    coverTransform = coverTransform,
    episodeId = episodeId,
    episodeTitle = episodeTitle,
    positionMs = positionMs,
    durationMs = durationMs,
)

fun MatureFavorite.toPendingOp(mutationId: String): MaturePendingOp = MaturePendingOp(
    mutationId = mutationId,
    kind = MatureSyncKind.FAVORITE,
    ref = ref,
    modifiedAt = updatedAt,
    deleted = deleted,
    payload = toSyncPayload(),
)

fun MatureHistoryEntry.toPendingOp(mutationId: String): MaturePendingOp = MaturePendingOp(
    mutationId = mutationId,
    kind = MatureSyncKind.HISTORY,
    ref = ref,
    modifiedAt = updatedAt,
    deleted = deleted,
    payload = toSyncPayload(),
)

/**
 * 把待傳變更併入佇列：同一作品同一種類只保留最新一筆，
 * 播放進度每 5 秒存一次時佇列不累積舊進度。
 */
fun List<MaturePendingOp>.enqueueMatureOp(op: MaturePendingOp): List<MaturePendingOp> {
    val existing = firstOrNull { it.kind == op.kind && it.ref == op.ref }
    if (existing != null && existing.modifiedAt > op.modifiedAt) return this
    return filter { it.kind != op.kind || it.ref != op.ref } + op
}

/** 詳情頁選集：一條線路（channel）與其集數列表。 */
data class MatureEpisode(
    val id: String,
    val name: String,
)

data class MatureChannel(
    val id: String,
    val name: String,
    val episodes: List<MatureEpisode>,
)

data class MatureSubjectDetail(
    val card: MatureSubjectCard,
    val channels: List<MatureChannel>,
    val description: String? = null,
    val tags: List<String> = emptyList(),
)

/** 播放與選集共用同一條線路，避免把備用線路的集數交給空線路解析。 */
fun MatureSubjectDetail.playbackChannel(channelId: String, episodeId: String): MatureChannel? {
    val requested = channels.firstOrNull { it.id == channelId && it.episodes.isNotEmpty() }
    return requested?.takeIf { ch -> ch.episodes.any { it.id == episodeId } }
        ?: channels.firstOrNull { ch -> ch.episodes.any { it.id == episodeId } }
        ?: requested
        ?: channels.firstOrNull { it.episodes.isNotEmpty() }
}

enum class MatureMediaFormat {
    HLS,
    MP4,
    WEB,
    UNKNOWN,
}

/** 播放解析結果：短期媒體網址與請求 headers，播放時重新解析，不持久化。 */
data class MatureResolvedMedia(
    val url: String,
    val format: MatureMediaFormat,
    val headers: Map<String, String> = emptyMap(),
)
