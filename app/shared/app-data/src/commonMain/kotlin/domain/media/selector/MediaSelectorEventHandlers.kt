package com.wynime.app.domain.media.selector

import kotlinx.coroutines.CancellationException
import com.wynime.utils.logging.logger
import com.wynime.utils.logging.warn
import kotlinx.coroutines.flow.debounce
import com.wynime.app.data.models.preference.MediaPreference

inline val MediaSelector.eventHandling get() = MediaSelectorEventHandlers(this)

class MediaSelectorEventHandlers(
    private val mediaSelector: MediaSelector,
) {

    suspend fun savePreferenceOnSelect(
        save: suspend (MediaPreference) -> Unit,
    ) {
        mediaSelector.events.onChangePreference.debounce(1000).collect {
            try {
                save(it)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger<MediaSelectorEventHandlers>().warn(e) { "Could not save media preference" }
            }
        }
    }

    suspend fun preferWebMediaSource(
        prefer: suspend (PreferWebSourceEvent) -> Unit,
    ) {
        mediaSelector.events.onPreferWebSource.collect {
            try {
                prefer(it)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger<MediaSelectorEventHandlers>().warn(e) { "Could not save preferred web source" }
            }
        }
    }
}
