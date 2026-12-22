package com.wynime.app.ui.settings.tabs.about

import com.wynime.app.platform.WynimeBrand
import com.wynime.app.ui.foundation.a
import com.wynime.app.ui.lang.Lang
import com.wynime.app.ui.lang.settings_developers_contributor
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import com.wynime.app.ui.foundation.Res as FoundationRes

data class DeveloperCredit(
    val name: String,
    val url: String,
    val role: StringResource,
    val avatar: DrawableResource,
)

val developerCredits = listOf(
    DeveloperCredit(
        "william12233",
        WynimeBrand.githubContributors,
        Lang.settings_developers_contributor,
        FoundationRes.drawable.a,
    ),
)
