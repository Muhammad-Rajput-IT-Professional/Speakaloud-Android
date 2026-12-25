package com.speakaloud.app

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal class WebArticle(private val client: OkHttpClient = defaultClient) {
    fun newCall(url: HttpUrl): Call = client.newCall(Request.Builder().url(url)
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
        .header("Accept", "text/html,application/xhtml+xml")
        .build())

    data class Article(val title: String, val text: String)
    class HttpFailure(val status: Int) : IllegalArgumentException("The website returned HTTP $status.")
    class Unavailable : IllegalArgumentException("No readable article was found. Select the article text in your browser and share it instead.")

    companion object {
        private const val MAX_BYTES = 4_000_000L
        private val defaultClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
        private val clutter = Regex("(?i)(?:^|[\\s_-])(advert\\w*|ads?|social|share|sharing|related|recommended|" +
            "comments?|cookie\\w*|newsletter|subscription|promo)(?:$|[\\s_-])")

        fun sharedUrl(text: String?): HttpUrl? {
            val lines = text?.trim()?.lines()?.filter { it.isNotBlank() }.orEmpty()
            if (lines.size !in 1..2) return null
            if (lines.size == 2 && lines.first().length > 200) return null
            val url = lines.last().trim().toHttpUrlOrNull() ?: return null
            if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(lines.last().trim())) return null
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            if (lines.size == 2 && lines.first().contains(Regex("https?://", RegexOption.IGNORE_CASE))) return null
            return if (url.scheme == "http") url.newBuilder().scheme("https").build() else url
        }

        fun readResponse(response: Response): Article {
            if (!response.isSuccessful) throw HttpFailure(response.code)
            val body = requireNotNull(response.body) { "The website returned no page." }
            val type = body.contentType()
            require(type?.subtype in listOf("html", "xhtml+xml")) { "This link is not an HTML article." }
            require(body.contentLength() <= MAX_BYTES) { "This webpage is too large to import." }
            val source = body.source()
            source.request(MAX_BYTES + 1)
            require(source.buffer.size <= MAX_BYTES) { "This webpage is too large to import." }
            val html = source.readString(type?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
            return extract(html, response.request.url.toString())
        }

        fun extract(html: String, baseUrl: String): Article {
            // Some rendered sites put block elements inside paragraphs; HTML reparsing otherwise detaches their text.
            val normalized = Regex("(?is)<p\\b([^>]*)>(.*?)</p\\s*>").replace(html) { paragraph ->
                if (Regex("^\\s*<(div|section|ul|ol|table)\\b", RegexOption.IGNORE_CASE)
                        .containsMatchIn(paragraph.groupValues[2]))
                    "<div data-speakaloud-paragraph=\"true\"${paragraph.groupValues[1]}>${paragraph.groupValues[2]}</div>"
                else paragraph.value
            }
            val document = Jsoup.parse(normalized, baseUrl)
            document.select("script[type=application/ld+json]").forEach { script ->
                val structured = runCatching {
                    val json = script.data().trim()
                    structuredArticle(if (json.startsWith("[")) JSONArray(json) else JSONObject(json))
                }.getOrNull()
                if (structured != null) return structured
            }
            val title = document.selectFirst("meta[property=og:title]")?.attr("content")
                ?.takeIf { it.isNotBlank() } ?: document.selectFirst("h1")?.text()
                ?.takeIf { it.isNotBlank() } ?: document.title()
            document.select("script, style, noscript, svg, nav, footer, aside, form, button, " +
                "iframe, [hidden], [aria-hidden=true], [role=navigation], [role=banner], " +
                "[role=contentinfo], [role=dialog]").remove()
            document.allElements.filter { clutter.containsMatchIn("${it.id()} ${it.className()}") }
                .forEach(Element::remove)
            val candidates = linkedSetOf<Element>()
            val semantic = document.select("article, main, [role=main], [itemprop=articleBody], " +
                ".article-body, .article-content, .story-body, .story-content, .entry-content, .post-content")
            candidates += semantic
            document.select("p").filter { it.text().length >= 60 }.forEach { paragraph ->
                paragraph.parent()?.let {
                    candidates += it
                    it.parent()?.let(candidates::add)
                }
            }
            val chosen = (semantic.filter { score(it) >= 80 }.ifEmpty { candidates.toList() }).maxByOrNull(::score)
                ?.takeIf { score(it) >= 80 }
                ?: throw Unavailable()
            val explicitBody = chosen.select(".ci-html-content")
            val selected = if (explicitBody.sumOf { it.text().length } >= 80) explicitBody
                else chosen.select("h1, h2, h3, h4, h5, h6, p, li, blockquote, [data-speakaloud-paragraph]")
            val blocks = selected
                .filter { block ->
                    block.parents().takeWhile { it !== chosen }.none { parent ->
                        parent.tagName() in setOf("p", "li", "blockquote") || parent.hasAttr("data-speakaloud-paragraph") }
                }
                .map { it.text().replace('\u00a0', ' ').trim() }.filter { it.isNotBlank() }
            require(blocks.isNotEmpty()) { "The article has no readable paragraphs." }
            val cleanTitle = title.replace('\u00a0', ' ').trim()
            val paragraphs = if (cleanTitle.isNotBlank() && blocks.first() != cleanTitle)
                listOf(cleanTitle) + blocks else blocks
            val text = paragraphs.joinToString("\n\n")
            require(text.length <= 2_000_000) { "This article is too large to import." }
            return Article(cleanTitle, text)
        }

        private fun score(element: Element): Double {
            val paragraphs = element.select("p, [data-speakaloud-paragraph]").filter { it.text().length >= 40 }
            val length = paragraphs.sumOf { it.text().length }
            if (length == 0) return 0.0
            val linked = element.select("a").sumOf { it.text().length }
            val density = 1.0 - (linked.toDouble() / element.text().length.coerceAtLeast(1)).coerceIn(0.0, 1.0)
            return length * density * density + paragraphs.size * 20.0
        }

        private fun structuredArticle(value: Any?, depth: Int = 0): Article? {
            if (depth > 20) return null
            if (value is JSONArray) {
                for (index in 0 until value.length()) structuredArticle(value.opt(index), depth + 1)?.let { return it }
            } else if (value is JSONObject) {
                val type = value.opt("@type")?.toString().orEmpty()
                val body = value.optString("articleBody").trim()
                if (type.contains("Article") || type.contains("BlogPosting")) {
                    if (body.length in 80..2_000_000) {
                        val clean = Jsoup.parseBodyFragment(body).wholeText().replace('\u00a0', ' ').trim()
                        val title = Jsoup.parseBodyFragment(value.optString("headline")).text().trim()
                        return Article(title, listOf(title, clean).filter { it.isNotBlank() }.joinToString("\n\n"))
                    }
                }
                val keys = value.keys()
                while (keys.hasNext()) structuredArticle(value.opt(keys.next()), depth + 1)?.let { return it }
            }
            return null
        }
    }
}
