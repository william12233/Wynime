package com.wynime.android.navigation

import android.app.Activity
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import com.wynime.app.navigation.BrowserNavigator
import com.wynime.app.navigation.OpenBrowserResult
import com.wynime.app.platform.Context
import com.wynime.utils.logging.logger

class AndroidBrowserNavigator : BrowserNavigator {
    private val logger = logger<AndroidBrowserNavigator>()

    override fun openBrowser(context: Context, url: String): OpenBrowserResult {
        val lastEx: Exception

        try {
            launchChromeTab(context, url)
            return OpenBrowserResult.Success
        } catch (ex: Exception) {
            lastEx = ex
        }

        try {
            view(url, context)
            return OpenBrowserResult.Success
        } catch (ex: Exception) {
            val finalEx = ex.apply { addSuppressed(lastEx) }
            logger.warn("Failed to open browser", finalEx)
            return OpenBrowserResult.Failure(finalEx, url)
        }
    }

    private fun launchChromeTab(context: Context, url: String) {
        val intent = CustomTabsIntent.Builder().build()
        addNewTaskFlagIfNeeded(context, intent.intent)
        intent.launchUrl(context, url.toUri())
    }

    override fun intentActionView(context: Context, url: String): OpenBrowserResult {
        try {
            view(url, context)
            return OpenBrowserResult.Success
        } catch (ex: Exception) {
            logger.warn("Failed to open browser", ex)
            return OpenBrowserResult.Failure(ex, url)
        }
    }

    override fun intentOpenVideo(context: Context, url: String): OpenBrowserResult {
        try {
            val browserIntent = Intent(Intent.ACTION_VIEW)
                .apply { setDataAndType(url.toUri(), "video/*") }
            context.startExternalActivity(Intent.createChooser(browserIntent, "选择播放器"))
            return OpenBrowserResult.Success
        } catch (ex: Exception) {
            logger.warn("Failed to open video", ex)
            return OpenBrowserResult.Failure(ex, url)
        }
    }

    private fun view(url: String, context: Context) {
        val browserIntent = Intent(Intent.ACTION_VIEW).apply {
            setData(url.toUri())
        }
        context.startExternalActivity(browserIntent)
    }

}

private fun Context.startExternalActivity(intent: Intent) {
    addNewTaskFlagIfNeeded(this, intent)
    startActivity(intent)
}

private fun addNewTaskFlagIfNeeded(context: Context, intent: Intent) {
    if (context !is Activity) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

