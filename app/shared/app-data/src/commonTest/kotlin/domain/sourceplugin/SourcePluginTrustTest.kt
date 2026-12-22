package com.wynime.app.domain.sourceplugin

import com.wynime.source.plugin.api.SourcePluginPlatform
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class SourcePluginTrustTest {
    private val key = TrustedIndexKey(
        keyId = "official-test",
        publicKeySpkiBase64 = Base64.encode(byteArrayOf(1, 2, 3, 4)),
    )
    private val signature = SourcePluginIndexSignature(
        algorithm = SourcePluginIndexTrust.ALGORITHM_ECDSA_P256_SHA256,
        keyId = "official-test",
        signature = Base64.encode(byteArrayOf(9, 9, 9)),
    )
    private val indexBytes = """{"schemaVersion":2}""".encodeToByteArray()

    @Test
    fun `valid signature is verified with fingerprint`() {
        val result = evaluateIndexTrust(indexBytes, signature, listOf(key)) { _, message, sig ->
            message.contentEquals(indexBytes) && sig.contentEquals(byteArrayOf(9, 9, 9))
        }
        assertTrue(result is IndexTrustResult.Verified)
        assertEquals(key.fingerprint, result.signerFingerprint)
    }

    @Test
    fun `tampered index is rejected when key is configured`() {
        val result = evaluateIndexTrust(indexBytes, signature, listOf(key)) { _, _, _ -> false }
        assertTrue(result is IndexTrustResult.Rejected)
    }

    @Test
    fun `missing signature is rejected when key is configured`() {
        val result = evaluateIndexTrust(indexBytes, null, listOf(key)) { _, _, _ -> true }
        assertTrue(result is IndexTrustResult.Rejected)
    }

    @Test
    fun `unknown key id and algorithm are rejected`() {
        val unknownKey = evaluateIndexTrust(
            indexBytes, signature.copy(keyId = "attacker"), listOf(key),
        ) { _, _, _ -> true }
        assertTrue(unknownKey is IndexTrustResult.Rejected)

        val unknownAlgorithm = evaluateIndexTrust(
            indexBytes, signature.copy(algorithm = "none"), listOf(key),
        ) { _, _, _ -> true }
        assertTrue(unknownAlgorithm is IndexTrustResult.Rejected)
    }

    @Test
    fun `no configured key degrades to unsigned hash trust`() {
        val result = evaluateIndexTrust(indexBytes, null, emptyList()) { _, _, _ -> false }
        assertTrue(result is IndexTrustResult.UnsignedDegraded)
    }

    @Test
    fun `entry level plugin api version outside window is rejected`() {
        val manifest = manifest(pluginApiVersion = 99)
        val entry = entry(pluginApiVersion = 99)
        assertFailsWith<UnsupportedSourcePluginException> {
            validateSourcePluginManifest(manifest, entry)
        }
    }

    @Test
    fun `entry level plugin api version must match manifest`() {
        val manifest = manifest(pluginApiVersion = 4)
        val entry = entry(pluginApiVersion = 3)
        assertFailsWith<IllegalArgumentException> {
            validateSourcePluginManifest(manifest, entry)
        }
        validateSourcePluginManifest(manifest, entry(pluginApiVersion = 4))
    }

    @Test
    fun `host namespace entry class is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            validateEntryClass("com.wynime.app.domain.sourceplugin.Something")
        }
        assertFailsWith<IllegalArgumentException> { validateEntryClass("java.lang.Runtime") }
        assertFailsWith<IllegalArgumentException> { validateEntryClass("NoPackage") }
        validateEntryClass("tw.wynime.sources.demo.DemoEntryPoint")
    }

    @Test
    fun `general cache index contains no mature entries`() {
        val index = SourcePluginRepositoryIndex(
            schemaVersion = 2,
            pluginApiVersion = 3,
            plugins = listOf(
                entry(id = "general", mature = false),
                entry(id = "mature-one", mature = true),
            ),
        )
        val filtered = index.withoutMatureEntries()
        assertEquals(listOf("general"), filtered.plugins.map { it.id })
        assertFalse(filtered.plugins.any { it.mature })
    }

    @Test
    fun `signer fingerprint change detection`() {
        assertFalse(signerFingerprintChanged(null, null))
        assertFalse(signerFingerprintChanged("abc", "abc"))
        assertTrue(signerFingerprintChanged("abc", "def"))
        assertTrue(signerFingerprintChanged(null, "abc"))
        assertTrue(signerFingerprintChanged("abc", null))
    }

    private fun entry(
        id: String = "demo",
        mature: Boolean = false,
        pluginApiVersion: Int? = null,
    ) = SourcePluginIndexEntry(
        id = id,
        displayName = "Demo",
        version = "1.0.0",
        website = "https://demo.example",
        platforms = setOf(SourcePluginPlatform.DESKTOP),
        manifest = "manifests/$id.json",
        mature = mature,
        pluginApiVersion = pluginApiVersion,
    )

    private fun manifest(pluginApiVersion: Int) = SourcePluginManifest(
        id = "demo",
        displayName = "Demo",
        version = "1.0.0",
        pluginApiVersion = pluginApiVersion,
        minHostVersion = "1.0.0",
        entryClass = "demo.EntryPoint",
        website = "https://demo.example",
        platforms = setOf(SourcePluginPlatform.DESKTOP),
        artifacts = mapOf(
            SourcePluginPlatform.DESKTOP to SourcePluginArtifact(
                url = "artifacts/demo.jar",
                sha256 = "0".repeat(64),
                format = SourcePluginArtifactFormat.JAR,
            ),
        ),
    )
}
