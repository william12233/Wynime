package com.wynime.app.data.network

import com.wynime.app.data.repository.RepositoryServiceUnavailableException
import com.wynime.models.SubjectRecommendationDto
import com.wynime.utils.xml.Html
import com.wynime.utils.xml.QueryParser

private val subjectTitle = QueryParser.parseSelector("h3 a.l")
private val subjectOriginalTitle = QueryParser.parseSelector("h3 small.grey")
private val subjectCover = QueryParser.parseSelector("a.subjectCover img")
private val pageLinks = QueryParser.parseSelector(".page_inner a.p")
private val pageNumber = Regex("""[?&]page=(\d+)""")
private val subjectPath = Regex("""/subject/([1-9]\d*)""")

internal fun parseBangumiTagPage(html: String, tag: String, page: Int): RecommendationPage<SubjectRecommendationDto> {
    val document = Html.parse(html, "https://bgm.tv/")
    val list = document.getElementById("browserItemList")
    if (list == null) {
        val missingTag = document.getElementsByClass("text").any { it.text() == "数据库中没有查询到这个 Tag" }
        if (missingTag) return RecommendationPage(emptyList())
        throw RepositoryServiceUnavailableException("Bangumi tag page has an unexpected layout")
    }
    val items = list.children().mapNotNull { row ->
        val title = row.select(subjectTitle).firstOrNull() ?: return@mapNotNull null
        val id = subjectPath.matchEntire(title.attr("href"))?.groupValues?.get(1)?.toLongOrNull()
            ?: return@mapNotNull null
        val displayName = title.text().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val originalName = row.select(subjectOriginalTitle).text()
        val imageUrl = row.select(subjectCover).firstOrNull()?.absUrl("src").orEmpty()
        SubjectRecommendationDto(
            subjectId = id,
            subjectName = originalName.ifBlank { displayName },
            subjectNameCn = displayName.takeIf { originalName.isNotBlank() }.orEmpty(),
            imageUrl = imageUrl.takeIf { it.startsWith("https://") }.orEmpty(),
            desc1 = tag,
            desc2 = "",
            uri = null,
        )
    }
    if (list.childrenSize() > 0 && items.isEmpty()) {
        throw RepositoryServiceUnavailableException("Bangumi tag page has no readable anime entries")
    }
    val hasNextPage = document.select(pageLinks).any { link ->
        pageNumber.find(link.attr("href"))?.groupValues?.get(1)?.toIntOrNull() == page + 1
    }
    return RecommendationPage(items, (page + 1).takeIf { hasNextPage })
}
