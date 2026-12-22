package com.wynime.app.data.repository.subject

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first

/** 只保存 token 與 Bangumi 帳號的綁定關係；同步策略固定為自動同步 + 最新變更優先，無使用者開關。 */
class BangumiTrackingSyncSettingsStore(
    private val preferences: DataStore<Preferences>,
) {
    suspend fun accountKeyForToken(tokenKey: String): String? = preferences.data
        .first()[ACCOUNT_BINDINGS]
        .parseBindings()[tokenKey]

    suspend fun bindTokenToAccount(tokenKey: String, accountKey: String) {
        preferences.edit { values ->
            val bindings = values[ACCOUNT_BINDINGS].parseBindings().toMutableMap()
            bindings[tokenKey] = accountKey
            values[ACCOUNT_BINDINGS] = bindings.encodeBindings()
        }
    }

    private companion object {
        val ACCOUNT_BINDINGS = stringPreferencesKey("bangumi_tracking_account_bindings")
    }
}

private fun String?.parseBindings(): Map<String, String> = orEmpty()
    .split(';')
    .asSequence()
    .mapNotNull { entry ->
        val separator = entry.indexOf('=')
        if (separator <= 0 || separator == entry.lastIndex) return@mapNotNull null
        entry.substring(0, separator) to entry.substring(separator + 1)
    }
    .toMap()

private fun Map<String, String>.encodeBindings(): String = entries.joinToString(";") { (token, account) ->
    "$token=$account"
}
