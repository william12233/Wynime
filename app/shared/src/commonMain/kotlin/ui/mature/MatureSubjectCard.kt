package com.wynime.app.ui.mature

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import com.wynime.app.domain.mature.MatureCoverTransform
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.ui.exploration.recommend.RecommendationDefaults
import com.wynime.app.ui.foundation.AsyncImage
import com.wynime.app.ui.foundation.WynimeSpacing
import com.wynime.app.ui.subject.SubjectCoverCard
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.mature_player_loading
import com.wynime.app.ui.lang.mature_remove
import com.wynime.app.ui.lang.mature_retry
import com.wynime.app.ui.lang.mature_source_not_installed
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import org.jetbrains.compose.resources.stringResource

/**
 * 成熟模式作品卡片：直式封面（3:4）、標題、集數文字與觀看進度。
 * 封面 transform（解密）由圖片管線處理；解密或載入失敗顯示佔位底色，不影響點擊進詳情。
 */
@Composable
fun MatureSubjectCardItem(
    card: MatureSubjectCard,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sourceInstalled: Boolean = true,
) {
    Column(modifier.testTag("mature_subject_card_${card.ref.pluginId}_${card.ref.subjectId}")) {
        SubjectCoverCard(
            name = card.title,
            image = card.coverUrl,
            isPlaceholder = false,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            cover = { SourceCover(card) },
        )
        card.progress?.let { progress ->
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }
        if (!sourceInstalled) {
            // 同步來的收藏/歷史在本機沒裝該插件：標示未安裝來源，
            // 點擊引導去插件商店，不破圖也不做死按鈕。
            Text(
                text = stringResource(Lang.mature_source_not_installed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        card.episodeText?.let { episodeText ->
            Text(
                text = episodeText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun MatureSubjectGrid(
    subjects: List<MatureSubjectCard>,
    onClickSubject: (MatureSubjectCard) -> Unit,
    modifier: Modifier = Modifier,
    onRemove: ((MatureSubjectCard) -> Unit)? = null,
    nextCursor: String? = null,
    failed: Boolean = false,
    loadMore: () -> Unit = {},
    installedPluginIds: Set<String>? = null,
) {
    val layout = RecommendationDefaults.layoutParameters()
    LazyVerticalGrid(
        columns = layout.gridCells,
        modifier = modifier,
        contentPadding = PaddingValues(WynimeSpacing.lg),
        horizontalArrangement = layout.horizontalArrangement,
        verticalArrangement = layout.verticalArrangement,
    ) {
        items(subjects, key = { it.ref.pluginId to it.ref.subjectId }) { card ->
            Column {
                MatureSubjectCardItem(
                    card,
                    onClick = { onClickSubject(card) },
                    sourceInstalled = installedPluginIds == null ||
                        card.ref.pluginId in installedPluginIds,
                )
                if (onRemove != null) Button(onClick = { onRemove(card) }) { Text(stringResource(Lang.mature_remove)) }
            }
        }
        if (nextCursor != null) item(key = "more/$nextCursor") {
            if (failed) Button(onClick = loadMore) { Text(stringResource(Lang.mature_retry)) }
            else {
                LaunchedEffect(nextCursor) { loadMore() }
                Text(stringResource(Lang.mature_player_loading))
            }
        }
    }
}

@Composable
fun MatureEmptyState(
    title: String,
    description: String? = null,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().padding(WynimeSpacing.xxl), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(WynimeSpacing.sm),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (actionText != null && onAction != null) {
                Button(onClick = onAction, modifier = Modifier.padding(top = WynimeSpacing.sm)) {
                    Text(actionText)
                }
            }
        }
    }
}

@OptIn(ExperimentalEncodingApi::class)
private fun decodeBase64OrEmpty(value: String?): ByteArray =
    value?.let { runCatching { Base64.decode(it) }.getOrNull() } ?: ByteArray(0)

@Composable
internal fun SourceCover(card: MatureSubjectCard) {
    val coverUrl = card.coverUrl
    val transform = card.coverTransform
    if (coverUrl != null && transform?.kind == MatureCoverTransform.Kind.AES_128_CBC) {
        var bitmap by remember(coverUrl) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(coverUrl) {
            bitmap = loadEncryptedCover(
                url = coverUrl,
                key = decodeBase64OrEmpty(transform.keyBase64),
                iv = decodeBase64OrEmpty(transform.ivBase64),
            )
        }
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = card.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    } else if (coverUrl != null) {
        AsyncImage(
            model = coverUrl,
            contentDescription = card.title,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    }
}
