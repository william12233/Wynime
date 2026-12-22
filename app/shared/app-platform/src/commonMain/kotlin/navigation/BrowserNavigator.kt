package com.wynime.app.navigation

import com.wynime.app.platform.Context

interface BrowserNavigator {
    fun openBrowser(context: Context, url: String): OpenBrowserResult

    fun intentActionView(context: Context, url: String): OpenBrowserResult

    fun intentOpenVideo(context: Context, url: String): OpenBrowserResult {
        return OpenBrowserResult.Success
    }
}

sealed class OpenBrowserResult {
    data object Success : OpenBrowserResult()

    data class Failure(val throwable: Throwable, val dest: String) : OpenBrowserResult()
}

object NoopBrowserNavigator : BrowserNavigator {
    override fun openBrowser(context: Context, url: String): OpenBrowserResult {
        return OpenBrowserResult.Success
    }

    override fun intentActionView(context: Context, url: String): OpenBrowserResult {
        return OpenBrowserResult.Success
    }
}
