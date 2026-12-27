package com.wynime.app.ui.update

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

class NewVersionPopupCardTest {
    @Test
    fun mobile() = verifyCard(300)

    @Test
    fun desktop() = verifyCard(428)

    private fun verifyCard(width: Int) = runWynimeComposeUiTest {
        val items = List(25) { "更新項目 $it " + "長文字換行測試".repeat(3) }
        val clicks = mutableListOf<String>()
        setContent {
            ProvideCompositionLocalsForPreview {
                NewVersionPopupCard(
                    version = "3.0.11",
                    changes = items,
                    onDetailsClick = { clicks.add("details") },
                    onAutoUpdateClick = { clicks.add("download") },
                    onDismissRequest = { clicks.add("close") },
                    modifier = Modifier.size(width.dp, 450.dp),
                )
            }
        }
        onNodeWithText(items.first()).assertIsDisplayed()
        onNodeWithText(items.last()).assertIsNotDisplayed()
        onNodeWithText(items.last()).performScrollTo().assertIsDisplayed()
        onNodeWithText("3.0.11").assertIsDisplayed()
        for (action in listOf("details", "download", "close")) {
            onNodeWithTag("update-$action").assertIsDisplayed().performClick()
        }
        assertEquals(listOf("details", "download", "close"), clicks)
    }
}
