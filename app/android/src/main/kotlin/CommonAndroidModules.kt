package com.wynime.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.wynime.app.data.repository.user.SettingsRepository
import com.wynime.app.domain.media.hls.HlsPlaybackPreparer
import com.wynime.app.domain.media.hls.PlatformHlsPlaybackPreparer
import com.wynime.app.platform.AndroidPermissionManager
import com.wynime.app.platform.PermissionManager
import com.wynime.app.videoplayer.media.LibassExoPlayerMediampPlayerFactory
import org.koin.dsl.module
import org.openani.mediamp.MediampPlayerFactory
import org.openani.mediamp.MediampPlayerFactoryLoader
import org.openani.mediamp.compose.MediampPlayerSurfaceProviderLoader
import org.openani.mediamp.exoplayer.compose.ExoPlayerMediampPlayerSurfaceProvider
import java.util.concurrent.atomic.AtomicBoolean

@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
fun getCommonAndroidModules(coroutineScope: CoroutineScope) = module {
    single<PermissionManager> {
        AndroidPermissionManager()
    }
    single<HlsPlaybackPreparer> { PlatformHlsPlaybackPreparer(get()) }

    single<MediampPlayerFactory<*>> {
        val videoScaffoldConfig = get<SettingsRepository>().videoScaffoldConfig
        // The factory lambda is synchronous and runs on the UI thread when a
        // player is created; runBlocking on DataStore there janks first
        // entry into the player page. Cache the latest value instead.
        // Initial value matches VideoScaffoldConfig's default; the collector
        // below replaces it as soon as DataStore emits (settings are read
        // during startup, so this is normally already warm).
        val enableHighQualityAudioTimeStretch = AtomicBoolean(true)
        coroutineScope.launch {
            videoScaffoldConfig.flow
                .map { it.enableHighQualityAudioTimeStretch }
                .distinctUntilChanged()
                .collect { enableHighQualityAudioTimeStretch.set(it) }
        }
        MediampPlayerFactoryLoader.register(
            LibassExoPlayerMediampPlayerFactory {
                enableHighQualityAudioTimeStretch.get()
            },
        )
        MediampPlayerSurfaceProviderLoader.register(ExoPlayerMediampPlayerSurfaceProvider())
        MediampPlayerFactoryLoader.first()
    }
}
