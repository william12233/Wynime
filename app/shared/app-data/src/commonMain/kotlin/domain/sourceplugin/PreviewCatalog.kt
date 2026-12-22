package com.wynime.app.domain.sourceplugin

import kotlinx.serialization.json.Json

/** 成熟商店的釘版快照：索引抓取失敗時的 fallback，亦可手動匯入同版套件。 */
object PreviewCatalog {
    val manifest = Json.decodeFromString<SourcePluginManifest>(
        """{"id": "huangguo", "name": "黃果", "version": "1.1.0", "pluginApiVersion": 4, "minHostVersion": "0.1.3", "entryClass": "tw.wynime.sources.huangguo.HuangguoEntryPoint", "website": "https://huangguoai.com/", "icon": "https://huangguoai.com/favicon.ico", "description": "黃果 AI 短劇與漫劇來源。", "mature": true, "platforms": ["desktop", "android"], "artifacts": {"desktop": {"url": "https://raw.githubusercontent.com/william12233/Wynime/2d832149ca795e0eaf83575e74c0b8452f8edeac/source/plugins/artifacts/source-huangguo.jar", "sha256": "a5bc9aacfb6c396efc6bbe0ffdf185c29dec01f22d2534a24cfb5d7b8fae64cd", "format": "jar"}, "android": {"url": "https://raw.githubusercontent.com/william12233/Wynime/2d832149ca795e0eaf83575e74c0b8452f8edeac/source/plugins/artifacts/source-huangguo-android.jar", "sha256": "94d6c75ba2607be98e2b547e6cc65169fbc9433f464c07dd1fda4d6cce972007", "format": "jar"}}}""",
    )
    val entry = with(manifest) {
        SourcePluginIndexEntry(id, displayName, version, description, website, icon, platforms, "manifests/$id.json", mature, pluginApiVersion)
    }
}
