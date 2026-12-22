package com.wynime.app.ui.settings.tabs.media.source

import androidx.compose.runtime.Composable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_plugin_store_package_too_large
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun rememberPluginPicker(state: SourcePluginStoreState): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val packageTooLargeText = stringResource(Lang.settings_plugin_store_package_too_large)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) state.importPreview {
            checkNotNull(resolver.openInputStream(uri)).use { input ->
                val buffer = ByteArray(1024 * 1024)
                var count = 0
                while (count < buffer.size) {
                    val n = input.read(buffer, count, buffer.size - count)
                    if (n < 0) break
                    count += n
                }
                require(count < buffer.size) { packageTooLargeText }
                buffer.copyOf(count)
            }
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}
