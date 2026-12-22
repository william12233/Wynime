package com.wynime.app.data.persistent

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import com.wynime.app.data.network.WynimeCloudClient
import com.wynime.app.domain.media.cache.storage.MediaCacheSave
import com.wynime.app.platform.Context
import com.wynime.app.platform.DesktopContext
import com.wynime.utils.io.SystemPath
import com.wynime.utils.io.inSystem
import com.wynime.utils.io.toKtPath

actual fun Context.createPlatformDataStoreManager(): PlatformDataStoreManager =
    PlatformDataStoreManagerDesktop(this as DesktopContext)

val Context.dataStoresDesktop: PlatformDataStoreManagerDesktop get() = dataStores as PlatformDataStoreManagerDesktop

class PlatformDataStoreManagerDesktop(
    private val context: DesktopContext,
) : PlatformDataStoreManager() {
    override fun createPlatformTokenCipher(): TokenCipher =
        context.createTokenCipher(WynimeCloudClient.storageName("authSession"))

    override fun deleteLegacyTokenFiles() {
        for (name in listOf("tokens", "staging-tokens")) {
            context.dataStoreDir.resolve("$name.preferences_pb").delete()
            context.dataStoreDir.resolve("$name.preferences_pb.tmp").delete()
        }
    }

    override val preferencesStore: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(corruptionHandler = replaceFileCorruptionHandlerForPreferences) {
            context.dataStoreDir.resolve("settings.preferences_pb")
        }
    override val preferredAllianceStore: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(corruptionHandler = replaceFileCorruptionHandlerForPreferences) {
            context.dataStoreDir.resolve("preferredAllianceStore.preferences_pb")
        }

    override val mediaCacheMetadataStore: DataStore<List<MediaCacheSave>> by lazy {
        DataStoreFactory.create(
            serializer = ListSerializer(MediaCacheSave.serializer()).asDataStoreSerializer({ emptyList() }),
            produceFile = { context.dataStoreDir.resolve(WynimeCloudClient.storageName("mediaCacheMetadataV2")) },
            corruptionHandler = ReplaceFileCorruptionHandler { emptyList() },
        )
    }


    // The staging prefix keeps staging tokens and account data in separate
    // files from production, matching the Android store layout.
    override fun resolveDataStoreFile(name: String): SystemPath =
        context.dataStoreDir.resolve(WynimeCloudClient.storageName(name)).toKtPath().inSystem
}
