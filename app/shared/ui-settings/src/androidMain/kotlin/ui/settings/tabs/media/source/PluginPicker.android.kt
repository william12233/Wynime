package com.wynime.app.ui.settings.tabs.media.source

import androidx.compose.runtime.Composable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberPluginPicker(state: SourcePluginStoreState): () -> Unit {
    val resolver = LocalContext.current.contentResolver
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
                require(count < buffer.size) { "套件過大" }
                buffer.copyOf(count)
            }
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}
