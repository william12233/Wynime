package com.wynime.app.mode

import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App 根層模式。兩種模式共用同一套皮膚與通用設定，
 * 底部欄、搜尋對象、內容來源、收藏、歷史、快取與插件商店依模式分開。
 */
enum class AppMode {
    General,
    Mature,
    ;

    val isMature: Boolean get() = this == Mature
}

/**
 * 模式狀態持有者。狀態只存在於程序記憶體：App 重新啟動後回到 [AppMode.General]，
 * 不寫入任何持久化儲存。導航堆疊的切換與清理由 App 根層依 [mode] 處理。
 */
class AppModeController {
    private val _mode = MutableStateFlow(AppMode.General)
    val mode: StateFlow<AppMode> = _mode.asStateFlow()

    fun switchTo(mode: AppMode) {
        _mode.value = mode
    }

    fun toggle() {
        _mode.value = if (_mode.value == AppMode.General) AppMode.Mature else AppMode.General
    }
}

val LocalAppModeController = compositionLocalOf { AppModeController() }
