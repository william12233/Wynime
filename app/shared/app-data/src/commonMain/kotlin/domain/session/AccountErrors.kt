package com.wynime.app.domain.session

import com.wynime.app.data.network.WynimeApiException
import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.CancellationException

/** User-facing classification of account sign-in / binding / operation failures. */
enum class AccountErrorKind {
    /** No connectivity or the request never reached the server. */
    Network,

    /** The user or the provider refused the authorization, or credentials were rejected. */
    Denied,

    /** Waiting for authorization timed out, or the ticket/state expired. */
    Timeout,

    /** The server side of the flow is not configured yet. */
    ServerNotConfigured,

    /** The user cancelled the flow. */
    Cancelled,

    /** The server answered with an error that may succeed on retry. */
    Server,

    Unknown,
}

data class AccountError(
    val kind: AccountErrorKind,
    val message: String,
    val retryable: Boolean = kind != AccountErrorKind.ServerNotConfigured,
)

/** Terminal failure of an account flow, already classified for display. */
class AccountFlowException(
    val error: AccountError,
) : Exception(error.message) {
    constructor(kind: AccountErrorKind, message: String) : this(AccountError(kind, message))
}

/**
 * Maps a broker HTTP status + error code (the `error` field of the JSON body)
 * to a classified, user-facing error.
 */
fun accountErrorForHttp(status: Int?, code: String?): AccountError = when {
    status == 404 && (code == "not_found" || code == null) ->
        AccountError(AccountErrorKind.ServerNotConfigured, "伺服器缺少此功能，請在服務更新後重試。", retryable = true)
    code == "access_denied" || code == "denied" ->
        AccountError(AccountErrorKind.Denied, "授權被拒絕或已取消，請重新嘗試並完成授權。")
    code != null && code.endsWith("_not_configured") ->
        AccountError(AccountErrorKind.ServerNotConfigured, "伺服器尚未完成登入設定，請稍後再試或聯絡開發者。")
    code == "ticket_expired" || code == "oauth_ticket_unavailable" || code == "expired_state" ->
        AccountError(AccountErrorKind.Timeout, "授權已過期，請重新開始授權。")
    code == "pkce_verification_failed" || code == "invalid_link_ticket" ||
        code == "invalid_ticket_purpose" || code == "invalid_ticket" ->
        AccountError(AccountErrorKind.Denied, "授權驗證失敗，請重新開始授權。")
    code == "rate_limited" ->
        AccountError(AccountErrorKind.Server, "操作太頻繁，請稍等一下再重試。")
    code == "bangumi_already_linked" || code == "account_already_linked" ->
        AccountError(AccountErrorKind.Denied, "此 Bangumi 帳號已綁定其他 Wynime 帳號。")
    code == "email_confirmation_mismatch" ->
        AccountError(AccountErrorKind.Denied, "輸入的 email 與帳號不符，帳號未刪除。")
    status == 401 || status == 403 ->
        AccountError(AccountErrorKind.Denied, "登入狀態已失效或被拒絕，請重新登入。")
    status == 408 || status == 410 ->
        AccountError(AccountErrorKind.Timeout, "授權已過期，請重新開始授權。")
    status == 429 ->
        AccountError(AccountErrorKind.Server, "操作太頻繁，請稍等一下再重試。")
    status != null && status >= 500 ->
        AccountError(AccountErrorKind.Server, "伺服器暫時無法處理，請稍後重試。")
    status != null && status in 400..499 ->
        AccountError(AccountErrorKind.Denied, "操作被伺服器拒絕，請確認後重試。")
    else ->
        AccountError(AccountErrorKind.Unknown, "操作失敗，請稍後再試。")
}

private val KNOWN_ERROR_CODES = listOf(
    "not_found",
    "access_denied",
    "google_not_configured",
    "oauth_not_configured",
    "ticket_expired",
    "oauth_ticket_unavailable",
    "expired_state",
    "pkce_verification_failed",
    "invalid_link_ticket",
    "invalid_ticket_purpose",
    "invalid_ticket",
    "rate_limited",
    "bangumi_already_linked",
    "account_already_linked",
    "email_confirmation_mismatch",
)

/**
 * Classifies any failure from an account operation. Broker error codes are
 * picked up from [WynimeApiException] or, for generated-client calls, from
 * the response body embedded in the ktor exception message.
 */
fun classifyAccountError(error: Throwable): AccountError = when (error) {
    is AccountFlowException -> error.error
    is CancellationException ->
        AccountError(AccountErrorKind.Cancelled, "已取消，可重新嘗試。")
    is WynimeApiException -> accountErrorForHttp(error.status, error.code)
    is ResponseException -> accountErrorForHttp(
        error.response.status.value,
        KNOWN_ERROR_CODES.firstOrNull { it in (error.message ?: "") },
    )
    else -> {
        val name = error::class.simpleName.orEmpty()
        when {
            "Timeout" in name ->
                AccountError(AccountErrorKind.Timeout, "連線逾時，請檢查網路後重試。")
            "IOException" in name || "UnknownHost" in name || "ConnectException" in name ||
                "SocketException" in name || "UnresolvedAddress" in name ->
                AccountError(AccountErrorKind.Network, "網路連線失敗，請檢查網路後重試。")
            error is IllegalStateException && !error.message.isNullOrBlank() ->
                AccountError(AccountErrorKind.Unknown, error.message!!)
            else ->
                AccountError(AccountErrorKind.Unknown, "操作失敗，請稍後再試。")
        }
    }
}

/** Whether polling may continue after this failure instead of ending the flow. */
internal fun AccountError.isTransientForPolling(): Boolean = when (kind) {
    AccountErrorKind.Network, AccountErrorKind.Server -> true
    // A single request timing out is transient; an expired ticket is not,
    // and that case arrives as a classified HTTP error, not a timeout type.
    AccountErrorKind.Timeout -> message.startsWith("連線逾時")
    else -> false
}
