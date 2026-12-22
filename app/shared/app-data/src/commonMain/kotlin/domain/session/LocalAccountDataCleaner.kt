package com.wynime.app.domain.session

import com.wynime.app.data.persistent.database.dao.BangumiTrackingMetadataDao
import com.wynime.app.data.persistent.database.dao.SearchHistoryDao
import com.wynime.app.data.repository.player.EpisodePlayHistoryRepository
import com.wynime.app.data.repository.subject.BangumiCollectionSyncer
import com.wynime.app.data.repository.user.TokenRepository

/**
 * 登出/刪除帳號時清除本機帳號資料：收藏狀態與同步佇列、播放歷史（該帳號）、
 * tracking metadata、搜尋紀錄與 legacy Bangumi session。
 * 雲端資料不動，重新登入同一帳號會重新同步回來；未同步的本機變更會遺失，
 * UI 在登出確認中明示。
 */
class LocalAccountDataCleaner(
    private val tokenRepository: TokenRepository,
    private val collections: BangumiCollectionSyncer,
    private val playback: EpisodePlayHistoryRepository,
    private val trackingMetadataDao: BangumiTrackingMetadataDao,
    private val searchHistoryDao: SearchHistoryDao,
) {
    suspend fun clearForAccount(accountId: String?) {
        val accountKey = accountId?.let { "account:$it" }
        if (accountKey != null) {
            playback.clearAccountData(accountKey)
            trackingMetadataDao.deleteAll(accountKey)
            trackingMetadataDao.deleteAccount(accountKey)
        }
        collections.clearLocalAccountData()
        searchHistoryDao.deleteAll()
        // legacy Bangumi session（refresh/access token）一併清除。
        tokenRepository.clear()
    }
}
