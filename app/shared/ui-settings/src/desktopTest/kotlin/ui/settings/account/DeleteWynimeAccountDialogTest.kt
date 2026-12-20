package com.wynime.app.ui.settings.account

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.wynime.app.ui.foundation.ProvideCompositionLocalsForPreview
import com.wynime.app.ui.framework.runWynimeComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeleteWynimeAccountDialogTest {
    @Test
    fun requiresExplicitMatchingEmail() = runWynimeComposeUiTest {
        var submitted: String? = null
        setContent {
            ProvideCompositionLocalsForPreview {
                DeleteWynimeAccountDialog("test@example.invalid", false, {}, { submitted = it })
            }
        }
        val confirm = onNodeWithTag("wynime-delete-confirm")
        val email = onNodeWithTag("wynime-delete-email")
        confirm.assertIsNotEnabled()
        email.performTextReplacement("other@example.invalid")
        confirm.assertIsNotEnabled()
        assertNull(submitted)
        email.performTextReplacement("Test@example.invalid")
        confirm.assertIsEnabled().performClick()
        assertEquals("Test@example.invalid", submitted)
    }

    @Test
    fun cancellationDoesNotSubmit() = runWynimeComposeUiTest {
        var dismissed = 0
        var submitted: String? = null
        setContent {
            ProvideCompositionLocalsForPreview {
                DeleteWynimeAccountDialog("test@example.invalid", false, { dismissed++ }, { submitted = it })
            }
        }
        onNodeWithTag("wynime-delete-email").performTextReplacement("test@example.invalid")
        onNodeWithTag("wynime-delete-cancel").performClick()
        assertEquals(1, dismissed)
        assertNull(submitted)
    }
}
