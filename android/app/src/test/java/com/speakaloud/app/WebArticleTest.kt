package com.speakaloud.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebArticleTest {
    private val paragraph = "The cricket team won the match after an excellent bowling performance. " +
        "The captain praised every player and thanked the supporters."
    private val html get() = """
        <html><head><title>Cricket news</title></head><body>
        <nav><p>Navigation and shopping links that must not be spoken.</p></nav>
        <article><h1>Cricket news</h1><p>$paragraph</p>
        <div class="advertisement"><p>Buy a subscription and watch our adverts.</p></div>
        <h2>What happened next</h2><p>The final wicket fell just before sunset &amp; the crowd celebrated.</p>
        <aside><p>Related stories should not be included.</p></aside></article>
        <footer>Copyright and site navigation</footer></body></html>
    """.trimIndent()

    @Before fun resetDraft() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("reader", Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteFile("draft.html")
    }

    @Test fun browserLinksAndTitlesAreImportedButSelectedProseIsNotMistakenForALink() {
        assertEquals("https://example.org/story", WebArticle.sharedUrl("https://example.org/story")?.toString())
        assertEquals("https://example.org/story", WebArticle.sharedUrl("Cricket news\nhttp://example.org/story")?.toString())
        assertNull(WebArticle.sharedUrl("Read this https://example.org/story"))
        assertNull(WebArticle.sharedUrl("First paragraph.\nSecond paragraph.\nhttps://example.org/story"))
        assertNull(WebArticle.sharedUrl("https://one.example\nhttps://two.example"))
        assertNull(WebArticle.sharedUrl("file:///document.txt"))
        assertNull(WebArticle.sharedUrl("https://user:password@example.org/"))
    }

    @Test fun articleExtractionKeepsParagraphsHeadingsAndEntitiesWithoutPageClutter() {
        val article = WebArticle.extract(html, "https://example.org/story")
        assertEquals("Cricket news\n\n$paragraph\n\nWhat happened next\n\n" +
            "The final wicket fell just before sunset & the crowd celebrated.", article.text)
    }

    @Test fun genericArticleContainersAndNestedQuotesDoNotRepeatText() {
        val article = WebArticle.extract("<html><head><title>News</title></head><body>" +
            "<div><p>$paragraph</p><blockquote><p>A quotation from the captain.</p></blockquote></div>" +
            "</body></html>", "https://example.org/")
        assertEquals("News\n\n$paragraph\n\nA quotation from the captain.", article.text)
    }

    @Test fun cricinfoRenderedBlockParagraphsKeepTheFullReportWithoutRelatedHeadlines() {
        val last = "The closing paragraph describes the final wicket and the result of the match."
        val article = WebArticle.extract("<article><h1>Cricket report</h1><p>Short match summary.</p>" +
            "<p class=\"ci-html-content\"><div>$paragraph</div></p>" +
            "<div><p>Unrelated news headline must not be included in the match report.</p></div>" +
            "<p class=\"ci-html-content\"><div><b>Second innings</b></div></p>" +
            "<p class=\"ci-html-content\"><div>$last</div></p></article>", "https://www.cricinfo.com/report")
        assertEquals("Cricket report\n\n$paragraph\n\nSecond innings\n\n$last", article.text)
    }

    @Test fun structuredNewsArticleBodyWorksWithoutRenderedArticleMarkup() {
        val article = WebArticle.extract("""<script type="application/ld+json">
            {"@graph":[{"@type":"NewsArticle","headline":"Cricket news","articleBody":"$paragraph"}]}
            </script><nav>Site navigation</nav>""", "https://example.org/")
        assertEquals("Cricket news\n\n$paragraph", article.text)
    }

    @Test fun redirectsImportHtmlAndNonArticlesAndOversizedPagesAreRejected() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/article"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(html))
            server.start()
            val client = OkHttpClient()
            client.newCall(Request.Builder().url(server.url("/redirect")).build()).execute().use {
                assertTrue(WebArticle.readResponse(it).text.contains(paragraph))
            }
            server.enqueue(MockResponse().setHeader("Content-Type", "application/pdf").setBody("not HTML"))
            client.newCall(Request.Builder().url(server.url("/pdf")).build()).execute().use {
                assertThrows(IllegalArgumentException::class.java) { WebArticle.readResponse(it) }
            }
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("x".repeat(4_000_001)))
            client.newCall(Request.Builder().url(server.url("/large")).build()).execute().use {
                assertThrows(IllegalArgumentException::class.java) { WebArticle.readResponse(it) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                WebArticle.extract("<html><p>Please enable JavaScript.</p></html>", "https://example.org/")
            }
        }
    }

    @Test fun sharedLinkLoadsIntoNotesArchivesTheOldDraftAndPreservesSelectedTextSharing() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(html))
            server.start()
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            try {
                val activity = controller.get()
                injectImporter(activity, server)
                val editor = editor(activity.window.decorView)!!
                val original = "Keep the original note before importing an article."
                editor.setText(original)
                controller.newIntent(shared("Cricket news\nhttps://example.org/story"))
                await { editor.text.contains(paragraph) }
                assertFalse(editor.text.contains("https://example.org"))
                assertEquals(0, editor.selectionStart)
                assertTrue(activity.getFileStreamPath("draft.html").readText().contains(paragraph))
                assertTrue(java.io.File(activity.filesDir, "library").listFiles().orEmpty()
                    .any { it.extension == "html" && it.readText().contains(original) })
                controller.newIntent(Intent(Intent.ACTION_PROCESS_TEXT).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_PROCESS_TEXT, "https://example.org/selected-text")
                })
                assertEquals("https://example.org/selected-text", editor.text.toString())
                assertEquals(1, server.requestCount)
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun failedAndSupersededImportsNeverReplaceTheCurrentNote() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(html)
                .setBodyDelay(500, TimeUnit.MILLISECONDS))
            server.start()
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            try {
                val activity = controller.get()
                injectImporter(activity, server)
                val editor = editor(activity.window.decorView)!!
                editor.setText("Keep this draft.")
                controller.newIntent(shared("https://example.org/blocked"))
                await { field("articleCall").get(activity) == null }
                assertEquals("Keep this draft.", editor.text.toString())
                controller.newIntent(shared("https://example.org/slow"))
                server.takeRequest(2, TimeUnit.SECONDS)
                server.takeRequest(2, TimeUnit.SECONDS)
                editor.setText("My newer edits must win.")
                Thread.sleep(700)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("My newer edits must win.", editor.text.toString())
                assertNull(field("articleCall").get(activity))
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun http403UsesRenderedArticleFallbackInsteadOfImmediatelyRejectingTheShare() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            server.start()
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            try {
                val activity = controller.get()
                injectImporter(activity, server)
                controller.newIntent(shared("https://example.org/report"))
                await { field("renderedArticle").get(activity) != null }
                fun webView(view: View): android.webkit.WebView? {
                    if (view is android.webkit.WebView) return view
                    if (view is ViewGroup) for (index in 0 until view.childCount)
                        webView(view.getChildAt(index))?.let { return it }
                    return null
                }
                val web = webView(activity.window.decorView)!!
                val shadow = shadowOf(web)
                shadow.webViewClient.onPageFinished(web, "https://example.org/report")
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350))
                shadow.lastEvaluatedJavascriptCallback.onReceiveValue(org.json.JSONObject.quote(html))
                await { editor(activity.window.decorView)!!.text.contains(paragraph) }
                assertNull(field("articleCall").get(activity))
                assertNull(field("renderedArticle").get(activity))
                assertTrue(shadow.wasDestroyCalled())
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    private fun injectImporter(activity: MainActivity, server: MockWebServer) {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
        }.build()
        field("webArticle").set(activity, WebArticle(client))
    }

    private fun shared(text: String) = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }

    private fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Article import did not finish." }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun editor(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) editor(view.getChildAt(index))?.let { return it }
        return null
    }
}
