package com.wynime.app.ui.settings.account

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import kotlin.test.Test

class AccountAvatarTest {
    @Test
    fun avatarFillsItsCenteredSlot() = runWynimeComposeUiTest {
        setContent {
            MaterialTheme {
                Box(Modifier.width(360.dp)) { AccountAvatar(null) }
            }
        }
        onNodeWithTag("wynime-account-avatar")
            .assertWidthIsEqualTo(96.dp)
            .assertHeightIsEqualTo(96.dp)
            .assertLeftPositionInRootIsEqualTo(132.dp)
    }
}
