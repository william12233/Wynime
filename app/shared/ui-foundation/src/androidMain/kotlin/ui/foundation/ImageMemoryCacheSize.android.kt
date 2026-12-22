package com.wynime.app.ui.foundation

internal actual fun platformImageMemoryCacheSizeBytes(): Long =
    imageMemoryCacheSizeBytes(Runtime.getRuntime().maxMemory(), isDesktop = false)
