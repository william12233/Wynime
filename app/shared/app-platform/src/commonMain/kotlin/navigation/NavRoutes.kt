package com.wynime.app.navigation

import kotlinx.serialization.SerialName

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.main_screen_page_cache_management
import com.wynime.app.ui.lang.main_screen_page_collection
import com.wynime.app.ui.lang.main_screen_page_exploration
import com.wynime.app.ui.lang.mature_main_page_cache
import com.wynime.app.ui.lang.mature_main_page_category
import com.wynime.app.ui.lang.mature_main_page_favorites
import com.wynime.app.ui.lang.mature_main_page_home
import org.jetbrains.compose.resources.stringResource

@Serializable
sealed class NavRoutes : NavKey {
    @SerialName("me.him188.ani.app.navigation.NavRoutes.EmailLoginStart")
    @Serializable
    data object EmailLoginStart : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.EmailLoginVerify")
    @Serializable
    data object EmailLoginVerify : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.Main")
    @Serializable
    data class Main(
        val initialPage: MainScreenPage,
        val requestSearchFocus: Boolean = false,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.OAuthAuthorize")
    @Serializable
    data class OAuthAuthorize(val provider: String) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.QrLoginScan")
    @Serializable
    data object QrLoginScan : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.QrLoginConfirm")
    @Serializable
    data class QrLoginConfirm(val requestId: String) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.Settings")
    @Serializable
    data class Settings(

        val tab: SettingsTab? = null,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.SubjectSearch")
    @Serializable
    data class SubjectSearch(
        val keyword: String? = null,
        val tags: List<String>? = null,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.SubjectDetail")
    @Serializable
    data class SubjectDetail(
        val subjectId: Int,
        val placeholder: SubjectDetailPlaceholder? = null,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.SubjectRelationGraph")
    @Serializable
    data class SubjectRelationGraph(
        val subjectId: Int,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.PersonDetail")
    @Serializable
    data class PersonDetail(
        val personId: Int,
        val role: PersonDetailRole = PersonDetailRole.Staff,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.CharacterDetail")
    @Serializable
    data class CharacterDetail(
        val characterId: Int,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.SubjectCaches")
    @Serializable
    data class SubjectCaches(
        val subjectId: Int,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.EpisodeDetail")
    @Serializable
    data class EpisodeDetail(
        val subjectId: Int,
        val episodeId: Int,
        val cacheId: String? = null,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.Caches")
    @Serializable
    data object Caches : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.CacheDetail")
    @Serializable
    data class CacheDetail(
        val cacheId: String,
    ) : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.Schedule")
    @Serializable
    data object Schedule : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.PlaybackHistory")
    @Serializable
    data object PlaybackHistory : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.PlaybackHistorySyncStatus")
    @Serializable
    data object PlaybackHistorySyncStatus : NavRoutes()

    @SerialName("me.him188.ani.app.navigation.NavRoutes.BangumiMerge")
    @Serializable
    data object BangumiMerge : NavRoutes()

    /** 成熟模式主畫面。只存在於成熟模式自己的導航堆疊，切回一般模式時整疊清除。 */
    @SerialName("com.wynime.app.navigation.NavRoutes.MatureMain")
    @Serializable
    data class MatureMain(
        val initialPage: MatureMainPage = MatureMainPage.Home,
    ) : NavRoutes()

    @SerialName("com.wynime.app.navigation.NavRoutes.MatureSearch")
    @Serializable
    data class MatureSearch(
        val keyword: String? = null,
    ) : NavRoutes()

    /**
     * 成熟模式作品詳情。作品身分是插件 ID 加插件內的作品 ID（字串），
     * 與 Bangumi 整數 ID 的路徑完全分開；[title]/[coverUrl] 是顯示用快照。
     */
    @SerialName("com.wynime.app.navigation.NavRoutes.MatureDetail")
    @Serializable
    data class MatureDetail(
        val pluginId: String,
        val subjectId: String,
        val title: String = "",
        val coverUrl: String? = null,
    ) : NavRoutes()

    /** 成熟模式播放頁。播放時以插件 ID + 作品/線路/集數 ID 重新解析短期媒體網址。 */
    @SerialName("com.wynime.app.navigation.NavRoutes.MaturePlayer")
    @Serializable
    data class MaturePlayer(
        val pluginId: String,
        val subjectId: String,
        val channelId: String,
        val episodeId: String,
        val title: String = "",
        val episodeTitle: String = "",
        val coverUrl: String? = null,
    ) : NavRoutes()
}

@Serializable
enum class PersonDetailRole { VoiceActor, Staff }

@Serializable
data class SubjectDetailPlaceholder(
    val id: Int,
    val name: String = "",
    val nameCN: String = "",
    val coverUrl: String = "",
)

@Serializable
enum class MainScreenPage {
    Exploration,
    Collection,
    CacheManagement,
    ;

    companion object {
        @Stable
        val visibleEntries get() = entries
    }
}

@Immutable
@Serializable
enum class SettingsTab {
    PROFILE,

    APPEARANCE,
    THEME,
    UPDATE,

    PLAYER,
    MEDIA_SOURCE,
    MEDIA_SELECTOR,

    PROXY,

    STORAGE,

    SETTINGS_BACKUP,

    ABOUT,
    LOG,
    DEBUG,
    ;

    companion object {

        val Default = APPEARANCE
    }
}

/** 成熟模式底部欄分頁。 */
@Serializable
enum class MatureMainPage {
    Home,
    Category,
    Favorites,
    Cache,
    ;

    companion object {
        @Stable
        val visibleEntries get() = entries
    }
}

@Stable
fun MatureMainPage.getIcon() = when (this) {
    MatureMainPage.Home -> Icons.Rounded.Home
    MatureMainPage.Category -> Icons.Rounded.Category
    MatureMainPage.Favorites -> Icons.Rounded.Favorite
    MatureMainPage.Cache -> Icons.Rounded.DownloadDone
}

@Stable
@Composable
fun MatureMainPage.getText(): String = when (this) {
    MatureMainPage.Home -> stringResource(Lang.mature_main_page_home)
    MatureMainPage.Category -> stringResource(Lang.mature_main_page_category)
    MatureMainPage.Favorites -> stringResource(Lang.mature_main_page_favorites)
    MatureMainPage.Cache -> stringResource(Lang.mature_main_page_cache)
}

@Stable
fun MainScreenPage.getIcon() = when (this) {
    MainScreenPage.Exploration -> Icons.Rounded.TravelExplore
    MainScreenPage.Collection -> Icons.Rounded.Star
    MainScreenPage.CacheManagement -> Icons.Rounded.DownloadDone
}

@Stable
@Composable
fun MainScreenPage.getText(): String = when (this) {
    MainScreenPage.Exploration -> stringResource(Lang.main_screen_page_exploration)
    MainScreenPage.Collection -> stringResource(Lang.main_screen_page_collection)
    MainScreenPage.CacheManagement -> stringResource(Lang.main_screen_page_cache_management)
}
