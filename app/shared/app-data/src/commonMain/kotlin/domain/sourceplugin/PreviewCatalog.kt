package com.wynime.app.domain.sourceplugin

import kotlinx.serialization.json.Json

/** 成熟商店的釘版快照：索引抓取失敗時的 fallback，亦可手動匯入同版套件。 */
object PreviewCatalog {
    val manifest = Json.decodeFromString<SourcePluginManifest>(
        """{"id": "huangguo", "name": "黃果", "version": "1.3.0", "pluginApiVersion": 4, "minHostVersion": "3.0.4", "entryClass": "tw.wynime.sources.huangguo.HuangguoEntryPoint", "website": "https://huangguoai.com/", "icon": "https://huangguoai.com/favicon.ico", "description": "黃果 AI 短劇與漫劇來源。", "mature": true, "platforms": ["desktop", "android"], "artifacts": {"desktop": {"url": "https://raw.githubusercontent.com/william12233/Wynime/source-plugin-huangguo-v1.3.0/source/plugins/artifacts/source-huangguo.jar", "sha256": "8cf1ea60aac99ebbe1419c830352e7d4dd808e7144950712ca8f57786f0bb059", "format": "jar"}, "android": {"url": "https://raw.githubusercontent.com/william12233/Wynime/source-plugin-huangguo-v1.3.0/source/plugins/artifacts/source-huangguo-android.jar", "sha256": "a7c33a3d5c693f19848bb1d2f8ee8056f9ae24d36ac91969da4247ae18353d5a", "format": "jar"}}}""",
    )
    val entry = with(manifest) {
        SourcePluginIndexEntry(id, displayName, version, description, website, icon, platforms, "manifests/$id.json", mature, pluginApiVersion)
    }
}
