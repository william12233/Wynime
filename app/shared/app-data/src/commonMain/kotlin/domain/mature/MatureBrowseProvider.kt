package com.wynime.app.domain.mature

/**
 * 成熟模式內容來源介面：首頁分區、分類與搜尋。
 *
 * 搜尋、詳情選集與播放解析走現有插件 API（search / getSubject / resolve），
 * 由 [SourcePluginMatureBrowseProvider] 只納入 mature 插件實作。
 * 首頁分區與分類需要插件 browse/catalog 能力；該能力合併前回傳空列表，
 * 介面顯示空狀態。整合點：browse 能力合併後在該實作補上 homeSections /
 * categories / categorySubjects，介面簽名不變。
 */
interface MatureBrowseProvider {
    /** 是否有可用的成熟模式來源插件。 */
    suspend fun hasSource(): Boolean

    suspend fun homeSections(): List<MatureHomeSection>

    suspend fun append(section: MatureHomeSection): MatureHomeSection = section.copy(nextCursor = null)

    suspend fun categories(): List<MatureCategory>

    suspend fun categorySubjects(categoryId: String): List<MatureSubjectCard>

    suspend fun search(keyword: String): List<MatureSubjectCard>

    /** 詳情與選集；來源不存在或載入失敗回傳 null。 */
    suspend fun subjectDetail(ref: MatureSubjectRef): MatureSubjectDetail?

    /** 解析某一集的短期媒體網址；失敗回傳 null。 */
    suspend fun resolve(ref: MatureSubjectRef, channelId: String, episodeId: String): MatureResolvedMedia?
}

class EmptyMatureBrowseProvider : MatureBrowseProvider {
    override suspend fun hasSource(): Boolean = false
    override suspend fun homeSections(): List<MatureHomeSection> = emptyList()
    override suspend fun categories(): List<MatureCategory> = emptyList()
    override suspend fun categorySubjects(categoryId: String): List<MatureSubjectCard> = emptyList()
    override suspend fun search(keyword: String): List<MatureSubjectCard> = emptyList()
    override suspend fun subjectDetail(ref: MatureSubjectRef): MatureSubjectDetail? = null
    override suspend fun resolve(
        ref: MatureSubjectRef,
        channelId: String,
        episodeId: String,
    ): MatureResolvedMedia? = null
}
