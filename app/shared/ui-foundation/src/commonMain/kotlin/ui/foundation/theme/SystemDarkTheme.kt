package com.wynime.app.ui.foundation.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import com.wynime.app.data.models.preference.DarkMode

val LocalSystemDarkThemeOverride: ProvidableCompositionLocal<Boolean?> = staticCompositionLocalOf { null }

@Composable
fun isSystemInDarkThemeDetected(): Boolean = LocalSystemDarkThemeOverride.current ?: isSystemInDarkTheme()

/** Single source of truth for resolving [DarkMode] to a concrete dark flag. */
fun DarkMode.isDark(systemIsDark: Boolean): Boolean = when (this) {
    DarkMode.LIGHT -> false
    DarkMode.DARK -> true
    DarkMode.AUTO -> systemIsDark
}

@Composable
fun DarkMode.isDark(): Boolean = isDark(isSystemInDarkThemeDetected())
