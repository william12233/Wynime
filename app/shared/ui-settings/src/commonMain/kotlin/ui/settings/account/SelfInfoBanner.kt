package com.wynime.app.ui.settings.account

import com.wynime.app.domain.session.GoogleAccountConfig
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment.Companion.CenterVertically
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.wynime.app.data.models.user.calculateDisplay
import com.wynime.app.ui.external.placeholder.placeholder
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.foundation.avatar.AvatarImage
import com.wynime.app.ui.foundation.text.ProvideTextStyleContentColor
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_account_login_register
import com.wynime.app.ui.lang.settings_wynime_account_login
import com.wynime.app.ui.user.SelfInfoUiState
import com.wynime.app.ui.user.TestSelfInfoUiState
import com.wynime.utils.platform.annotations.TestOnly
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SelfInfoBanner(
    state: SelfInfoUiState,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onLoginClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface
) {
    val isLogin = remember(state) { state.isSessionValid == true }
    val loginRegisterText = if (GoogleAccountConfig.isConfigured) stringResource(Lang.settings_wynime_account_login) else stringResource(Lang.settings_account_login_register)

    Surface(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier,
        color = containerColor,
        shape = MaterialTheme.shapes.large,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = CenterVertically) {
            if (!isLogin) {
                FilledTonalButton(onLoginClick, Modifier.fillMaxWidth()) {
                    Text(loginRegisterText)
                }
            } else {
                AvatarImage(
                    state.avatarUrl?.takeIf { isLogin },
                    Modifier
                        .clip(CircleShape)
                        .size(64.dp)
                        .placeholder(visible = state.isSessionValid == null),
                )

                Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val (defaultTitle, subtitle) = state.selfInfo.calculateDisplay()
                    val title = state.wynimeName ?: state.loadError?.let { selfInfoLoadErrorText(it) } ?: defaultTitle
                    ProvideTextStyleContentColor(
                        MaterialTheme.typography.titleMedium,
                        MaterialTheme.colorScheme.onSurface,
                    ) {
                        Text(
                            title,
                            modifier = Modifier.placeholder(visible = state.isSessionValid == null),
                        )
                    }

                    if (subtitle.isNotBlank()) {
                        ProvideTextStyleContentColor(
                            MaterialTheme.typography.bodyMedium,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Text(
                                subtitle,
                                modifier = Modifier.placeholder(visible = state.isSessionValid == null),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(TestOnly::class)
@Composable
@Preview
private fun PreviewSelfInfoBanner() = ProvideCompositionLocalsForPreview {
    Surface {
        SelfInfoBanner(
            state = TestSelfInfoUiState,
            true,
            {},
            {},
        )
    }
}
