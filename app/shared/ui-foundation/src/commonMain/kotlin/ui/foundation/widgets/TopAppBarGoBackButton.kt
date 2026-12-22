package com.wynime.app.ui.foundation.widgets

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wynime.app.ui.foundation.IconButton
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.downloads_episode_picker_back
import org.jetbrains.compose.resources.stringResource

@Composable
fun BackNavigationIconButton(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TopAppBarActionButton(
        onNavigateBack,
        modifier,
    ) {
        Icon(
            Icons.AutoMirrored.Outlined.ArrowBack,
            stringResource(Lang.downloads_episode_picker_back),
        )
    }
}

@Composable
fun TopAppBarActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick,
        modifier.size(48.dp),
    ) {
        Box(Modifier.size(24.dp)) {
            content()
        }
    }
}
