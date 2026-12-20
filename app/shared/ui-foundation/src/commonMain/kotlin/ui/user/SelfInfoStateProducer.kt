package com.wynime.app.ui.user

import com.wynime.app.data.repository.user.TokenSave
import kotlinx.coroutines.flow.map
import com.wynime.app.domain.session.AccountSessionManager
import com.wynime.app.domain.session.GoogleAccountConfig
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import com.wynime.app.data.models.user.SelfInfo
import com.wynime.app.data.repository.user.UserRepository
import com.wynime.app.domain.foundation.LoadError
import com.wynime.app.domain.session.SessionState
import com.wynime.app.domain.session.SessionStateProvider
import com.wynime.app.domain.usecase.GlobalKoin
import com.wynime.utils.platform.annotations.TestOnly
import org.koin.core.Koin
import kotlin.coroutines.CoroutineContext
import kotlin.uuid.Uuid

@Immutable
data class SelfInfoUiState(
    val selfInfo: SelfInfo?,
    val isLoading: Boolean,

    val isSessionValid: Boolean?,

    val bangumiConnected: Boolean?,
    val loadError: LoadError? = null,
    val wynimeName: String? = null,
    val avatarUrl: String? = selfInfo?.avatarUrl,
)

@TestOnly
val TestSelfInfoUiState
    get() = SelfInfoUiState(
        SelfInfo(
            id = Uuid.random(),
            nickname = "TestUser",
            email = "test@example.test",
            hasPassword = false,
            avatarUrl = null,
            bangumiUsername = "TestBangumiUser",
            isBangumiSessionValid = true,
        ),
        isLoading = false,
        isSessionValid = true,
        bangumiConnected = true,
    )

class SelfInfoStateProducer(
    flowContext: CoroutineContext = Dispatchers.Default,
    koin: Koin = GlobalKoin,
) {
    private val sessionStateProvider: SessionStateProvider by koin.inject()
    private val userRepository: UserRepository by koin.inject()

    private val accounts: AccountSessionManager by koin.inject()

    private fun profileFlow() = if (GoogleAccountConfig.isConfigured) {
        accounts.account.map { it.toWynimeProfile() }
    } else combine(
        sessionStateProvider.stateFlow,
        userRepository.selfInfoFlow,
        userRepository.selfInfoLoadError,
    ) { sessionState, selfInfo, loadError ->
        val isSessionValid = sessionState is SessionState.Valid
        SelfInfoUiState(
            selfInfo = if (isSessionValid) selfInfo else null,
            isLoading = isSessionValid && selfInfo == null && loadError == null,
            isSessionValid = isSessionValid,
            bangumiConnected = isSessionValid && sessionState.bangumiConnected,
            loadError = loadError.takeIf { isSessionValid },
        )
    }

    val flow = profileFlow().stateIn(
        CoroutineScope(flowContext),
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SelfInfoUiState(
            selfInfo = null,
            isLoading = true,
            isSessionValid = null,
            bangumiConnected = null,
        ),
    )
}


internal fun TokenSave.AccountSave?.toWynimeProfile() = SelfInfoUiState(
    selfInfo = null,
    isLoading = false,
    isSessionValid = this != null,
    bangumiConnected = this?.bangumiLinked == true,
    wynimeName = this?.let { it.displayName?.takeIf(String::isNotBlank) ?: it.email ?: "Wynime" },
    avatarUrl = this?.avatarUrl,
)
