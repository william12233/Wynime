package com.wynime.app.ui.mature

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.wynime.app.domain.mature.MatureCoverTransform
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wynime.app.domain.mature.MatureSubjectCard
import com.wynime.app.ui.foundation.AsyncImage

/**
 * 成熟模式作品卡片：直式封面（3:4）、標題、集數文字與觀看進度。
 * 封面 transform（解密）由圖片管線處理；解密或載入失敗顯示佔位底色，不影響點擊進詳情。
 */
@Composable
fun MatureSubjectCardItem(
    card: MatureSubjectCard,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clickable(onClick = onClick)
            .testTag("mature_subject_card_${card.ref.pluginId}_${card.ref.subjectId}"),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Box(Modifier.fillMaxSize()) {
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
                val progress = card.progress
                if (progress != null && progress > 0f) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                    )
                }
            }
        }
        Text(
            text = card.title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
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
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 112.dp),
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(subjects, key = { it.ref.syncKey }) { card ->
            MatureSubjectCardItem(card, onClick = { onClickSubject(card) })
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
    Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                Button(onClick = onAction, modifier = Modifier.padding(top = 8.dp)) {
                    Text(actionText)
                }
            }
        }
    }
}

@OptIn(ExperimentalEncodingApi::class)
private fun decodeBase64OrEmpty(value: String?): ByteArray =
    value?.let { runCatching { Base64.decode(it) }.getOrNull() } ?: ByteArray(0)
