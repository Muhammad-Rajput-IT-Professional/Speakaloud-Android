package com.speakaloud.app

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONTokener
import java.util.concurrent.Executor

internal class RenderedArticle(
    private val activity: Activity,
    private val worker: Executor,
    private val complete: (Result<WebArticle.Article>) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var scanning = false
    private var currentUrl = ""
    private val holder = FrameLayout(activity).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        alpha = 0f
    }
    private val webView = WebView(activity).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        isFocusable = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.scheme != "https"

            override fun onPageFinished(view: WebView, url: String) {
                if (closed) return
                currentUrl = url
                main.removeCallbacks(scan)
                main.postDelayed(scan, 300)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && response.statusCode >= 400) {
                    finish(Result.failure(WebArticle.HttpFailure(response.statusCode)))
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) finish(Result.failure(IllegalArgumentException(error.description.toString())))
            }
        }
    }
    private val scan = Runnable { scanPage() }
    private val timeout = Runnable { finish(Result.failure(WebArticle.Unavailable())) }

    fun load(url: String) {
        if (closed) return
        currentUrl = url
        val size = activity.resources.displayMetrics
        holder.addView(webView, FrameLayout.LayoutParams(size.widthPixels, size.heightPixels))
        activity.findViewById<ViewGroup>(android.R.id.content).addView(holder, ViewGroup.LayoutParams(1, 1))
        main.postDelayed(timeout, 30_000)
        webView.loadUrl(url)
    }

    private fun scanPage() {
        if (closed || scanning) return
        scanning = true
        webView.evaluateJavascript("(function(){return document.documentElement.outerHTML.slice(0,4000000);})()") { encoded ->
            if (closed) return@evaluateJavascript
            val url = currentUrl
            worker.execute {
                val result = runCatching {
                    val html = JSONTokener(encoded.orEmpty()).nextValue() as? String ?: throw WebArticle.Unavailable()
                    WebArticle.extract(html, url)
                }
                main.post {
                    if (closed) return@post
                    scanning = false
                    if (result.isSuccess) finish(result) else main.postDelayed(scan, 1_000)
                }
            }
        }
    }

    private fun finish(result: Result<WebArticle.Article>) {
        if (closed) return
        close()
        complete(result)
    }

    fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        (holder.parent as? ViewGroup)?.removeView(holder)
        webView.stopLoading()
        webView.destroy()
    }
}
