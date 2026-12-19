package com.wynime.app.ui.settings.tabs.media.source

import androidx.compose.runtime.Composable
import javax.swing.JFileChooser

@Composable
internal actual fun rememberPluginPicker(state: SourcePluginStoreState): () -> Unit = {
    val picker = JFileChooser()
    if (picker.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        state.importPreview {
            require(picker.selectedFile.length() < 1024 * 1024)
            picker.selectedFile.readBytes()
        }
    }
}
