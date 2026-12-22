package com.wynime.app.domain.sourceplugin

import io.ktor.http.Url
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * 插件信任模型（第四期 B）：
 *
 * - 插件是「任意程式碼」：載入後與 host 同進程執行，沒有沙箱。信任邊界只有
 *   安裝前的來源確認、索引簽章、artifact SHA-256 與載入前 hash 重驗。
 * - [SourcePluginContext] 只暴露 pluginId/hostVersion/platform/http/logger，
 *   不暴露 token、DB 或 DataStore；插件 HTTP 走 per-plugin cookie jar。
 *   但同進程程式碼理論上仍可反射 host 類別——這是已知殘餘風險，
 *   因此 entryClass 禁止指向 host 命名空間只是防呆，不是隔離保證。
 * - 官方索引簽章：ECDSA P-256 + SHA-256（`SHA256withECDSA`，DER 簽章）。
 *   選它的理由：repo 無任何 crypto 依賴；Ed25519 的 java.security 支援
 *   需要 Android API 33+，而 minSdk=27；ECDSA P-256 在 Android API 1+ 與
 *   Desktop JDK 皆內建，雙平台 expect/actual 即可，不需新增依賴。
 */

/** 下載與解包的大小上限，防止惡意/損壞索引造成 OOM 或 zip bomb。 */
object SourcePluginLimits {
    const val MAX_INDEX_BYTES = 1 * 1024 * 1024
    const val MAX_SIGNATURE_BYTES = 16 * 1024
    const val MAX_MANIFEST_BYTES = 256 * 1024
    const val MAX_ARTIFACT_BYTES = 64 * 1024 * 1024
    const val MAX_ZIP_ENTRIES = 512
    const val MAX_ZIP_TOTAL_BYTES = 128L * 1024 * 1024
    const val MAX_ZIP_ENTRY_BYTES = 64L * 1024 * 1024
    const val MAX_DISPLAY_NAME_LENGTH = 80
    const val MAX_DESCRIPTION_LENGTH = 2000
}

/** `index.json.sig.json` 的格式：signature 為 base64(DER ECDSA) over index 原始 bytes。 */
@Serializable
data class SourcePluginIndexSignature(
    val algorithm: String,
    val keyId: String,
    val signature: String,
)

data class TrustedIndexKey(
    val keyId: String,
    /** X.509 SubjectPublicKeyInfo DER 的 base64（EC P-256 公鑰）。 */
    val publicKeySpkiBase64: String,
) {
    /** 公鑰指紋：SPKI bytes 的 SHA-256 前 16 hex，供 UI 顯示與變更偵測。 */
    @OptIn(ExperimentalEncodingApi::class)
    val fingerprint: String
        get() = runCatching {
            sha256Hex(Base64.decode(publicKeySpkiBase64)).take(16)
        }.getOrDefault("invalid-key")
}

object SourcePluginIndexTrust {
    const val ALGORITHM_ECDSA_P256_SHA256 = "ecdsa-p256-sha256"
    const val SIGNATURE_PATH = "index.json.sig.json"

    /**
     * 官方索引內建公鑰（placeholder）。
     *
     * 尚未設定（空清單）時：官方索引降級為現行 hash 信任（manifest 內的
     * artifact SHA-256），log 警告且商店 UI 顯示「未簽章」。
     * 產生金鑰後把公鑰填入此清單（見 scripts/sign-plugin-index.py 與
     * source/plugins/SIGNING.md），之後簽章缺失/不符一律拒絕更新索引、
     * 沿用快取。輪換時新舊 keyId 並列一版再移除舊的。
     */
    val officialTrustedKeys: List<TrustedIndexKey> = emptyList()
}

/** 索引信任評估結果。 */
sealed interface IndexTrustResult {
    /** 簽章驗證通過。 */
    data class Verified(val keyId: String, val signerFingerprint: String) : IndexTrustResult

    /** 未設定公鑰或第三方索引：降級為 hash 信任，UI 必須明示未簽章。 */
    data class UnsignedDegraded(val reason: String) : IndexTrustResult

    /** 已設定公鑰但簽章缺失/不符/格式錯誤：拒絕採用此索引。 */
    data class Rejected(val reason: String) : IndexTrustResult
}

/** 可注入的簽章驗證函式，便於 commonTest 以假驗證器測信任邏輯。 */
fun interface IndexSignatureVerifier {
    fun verify(key: TrustedIndexKey, message: ByteArray, signatureDer: ByteArray): Boolean
}

/** 平台實作：java.security SHA256withECDSA（Android/Desktop 皆內建）。 */
expect fun verifyEcdsaP256Sha256(
    publicKeySpkiBase64: String,
    message: ByteArray,
    signatureDer: ByteArray,
): Boolean

val PlatformIndexSignatureVerifier = IndexSignatureVerifier { key, message, signature ->
    verifyEcdsaP256Sha256(key.publicKeySpkiBase64, message, signature)
}

