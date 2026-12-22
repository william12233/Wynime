package com.wynime.app.ui.foundation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared spacing scale. Values match the paddings already used across the
 * app (including mature mode's 8/12/16/24/32.dp), so adopting a token is a
 * no-visual-change replacement. Prefer these over raw dp literals in new
 * layout code so screens do not drift apart.
 */
@Immutable
object WynimeSpacing {
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 24.dp
    val xxl: Dp = 32.dp
}
