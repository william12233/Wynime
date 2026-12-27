package com.wynime.app.ui.update

import kotlin.test.Test
import kotlin.test.assertEquals

class ChangelogTest {
    @Test
    fun `removes Full Changelog`() {
        assertEquals(
            """
                - 修复一些弱网环境下的细节问题
                - 修复启动时可能的崩溃
                - 修复识别电影剧集
            """.trimIndent(),
            Changelog(
                "", "",
                """
                - 修复一些弱网环境下的细节问题
                - 修复启动时可能的崩溃
                - 修复识别电影剧集

                **Full Changelog**: https://github.com/william12233/Wynime/compare/v4.0.0-beta04...v4.0.0-beta05
                """.trimIndent(),
            ).changes,
        )
    }

    @Test
    fun `removes Full Changelog no match`() {
        assertEquals(
            """
                - 修复一些弱网环境下的细节问题
                - 修复启动时可能的崩溃
                - 修复识别电影剧集
            """.trimIndent(),
            Changelog(
                "", "",
                """
                - 修复一些弱网环境下的细节问题
                - 修复启动时可能的崩溃
                - 修复识别电影剧集
                """.trimIndent(),
            ).changes,
        )
    }

    @Test
    fun legacyReleaseShowsAllItemsWithoutDownloadMetadata() {
        val log = Changelog(
            "3.0.11", "",
            """
                Wynime 3.0.11 release.
                | 平台 | 下載 |
                | Android | [APK](https://example.com) |
                Windows 請完整解壓縮後執行
                ### 3.0.11 更新說明
                - 第一項
                * 第二項
                ----
                • 第三項
                - 第四項
                - [第五項](https://example.com)
                - https://example.com
                **Full Changelog**: https://example.com
            """.trimIndent(),
        )
        val version = NewVersion("3.0.11", listOf(log), emptyList(), "")
        assertEquals(listOf("第一項", "第二項", "第三項", "第四項", "第五項"), version.majorChanges)
    }

    @Test
    fun emptyReleaseHasNoItems() {
        assertEquals(emptyList(), Changelog("", "", "  ").items)
    }
}