@OptIn(ExperimentalEncodingApi::class)
fun evaluateIndexTrust(
    indexBytes: ByteArray,
    signature: SourcePluginIndexSignature?,
    trustedKeys: List<TrustedIndexKey>,
    verifier: IndexSignatureVerifier = PlatformIndexSignatureVerifier,
): IndexTrustResult {
    if (trustedKeys.isEmpty()) {
        return IndexTrustResult.UnsignedDegraded("尚未設定官方索引公鑰，降級為 hash 信任")
    }
    if (signature == null) {
        return IndexTrustResult.Rejected("索引缺少簽章檔 ${SourcePluginIndexTrust.SIGNATURE_PATH}")
    }
    if (signature.algorithm != SourcePluginIndexTrust.ALGORITHM_ECDSA_P256_SHA256) {
        return IndexTrustResult.Rejected("不支援的索引簽章演算法：${signature.algorithm}")
    }
    val key = trustedKeys.firstOrNull { it.keyId == signature.keyId }
        ?: return IndexTrustResult.Rejected("索引簽章 keyId 不受信任：${signature.keyId}")
    val signatureBytes = runCatching { Base64.decode(signature.signature) }.getOrElse {
        return IndexTrustResult.Rejected("索引簽章不是有效的 base64")
    }
    val valid = runCatching { verifier.verify(key, indexBytes, signatureBytes) }.getOrDefault(false)
    return if (valid) {
        IndexTrustResult.Verified(key.keyId, key.fingerprint)
    } else {
        IndexTrustResult.Rejected("索引簽章驗證失敗（keyId=${key.keyId}）")
    }
}

/** entryClass 不得指向 host / 平台命名空間，且必須是合法 FQCN。 */
fun validateEntryClass(entryClass: String) {
    require(entryClass.matches(Regex("[A-Za-z_\$][A-Za-z0-9_\$]*(\\.[A-Za-z_\$][A-Za-z0-9_\$]*)+"))) {
        "Plugin entryClass is not a fully-qualified class name: $entryClass"
    }
    val hostPrefixes = listOf(
        "com.wynime.app.",
        "com.wynime.source.plugin.api.",
        "com.wynime.datasources.",
        "com.wynime.utils.",
        "java.", "javax.", "kotlin.", "kotlinx.",
        "android.", "androidx.", "dalvik.", "sun.", "jdk.",
    )
    require(hostPrefixes.none { entryClass.startsWith(it) }) {
        "Plugin entryClass must not point into host/platform namespace: $entryClass"
    }
}

/**
 * manifest 完整驗證（client 與 installer 共用，含 installBundled/匯入路徑）。
 * [entry] 非 null 時另驗與索引條目的一致性（含條目級 pluginApiVersion）。
 */
fun validateSourcePluginManifest(
    manifest: SourcePluginManifest,
    entry: SourcePluginIndexEntry? = null,
) {
    require(manifest.id.matches(Regex("[a-z0-9][a-z0-9._-]{1,63}"))) {
        "Invalid plugin id: ${manifest.id}"
    }
    require(manifest.displayName.isNotBlank() &&
        manifest.displayName.length <= SourcePluginLimits.MAX_DISPLAY_NAME_LENGTH) {
        "Plugin ${manifest.id} display name is blank or too long"
    }
    require(manifest.description.length <= SourcePluginLimits.MAX_DESCRIPTION_LENGTH) {
        "Plugin ${manifest.id} description is too long"
    }
    require(isValidSourcePluginVersion(manifest.version)) {
        "Plugin ${manifest.id} has invalid version ${manifest.version}"
    }
    validateEntryClass(manifest.entryClass)
    require(manifest.website.isHttpsUrl()) { "Plugin ${manifest.id} website must use HTTPS" }
    manifest.icon?.let { require(it.isHttpsUrl()) { "Plugin ${manifest.id} icon must use HTTPS" } }
    require(manifest.platforms.isNotEmpty()) { "Plugin ${manifest.id} has no supported platform" }
    require(manifest.artifacts.keys.containsAll(manifest.platforms)) {
        "Plugin ${manifest.id} is missing an artifact for a declared platform"
    }
    manifest.artifacts.forEach { (platform, artifact) ->
        require(manifest.platforms.contains(platform)) {
            "Plugin ${manifest.id} contains an undeclared $platform artifact"
        }
        require(artifact.sha256.matches(Regex("[0-9a-fA-F]{64}"))) {
            "Plugin ${manifest.id} has invalid SHA-256 for $platform"
        }
    }
    if (manifest.pluginApiVersion !in SUPPORTED_SOURCE_PLUGIN_APIS) {
        throw UnsupportedSourcePluginException(
            "Plugin ${manifest.id} requires plugin API ${manifest.pluginApiVersion}",
        )
    }
    if (entry != null) {
        require(manifest.id == entry.id) { "Manifest id does not match index entry ${entry.id}" }
        require(manifest.version == entry.version) {
            "Manifest version does not match index entry ${entry.id}"
        }
        require(manifest.platforms == entry.platforms) {
            "Manifest platforms do not match index entry ${entry.id}"
        }
        require(manifest.mature == entry.mature) {
            "Manifest mature flag does not match index entry ${entry.id}"
        }
        entry.pluginApiVersion?.let { entryApi ->
            require(entryApi == manifest.pluginApiVersion) {
                "Manifest plugin API ${manifest.pluginApiVersion} does not match " +
                    "index entry API $entryApi for ${entry.id}"
            }
        }
    }
}

internal fun String.isHttpsUrl(): Boolean =
    runCatching { Url(this).protocol.name == "https" && Url(this).host.isNotBlank() }
        .getOrDefault(false)

/** 一般模式快取只保留非 mature 條目，避免成熟插件資訊以明文留在一般模式資料中。 */
fun SourcePluginRepositoryIndex.withoutMatureEntries(): SourcePluginRepositoryIndex =
    copy(plugins = plugins.filterNot { it.mature })

/**
 * 已安裝記錄的簽章指紋與本次索引指紋是否不同（需重新確認信任）。
 * 舊記錄或未簽章索引為 null 時，任一邊有值即視為變更。
 */
fun signerFingerprintChanged(installed: String?, incoming: String?): Boolean =
    installed != incoming
