package com.wynime.app.ui.foundation.widgets

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.wynime.app.data.models.preference.NsfwMode
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.downloads_episode_picker_back
import com.wynime.app.ui.lang.foundation_nsfw_temporary_display
import com.wynime.app.ui.lang.subject_episode_close
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Icon-only buttons must expose one merged semantics node carrying the
 * content description, the button role, the click action, and at least a
 * 48dp touch target (the shared IconButton's minimumInteractiveComponentSize).
 */
class IconButtonSemanticsTest {

    @Test
    fun `back button is a labelled 48dp button`() = runWynimeComposeUiTest {
        val backText = runBlocking { getString(Lang.downloads_episode_picker_back) }
        var clicks = 0
        setContent {
            ProvideCompositionLocalsForPreview {
                BackNavigationIconButton(onNavigateBack = { clicks++ })
            }
        }

        val node = onNodeWithContentDescription(backText)
        node.assertIsDisplayed()
        node.assertHasClickAction()
        assertEquals(
            Role.Button,
            node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role),
        )
        val bounds = node.getUnclippedBoundsInRoot()
        assertTrue(bounds.right - bounds.left >= 48.dp, "width = ${bounds.right - bounds.left}")
        assertTrue(bounds.bottom - bounds.top >= 48.dp, "height = ${bounds.bottom - bounds.top}")

        node.performClick()
        runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun `oneshot tip dismiss is a labelled button`() = runWynimeComposeUiTest {
        val closeText = runBlocking { getString(Lang.subject_episode_close) }
        var closes = 0
        setContent {
            ProvideCompositionLocalsForPreview {
                OneshotTip(text = "tip", onClose = { closes++ })
            }
        }

        val node = onNodeWithContentDescription(closeText)
        node.assertIsDisplayed()
        node.assertHasClickAction()
        node.performClick()
        runOnIdle { assertEquals(1, closes) }
    }

    @Test
    fun `nsfw mask temporary display is a labelled button`() = runWynimeComposeUiTest {
        val showText = runBlocking { getString(Lang.foundation_nsfw_temporary_display) }
        var shows = 0
        setContent {
            ProvideCompositionLocalsForPreview {
                NsfwMask(
                    mode = NsfwMode.BLUR,
                    onTemporarilyDisplay = { shows++ },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.size(160.dp),
                ) {
                    Box(Modifier.size(160.dp)) { Text("cover") }
                }
            }
        }

        val node = onNodeWithContentDescription(showText)
        node.assertIsDisplayed()
        node.assertHasClickAction()
        node.performClick()
        runOnIdle { assertEquals(1, shows) }
    }
}
