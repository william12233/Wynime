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
        progress = if (durationMs > 0) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        },
    )
}

/** 成熟模式本地資料：收藏、歷史與搜尋紀錄，與一般模式完全分開存放。 */
@Serializable
data class MatureLibraryData(
    val favorites: List<MatureFavorite> = emptyList(),
    val history: List<MatureHistoryEntry> = emptyList(),
    val searchHistory: List<String> = emptyList(),
) {
    companion object {
        val Empty = MatureLibraryData()
    }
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
