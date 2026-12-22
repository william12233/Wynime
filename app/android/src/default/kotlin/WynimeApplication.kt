package com.wynime.android

import android.app.Application
import android.util.Log
import com.wynime.app.BuildConfig
import com.wynime.app.domain.session.GoogleAccountConfig
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.wynime.android.provider.ExternalContentProviderFactoryImpl
import com.wynime.app.platform.AndroidLoggingConfigurator
import com.wynime.app.platform.AppStartupTasks
import com.wynime.app.platform.JvmLogHelper
import com.wynime.app.platform.StartupTimeMonitor
import com.wynime.app.platform.StepName
import com.wynime.app.platform.create
import com.wynime.app.platform.createAppRootCoroutineScope
import com.wynime.app.platform.getCommonKoinModule
import com.wynime.app.platform.startCommonKoinModule
import com.wynime.app.ui.settings.tabs.log.getLogsDir
import com.wynime.utils.coroutines.IO_
import com.wynime.utils.logging.error
import com.wynime.utils.logging.logger
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.openani.mediamp.ffmpeg.FFmpegKit
import java.nio.file.Paths
import kotlin.uuid.ExperimentalUuidApi

class WynimeApplication : Application() {

    companion object {
        init {
            if (BuildConfig.DEBUG) {
                System.setProperty("kotlinx.coroutines.debug", "on")
                System.setProperty("kotlinx.coroutines.stacktrace.recovery", "true")
            }

        }

        lateinit var instance: Instance
            private set

    }

    inner class Instance()

    @OptIn(ExperimentalUuidApi::class)
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG && BuildConfig.OAUTH_SCHEME == "wynime-preview") {
            GoogleAccountConfig.configurePreview()
        } else if (!BuildConfig.DEBUG && BuildConfig.APPLICATION_ID == "com.wynime.app") {
            GoogleAccountConfig.configureProduction()
        }
        val startupTimeMonitor = StartupTimeMonitor()

        val logsDir = applicationContext.getLogsDir().absolutePath
        AndroidLoggingConfigurator.configure(logsDir, isDebug = BuildConfig.DEBUG)
        AppStartupTasks.printVersions()
        startupTimeMonitor.mark(StepName.Logging)

        val defaultUEH = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            logger<WynimeApplication>().error(e) { "!!!WYNIME FATAL EXCEPTION!!! ($e)" }
            Thread.sleep(500)
            defaultUEH?.uncaughtException(t, e)
        }
        startupTimeMonitor.mark(StepName.UncaughtExceptionHandler)

        instance = Instance()

        val scope = createAppRootCoroutineScope()

        startupTimeMonitor.mark(StepName.WindowAndContext)

        scope.launch(Dispatchers.IO_) {
            runCatching {
                JvmLogHelper.deleteOldLogs(Paths.get(logsDir))
            }.onFailure {
                Log.e("WynimeApplication", "Failed to delete old logs", it)
            }
        }

        OkHttp

        startKoin {
            androidContext(this@WynimeApplication)
            modules(getCommonKoinModule({ this@WynimeApplication }, scope))

            modules(getCommonAndroidModules(scope))
            modules(getAndroidModules())
        }.startCommonKoinModule(this@WynimeApplication, scope)
        startupTimeMonitor.mark(StepName.Modules)

        ExternalContentProviderFactoryImpl.initializeApp(this)
        FFmpegKit.initialize(this)
        FFmpegKit.useDefaultRuntimeLibraryDirectory()

    }

}
