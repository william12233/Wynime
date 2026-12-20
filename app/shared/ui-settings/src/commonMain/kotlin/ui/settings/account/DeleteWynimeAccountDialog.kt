package com.wynime.app.ui.settings.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_cancel
import com.wynime.app.ui.lang.settings_wynime_account_delete
import com.wynime.app.ui.lang.settings_wynime_account_delete_confirm
import com.wynime.app.ui.lang.settings_wynime_account_delete_email
import com.wynime.app.ui.lang.settings_wynime_account_delete_prompt
import com.wynime.app.ui.lang.settings_wynime_account_delete_warning
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun DeleteWynimeAccountDialog(
    expectedEmail: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var input by remember(expectedEmail) { mutableStateOf("") }
    val confirmation = input.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Lang.settings_wynime_account_delete)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(Lang.settings_wynime_account_delete_warning))
                Text(stringResource(Lang.settings_wynime_account_delete_prompt))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text(stringResource(Lang.settings_wynime_account_delete_email)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.testTag("wynime-delete-email"),
                )
            }
        },
        dismissButton = {
            TextButton(onDismiss, modifier = Modifier.testTag("wynime-delete-cancel")) {
                Text(stringResource(Lang.settings_cancel))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(confirmation) },
                enabled = !busy && confirmation.isNotEmpty() && confirmation.equals(expectedEmail, ignoreCase = true),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("wynime-delete-confirm"),
            ) {
                Text(stringResource(Lang.settings_wynime_account_delete_confirm))
            }
        },
    )
}
