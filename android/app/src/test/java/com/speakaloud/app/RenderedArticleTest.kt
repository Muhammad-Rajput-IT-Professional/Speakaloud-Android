package com.speakaloud.app

import android.app.Activity
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RenderedArticleTest {
    private val html = "<article><h1>Cricket report</h1><p>The team won the cricket match " +
        "after a strong batting performance. The captain praised the players and their supporters.</p></article>"

    @Test fun renderedParagraphsAreImportedAndTheTemporaryWebViewIsDestroyed() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get().apply { setContentView(FrameLayout(this)) }
        var result: Result<WebArticle.Article>? = null
        val renderer = RenderedArticle(activity, { it.run() }) { result = it }
        try {
            renderer.load("https://example.org/report")
            val web = findWebView(activity.window.decorView)!!
            val shadow = shadowOf(web)
            assertFalse(web.settings.allowFileAccess)
            assertFalse(web.settings.allowContentAccess)
            shadow.webViewClient.onPageFinished(web, "https://example.org/report")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            shadow.lastEvaluatedJavascriptCallback.onReceiveValue(JSONObject.quote(html))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(result!!.getOrThrow().text.contains("Cricket report\n\nThe team"))
            assertTrue(shadow.wasDestroyCalled())
            assertNull(findWebView(activity.window.decorView))
        } finally {
            renderer.close()
            controller.pause().stop().destroy()
        }
    }

    @Test fun cancellationIgnoresLateJavascriptAndRemovesItsTimeout() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get().apply { setContentView(FrameLayout(this)) }
        var completed = false
        val renderer = RenderedArticle(activity, { it.run() }) { completed = true }
        try {
            renderer.load("https://example.org/report")
            val web = findWebView(activity.window.decorView)!!
            val shadow = shadowOf(web)
            shadow.webViewClient.onPageFinished(web, "https://example.org/report")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            val callback = shadow.lastEvaluatedJavascriptCallback
            renderer.close()
            callback.onReceiveValue(JSONObject.quote(html))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
            assertFalse(completed)
            assertTrue(shadow.wasDestroyCalled())
        } finally {
            renderer.close()
            controller.pause().stop().destroy()
        }
    }

    @Test fun forbiddenPageIsNotImportedAsAnArticleAndNonWebNavigationIsBlocked() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get().apply { setContentView(FrameLayout(this)) }
        var result: Result<WebArticle.Article>? = null
        val renderer = RenderedArticle(activity, { it.run() }) { result = it }
        try {
            renderer.load("https://example.org/report")
            val web = findWebView(activity.window.decorView)!!
            val client = shadowOf(web).webViewClient
            assertTrue(client.shouldOverrideUrlLoading(web, request("file:///private.txt")))
            assertFalse(client.shouldOverrideUrlLoading(web, request("https://example.org/report")))
            client.onReceivedHttpError(web, request("https://example.org/report"),
                WebResourceResponse("text/html", "UTF-8", 403, "Forbidden", emptyMap(),
                    ByteArrayInputStream(html.toByteArray())))
            assertEquals(403, (result!!.exceptionOrNull() as WebArticle.HttpFailure).status)
            assertNull(findWebView(activity.window.decorView))
        } finally {
            renderer.close()
            controller.pause().stop().destroy()
        }
    }

    private fun request(url: String) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    private fun findWebView(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount)
            findWebView(view.getChildAt(index))?.let { return it }
        return null
    }
}
