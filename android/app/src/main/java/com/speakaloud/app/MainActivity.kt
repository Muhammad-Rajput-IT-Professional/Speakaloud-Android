package com.speakaloud.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.Html
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowInsets
import android.widget.*
import com.speakaloud.app.speech.SpeechController
import com.speakaloud.app.speech.VoiceChoice
import java.io.File
import java.util.UUID
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.CompletableFuture

class MainActivity : Activity(), SpeechController.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val documents = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("reader", MODE_PRIVATE) }
    private val library by lazy { File(filesDir, "library").apply { mkdirs() } }
    private val rules by lazy { SpeechRules(this) }
    private lateinit var speech: SpeechController
    private lateinit var editor: EditText
    private lateinit var status: TextView
    private lateinit var heading: TextView
    private lateinit var voicesButton: Button
    private lateinit var pauseButton: ImageButton
    private lateinit var pageLabel: TextView
    private lateinit var pdfImage: PdfPageView
    private lateinit var pdfControls: FrameLayout
    private lateinit var formatting: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var speedButton: Button
    private var voices = emptyList<VoiceChoice>()
    private var selectedVoice: VoiceChoice? = null
    private var pdf: PdfDocument? = null
    private var pdfFile: File? = null
    private var contents = emptyList<Pair<String, Int>>()
    private var page = 0
    private var loading = false
    private var pdfBusy = false
    private var pdfGeneration = 0
    private var pdfCursor = 0
    private var speed = 1f
    private var playing = false
    private var paused = false
    private var readChunks = emptyList<ReadingText.Chunk>()
    private var chunkIndex = 0
    private var readingCursor = 0
    private var spokenChunk = ""
    private var sourceChunk = ""
    private var readingQueue = ReadingText.Queue("", emptyList())
    private var activePassage: ReadingText.Passage? = null
    private var pdfSpeech = PdfSpeechText.EMPTY
    private var currentPdfSpeech: PdfSpeechText? = null
    private var currentPronunciation: SpeechRules.SpokenText? = null
    private data class PageImage(val text: PdfPageText, val bitmap: Bitmap)
    private data class NextPage(
        val document: PdfDocument, val number: Int, val image: CompletableFuture<PageImage>,
    )
    private val nextPages = linkedMapOf<Int, NextPage>()
    private val visiblePageLoads = mutableSetOf<Int>()
    private var destroyed = false
    private var articleCall: okhttp3.Call? = null
    private var renderedArticle: RenderedArticle? = null
    private val webArticle = WebArticle()
    private var previewStatus: ((String) -> Unit)? = null
    private var previewFinished: (() -> Unit)? = null
    private var listContinuation: Pair<Int, String>? = null
    private var saveTask = Runnable { saveDraft() }
    private val background = Color.rgb(16, 24, 32)
    private val surface = Color.rgb(29, 42, 53)
    private val accent = Color.rgb(128, 203, 196)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speech = SpeechController(applicationContext, this)
        speed = prefs.getFloat("speed", 1f)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        buildUi()
        restoreDraft()
        speech.loadVoices { loaded ->
            if (!destroyed) {
                voices = loaded.sortedWith(compareBy({ it.engine }, { it.label }))
                val savedEngine = prefs.getString("voiceEngine", null)
                selectedVoice = voices.find { it.id == prefs.getString("voice", "") &&
                    (savedEngine == null || it.engine == savedEngine) }
                    ?: voices.firstOrNull { it.engine != "edge" && it.engine != "kokoro" && it.engine != "piper" }
                    ?: voices.firstOrNull()
                refreshVoice()
            }
        }
        if (savedInstanceState == null && intent.action in incomingActions) {
            receive(intent)
        } else {
            prefs.getString("pdfFile", null)?.let { name ->
                File(library, name).takeIf { it.isFile }?.let {
                    openPdf(it, prefs.getInt("pdfPage", 0))
                }
            }
        }
    }

    private fun buildUi() {
        val chrome = mutableListOf<View>()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(this@MainActivity.background)
            setPadding(dp(4), 0, dp(4), 0)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    val keyboard = insets.getInsets(WindowInsets.Type.ime())
                    view.setPadding(dp(4) + bars.left, bars.top, dp(4) + bars.right,
                        maxOf(bars.bottom, keyboard.bottom))
                    val visibility = if (insets.isVisible(WindowInsets.Type.ime())) View.GONE else View.VISIBLE
                    chrome.forEach { it.visibility = visibility }
                } else {
                    @Suppress("DEPRECATION")
                    view.setPadding(dp(4) + insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        dp(4) + insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        heading = label("Speakaloud", 16, Color.WHITE).apply {
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        voicesButton = button("Loading voices...") { chooseVoice() }.apply {
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
            contentDescription = "Choose voice, provider, language and gender"
        }
        pageLabel = label("", 13, Color.LTGRAY).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setSingleLine()
            contentDescription = "PDF page number; tap to go to a page"
            setOnClickListener { goToPage() }
            visibility = View.GONE
        }
        pdfControls = FrameLayout(this).apply {
            addView(button("<") { changePage(page - 1) }.apply { contentDescription = "Previous PDF page" },
                FrameLayout.LayoutParams(dp(48), dp(48), Gravity.LEFT))
            addView(button(">") { changePage(page + 1) }.apply { contentDescription = "Next PDF page" },
                FrameLayout.LayoutParams(dp(48), dp(48), Gravity.RIGHT))
            visibility = View.GONE
        }
        speedButton = button("${"%.2f".format(speed)}x") { chooseSpeed() }.apply {
            contentDescription = "Reading speed"
        }
        val toolbar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(button("Menu") { readerMenu() }, LinearLayout.LayoutParams(dp(64), -1))
            addView(FrameLayout(this@MainActivity).apply {
                addView(heading, FrameLayout.LayoutParams(-1, -1))
                addView(pageLabel, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(voicesButton, LinearLayout.LayoutParams(0, -1, 1.4f))
            addView(speedButton, LinearLayout.LayoutParams(dp(64), -1))
        }
        chrome += toolbar
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(48)))
        formatting = row(
            button("B") { format(StyleSpan(Typeface.BOLD)) },
            button("I") { format(StyleSpan(Typeface.ITALIC)) },
            button("U") { format(UnderlineSpan()) },
            button("H") {
                AlertDialog.Builder(this).setTitle("Heading").setItems(arrayOf("Heading 1", "Heading 2")) { _, which ->
                    format(RelativeSizeSpan(if (which == 0) 1.6f else 1.3f))
                }.show()
            },
            button("List") { insertList() }
        )
        root.addView(formatting, LinearLayout.LayoutParams(-1, dp(48)))
        val reader = FrameLayout(this)
        scroll = ScrollView(this).apply { isFillViewport = true }
        pdfImage = PdfPageView(this).apply {
            visibility = View.GONE
            continuous = prefs.getBoolean("continuousPdf", false)
            darkMode = prefs.getBoolean("pdfDarkMode", false)
            onWordDoubleTap = { offset ->
                if (!pdfBusy) readFromCursor(offset)
            }
            onResolutionChanged = { width -> renderZoom(width) }
            onVisiblePageChanged = { target ->
                pdf?.let { opened ->
                    stopReading(preserveAhead = true)
                    activateDisplayedPage(opened, target, pageText, false, restoreCursor = false)
                    prepareVisiblePages()
                }
            }
        }
        editor = EditText(this).apply {
            gravity = Gravity.TOP or Gravity.START
            hint = "Write a note, paste text, or share text here from another app."
            setHintTextColor(Color.GRAY)
            setTextColor(Color.rgb(235, 241, 245))
            textSize = 19f
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = rounded(surface)
            minLines = 8
            setHorizontallyScrolling(false)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!loading) {
                        cancelArticleImport()
                        if (before == 0 && count == 1 && s?.getOrNull(start) == '\n') {
                            val previous = s.subSequence(0, start).toString().substringAfterLast('\n')
                            val match = Regex("^(\\s*)(\\u2022|\\d+\\.) (.+)$").matchEntire(previous)
                            if (match != null) {
                                val marker = match.groupValues[2]
                                val next = if (marker == "\u2022") marker else "${marker.dropLast(1).toIntOrNull()?.plus(1) ?: 1}."
                                listContinuation = (start + 1) to "${match.groupValues[1]}$next "
                            }
                        }
                        if (playing) stopReading()
                        main.removeCallbacks(saveTask)
                        main.postDelayed(saveTask, 500)
                    }
                }
                override fun afterTextChanged(s: Editable?) {
                    listContinuation?.let { (offset, prefix) ->
                        listContinuation = null
                        loading = true
                        s?.insert(offset, prefix)
                        loading = false
                    }
                }
            })
        }
        scroll.addView(editor, FrameLayout.LayoutParams(-1, -2))
        reader.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        reader.addView(pdfImage, FrameLayout.LayoutParams(-1, -1))
        root.addView(reader, LinearLayout.LayoutParams(-1, 0, 1f))
        status = label("Choose a voice, then tap Read.", 12, Color.LTGRAY).apply {
            setPadding(dp(4), 0, dp(4), 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setMessage(text).setPositiveButton("Close", null).show()
            }
        }
        root.addView(status)
        fun icon(image: Int, description: String, action: () -> Unit) = ImageButton(this).apply {
            setImageResource(image)
            setColorFilter(Color.WHITE)
            contentDescription = description
            tooltipText = description
            background = rounded(surface)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { action() }
        }
        pauseButton = icon(android.R.drawable.ic_media_play, "Read", {
            if (playing) {
                paused = !paused
                if (paused) speech.pause() else speech.resume()
                refreshPlaybackButton()
            } else readFromCursor()
        })
        val navigation = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(icon(android.R.drawable.ic_media_previous, "Previous paragraph") { skip(true, backward = true) },
                LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(icon(android.R.drawable.ic_media_rew, "Previous sentence") { skip(false, backward = true) },
                LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(pauseButton, LinearLayout.LayoutParams(dp(48), -1))
            addView(icon(android.R.drawable.ic_media_ff, "Skip sentence") { skip(false) },
                LinearLayout.LayoutParams(dp(48), -1))
            addView(icon(android.R.drawable.ic_media_next, "Skip paragraph") { skip(true) },
                LinearLayout.LayoutParams(dp(48), -1))
        }
        val playback = FrameLayout(this).apply {
            addView(pdfControls, FrameLayout.LayoutParams(-1, dp(48)))
            addView(navigation, FrameLayout.LayoutParams(dp(240), dp(48), Gravity.CENTER))
        }
        root.addView(playback, LinearLayout.LayoutParams(-1, dp(48)))
        setContentView(root)
        if (Build.VERSION.SDK_INT < 30) {
            root.viewTreeObserver.addOnGlobalLayoutListener {
                val visible = Rect()
                root.getWindowVisibleDisplayFrame(visible)
                val visibility = if (root.rootView.height - visible.bottom > dp(180)) View.GONE else View.VISIBLE
                chrome.forEach { it.visibility = visibility }
            }
        }
        root.requestApplyInsets()
    }

    private fun label(text: String, size: Int, color: Int) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(4), 0, dp(4), 0)
        setOnClickListener { action() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(12).toFloat()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    private fun receive(incoming: Intent) {
        if (incoming.action !in incomingActions) return
        cancelArticleImport()
        stopReading()
        when (incoming.action) {
            Intent.ACTION_PROCESS_TEXT -> acceptText(incoming.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString())
            Intent.ACTION_SEND -> {
                if (incoming.type == "application/pdf") {
                    @Suppress("DEPRECATION")
                    val uri = incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                    uri?.let { importDocument(it, true) }
                } else {
                    val text = incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                    val url = WebArticle.sharedUrl(text)
                    if (url != null) importArticle(url) else acceptText(text)
                }
            }
            Intent.ACTION_VIEW -> incoming.data?.let { importDocument(it, incoming.type == "application/pdf") }
        }
    }

    private fun cancelArticleImport() {
        val call = articleCall ?: return
        call.cancel()
        articleCall = null
        renderedArticle?.close()
        renderedArticle = null
        if (!destroyed) onStatus("Article import cancelled.")
    }

    private fun importArticle(url: okhttp3.HttpUrl) {
        cancelArticleImport()
        val call = webArticle.newCall(url)
        articleCall = call
        onStatus("Loading article text...")
        documents.execute {
            val result = runCatching { call.execute().use(WebArticle::readResponse) }
            main.post {
                if (destroyed || articleCall !== call) return@post
                val error = result.exceptionOrNull()
                if (error is WebArticle.HttpFailure && error.status == 403 || error is WebArticle.Unavailable) {
                    onStatus("Loading article with Android's webpage renderer...")
                    try {
                        renderedArticle = RenderedArticle(this, documents) { rendered ->
                            if (!destroyed && articleCall === call) finishArticleImport(rendered)
                        }
                        renderedArticle!!.load(url.toString())
                    } catch (failure: Exception) {
                        finishArticleImport(Result.failure(failure))
                    }
                } else finishArticleImport(result)
            }
        }
    }

    private fun finishArticleImport(result: Result<WebArticle.Article>) {
        articleCall = null
        renderedArticle?.close()
        renderedArticle = null
        result.fold({ article ->
            acceptText(article.text)
            onStatus("Article imported. Tap Read to listen.")
        }, { error ->
            val message = if (error is WebArticle.HttpFailure && error.status == 403)
                "This website blocks article downloads from Speakaloud. In Firefox, select the article text " +
                    "and share it to Speakaloud, or copy and paste it into Notes."
            else "Cannot import article: ${error.message}"
            onError(message)
        })
    }

    private fun acceptText(text: String?) {
        if (text.isNullOrBlank()) {
            onStatus("No readable text was provided.")
            return
        }
        if (text.length > 2_000_000) {
            onError("This text is too large. Share a smaller section.")
            return
        }
        archiveDraft()
        showNotes()
        editor.setText(text)
        editor.setSelection(0)
        saveDraft()
        onStatus("Text received. Tap Read to listen.")
    }

    private fun showNotes() {
        cancelArticleImport()
        stopReading()
        closePdf()
        pdfFile = null
        prefs.edit().remove("pdfFile").apply()
        pdfImage.clear()
        pdfImage.visibility = View.GONE
        pdfControls.visibility = View.GONE
        pageLabel.visibility = View.GONE
        heading.visibility = View.VISIBLE
        scroll.visibility = View.VISIBLE
        formatting.visibility = View.VISIBLE
        editor.setTextIsSelectable(false)
        editor.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        editor.isFocusableInTouchMode = true
        editor.isCursorVisible = true
        editor.isClickable = true
        editor.isLongClickable = true
        heading.text = "Speakaloud"
        restoreDraft()
    }

    private fun restoreDraft() {
        loading = true
        val draft = File(filesDir, "draft.html")
        val html = if (draft.exists()) draft.readText() else ""
        editor.setText(Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT))
        editor.setSelection(prefs.getInt("cursor", 0).coerceIn(0, editor.length()))
        loading = false
    }

    private fun saveDraft() {
        if (pdfFile != null || !::editor.isInitialized) return
        val draft = SpannableStringBuilder(editor.text)
        draft.getSpans(0, draft.length, BackgroundColorSpan::class.java).forEach { draft.removeSpan(it) }
        File(filesDir, "draft.html").writeText(Html.toHtml(draft, Html.TO_HTML_PARAGRAPH_LINES_CONSECUTIVE))
        prefs.edit().putInt("cursor", editor.selectionStart.coerceAtLeast(0)).apply()
    }

    private fun archiveDraft() {
        saveDraft()
        val draft = File(filesDir, "draft.html")
        if (draft.exists()) {
            val html = draft.readText()
            if (Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).isNotBlank()) {
                File(library, "Note-${System.currentTimeMillis()}.html").writeText(html)
            }
        }
    }

    private fun format(span: Any) {
        if (pdfFile != null) return
        val start = editor.selectionStart.coerceAtLeast(0)
        val end = editor.selectionEnd.coerceAtLeast(start)
        if (start == end) {
            onStatus("Select text to format it.")
            return
        }
        editor.text.setSpan(span, start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        saveDraft()
    }

    private fun insertList() {
        AlertDialog.Builder(this).setTitle("List style").setItems(arrayOf("Bullets", "Numbered")) { _, which ->
            val start = editor.selectionStart.coerceAtLeast(0)
            val end = editor.selectionEnd.coerceAtLeast(start)
            val lines = editor.text.substring(start, end).split('\n')
            val value = lines.mapIndexed { i, line -> "${if (which == 0) "\u2022" else "${i + 1}."} $line" }.joinToString("\n")
            editor.text.replace(start, end, value)
        }.show()
    }

    private fun chooseVoice() {
        if (voices.isEmpty()) {
            onStatus("Voice discovery is still running. Check Android text-to-speech settings if none appear.")
            return
        }
        val actions = object : VoicePickerDialog.Actions {
            override fun models(callback: (List<com.speakaloud.app.speech.LocalModelInfo>) -> Unit) =
                speech.localModels(callback)

            override fun preview(voice: VoiceChoice, status: (String) -> Unit, finished: () -> Unit) {
                stopReading()
                previewStatus = status
                previewFinished = finished
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                speech.speak("Hello! This is a sample of the selected voice. Enjoy listening to your books.", voice, 1f)
            }

            override fun stopPreview() {
                if (previewStatus != null) speech.stop()
                previewStatus = null
                previewFinished = null
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            override fun delete(voice: VoiceChoice?, completed: (String) -> Unit) {
                stopReading()
                speech.deleteLocalModels(voice?.id, completed)
            }
        }
        VoicePickerDialog.show(this, voices, selectedVoice?.id, actions, selectedVoice?.engine) { voice ->
            stopReading()
            selectedVoice = voice
            prefs.edit().putString("voice", voice.id).putString("voiceEngine", voice.engine).apply()
            refreshVoice()
            onStatus(when (selectedVoice!!.engine) {
                "edge" -> "Edge cloud sends text to Microsoft when you press Read. Internet required."
                "kokoro", "piper" -> "Local neural voice. First Read downloads its model; later playback works offline."
                else -> "Android voice selected. Offline availability depends on the voice's installed language data."
            })
        }
    }

    private fun voiceLabel(voice: VoiceChoice): String = when (voice.engine) {
        "edge" -> "Edge cloud \u00b7 ${voice.label}"
        "kokoro" -> "Kokoro \u00b7 ${voice.label}"
        "piper" -> "Piper \u00b7 ${voice.label}"
        else -> voice.label
    }

    private fun refreshVoice() { voicesButton.text = selectedVoice?.let { voiceLabel(it) } ?: "Choose a voice" }

    private fun readingText(): String = if (pdfFile != null) pdfImage.pageText.text else editor.text.toString()

    private fun refreshPlaybackButton() {
        if (!::pauseButton.isInitialized) return
        val running = playing && !paused
        pauseButton.setImageResource(if (running) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        pauseButton.contentDescription = if (running) "Pause" else if (playing) "Resume" else "Read"
        pauseButton.tooltipText = pauseButton.contentDescription
    }

    private fun readFromCursor(pdfStart: Int? = null) {
        if (pdfBusy) return
        val voice = selectedVoice ?: run { onStatus("Please choose an available voice first."); return }
        val text = readingText()
        val start = (if (pdfFile != null) pdfStart ?: pdfCursor else editor.selectionStart).coerceIn(0, text.length)
        val end = if (pdfFile != null) start else editor.selectionEnd.coerceIn(start, text.length)
        readChunks = if (pdfFile != null) {
            pdfSpeech = PdfSpeechText.prepare(pdfImage.pageText, voice.languageTag)
            pdfSpeech.chunks(0, speechLocale(voice))
        } else if (end > start) {
            ReadingText.chunks(text.substring(start, end)).map { ReadingText.Chunk(start + it.start, start + it.end) }
        } else ReadingText.chunks(text, locale = speechLocale(voice))
        if (readChunks.none { it.end > start }) {
            speech.stop(preservePrepared = true)
            if (pdfFile != null && page + 1 < (pdf?.pageCount ?: 0)) {
                playing = true
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                finishPage()
            } else onStatus(if (pdfFile != null) "No text matching this voice remains on the page."
                else "No text at the cursor. Move the cursor to the beginning, or paste something to read.")
            return
        }
        chunkIndex = 0
        playing = true
        paused = false
        refreshPlaybackButton()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        speakChunk(voice, start)
    }

    private fun speakChunk(voice: VoiceChoice, sourceStart: Int = readChunks.getOrNull(chunkIndex)?.start ?: Int.MAX_VALUE) {
        val raw = readingText()
        readingQueue = ReadingText.queue(readChunks, 0, { chunk ->
            if (pdfFile != null) pdfSpeech.withinSource(chunk.start, chunk.end).text
            else raw.substring(chunk.start, chunk.end)
        }, rules::apply)
        activePassage = null
        val offset = spokenOffset(sourceStart)
        val first = offset?.let { readingQueue.passageAt(it) }
        if (first == null) {
            finishPage()
            return
        }
        activatePassage(first)
        readingCursor = sourceStart
        if (pdfFile != null) pdfCursor = sourceStart
        speech.speak(readingQueue.text, voice, speed, offset)
        if (paused) speech.pause()
        prepareFollowingPage(voice)
    }

    private fun spokenOffset(sourceOffset: Int): Int? {
        readingQueue.passages.forEach { passage ->
            val chunk = readChunks[passage.sourceIndex]
            if (chunk.end <= sourceOffset) return@forEach
            val local = if (pdfFile != null) pdfSpeech.withinSource(chunk.start, chunk.end).offsetAt(sourceOffset)
                else (sourceOffset - chunk.start).coerceIn(0, passage.source.length)
            val offset = rules.transform(passage.source).offsetAt(local)
            if (offset < passage.spoken.length) return passage.start + offset
        }
        return null
    }

    private fun activatePassage(passage: ReadingText.Passage) {
        if (activePassage === passage) return
        activePassage = passage
        chunkIndex = passage.sourceIndex
        val chunk = readChunks[chunkIndex]
        readingCursor = chunk.start
        currentPdfSpeech = if (pdfFile != null) pdfSpeech.withinSource(chunk.start, chunk.end) else null
        sourceChunk = passage.source
        spokenChunk = passage.spoken
        currentPronunciation = rules.transform(sourceChunk)
        if (pdfFile != null) {
            pdfCursor = chunk.start
            prefs.edit().putInt("pdfCursor:${pdfFile!!.name}", chunk.start).apply()
        } else editor.setSelection(chunk.start)
        val mapped = currentPdfSpeech
        if (mapped != null) pdfImage.highlightRanges(mapped.sourceRanges())
        else highlight(chunk.start, chunk.end, false)
    }

    private fun speechLocale(voice: VoiceChoice): Locale =
        voice.languageTag?.let { Locale.forLanguageTag(it.replace('_', '-')) } ?: Locale.getDefault()

    override fun onDone() {
        if (finishPreview("Preview finished.")) return
        if (!playing) return
        finishPage()
    }

    private fun finishPage() {
        if (pdfFile != null && page + 1 < (pdf?.pageCount ?: 0)) {
            loadPage(page + 1, autoRead = true)
        } else {
            stopReading()
            onStatus("Finished reading.")
        }
    }

    private fun skip(paragraph: Boolean, backward: Boolean = false) {
        if (!playing) return
        val current = if (pdfFile != null) pdfCursor else readingCursor
        val target = if (paragraph) {
            val starts = if (pdfFile != null) pdfImage.pageText.paragraphStarts()
                else ReadingText.paragraphStarts(readingText())
            if (backward) {
                val currentStart = starts.lastOrNull { it <= current }
                currentStart?.let { start -> starts.lastOrNull { it < start } }
            } else starts.firstOrNull { it > current }
        } else {
            val locale = selectedVoice?.let(::speechLocale) ?: Locale.getDefault()
            val text = if (pdfFile != null) pdfSpeech.text else readingText()
            val sourceOffset = if (pdfFile != null) pdfSpeech.offsetAt(current) else current
            val start = if (backward) ReadingText.previousSentenceStart(text, sourceOffset, locale)
                else ReadingText.nextSentenceStart(text, sourceOffset, locale)
            if (pdfFile != null) start?.let { pdfSpeech.sourceRanges(it, it + 1).firstOrNull()?.first }
            else start
        }
        if (backward && target == null) return
        paused = false
        refreshPlaybackButton()
        val offset = target?.let(::spokenOffset)
        if (offset == null) {
            if (backward) return
            speech.stop(preservePrepared = true)
            finishPage()
        } else {
            activatePassage(readingQueue.passageAt(offset)!!)
            readingCursor = target
            if (pdfFile != null) pdfCursor = target
            selectedVoice?.let { speech.speak(readingQueue.text, it, speed, offset) }
        }
    }

    private fun stopReading(preserveAhead: Boolean = false) {
        playing = false
        paused = false
        currentPdfSpeech = null
        currentPronunciation = null
        activePassage = null
        readingQueue = ReadingText.Queue("", emptyList())
        if (!preserveAhead) clearFollowingPage()
        speech.stop(preservePrepared = preserveAhead)
        refreshPlaybackButton()
        if (::editor.isInitialized) clearHighlight()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun clearHighlight() {
        pdfImage.highlight(0, 0, false)
        editor.text.getSpans(0, editor.length(), BackgroundColorSpan::class.java).forEach { editor.text.removeSpan(it) }
    }

    override fun onRange(start: Int, end: Int) {
        if (previewStatus != null || !playing) return
        val passage = readingQueue.passageAt(start) ?: return
        activatePassage(passage)
        val chunk = readChunks[chunkIndex]
        val localStart = (start - passage.start).coerceAtLeast(0)
        val localEnd = (end - passage.start).coerceAtMost(spokenChunk.length)
        val sourceRange = currentPronunciation?.sourceRange(localStart, localEnd) ?: return
        val mapped = currentPdfSpeech
        if (mapped != null) {
            val ranges = mapped.sourceRanges(sourceRange.first, sourceRange.last + 1)
            pdfImage.highlightRanges(ranges)
            ranges.firstOrNull()?.let {
                pdfCursor = it.first
                pdfFile?.let { file -> prefs.edit().putInt("pdfCursor:${file.name}", pdfCursor).apply() }
            }
        } else {
            readingCursor = chunk.start + sourceRange.first
            highlight(readingCursor, chunk.start + sourceRange.last + 1, true)
        }
    }

    private fun highlight(start: Int, end: Int, word: Boolean) {
        if (pdfFile != null) {
            pdfImage.highlight(start, end)
            if (word) {
                pdfCursor = start
                prefs.edit().putInt("pdfCursor:${pdfFile!!.name}", start).apply()
            }
            return
        }
        clearHighlight()
        if (start >= end || end > editor.length()) return
        editor.text.setSpan(BackgroundColorSpan(if (word) Color.rgb(120, 104, 0) else Color.rgb(43, 82, 105)),
            start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        editor.layout?.let { layout ->
            val y = editor.top + layout.getLineTop(layout.getLineForOffset(start))
            if (y < scroll.scrollY || y > scroll.scrollY + scroll.height - dp(90)) {
                scroll.smoothScrollTo(0, (y - dp(40)).coerceAtLeast(0))
            }
        }
    }

    override fun onStatus(message: String) {
        previewStatus?.let { it(message); return }
        if (!destroyed && ::status.isInitialized) status.text = message
    }

    private fun finishPreview(message: String): Boolean {
        val callback = previewStatus ?: return false
        callback(message)
        val finished = previewFinished
        previewStatus = null
        previewFinished = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        finished?.invoke()
        return true
    }

    override fun onError(message: String) {
        if (destroyed) return
        if (finishPreview(message)) return
        stopReading()
        status.text = message
        AlertDialog.Builder(this).setTitle("Speakaloud").setMessage(message).setPositiveButton("OK", null).show()
    }

    private fun pickDocument() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "text/plain"))
        }, 10)
    }

    @Deprecated("Activity result API retained for framework-only activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 10 && resultCode == RESULT_OK) {
            data?.data?.let { uri -> importDocument(uri, contentResolver.getType(uri) == "application/pdf") }
        }
    }

    private fun importDocument(uri: Uri, isPdf: Boolean) {
        cancelArticleImport()
        if (uri.scheme != "content") {
            onError("Open documents using Android's file picker.")
            return
        }
        if (pdfBusy) return
        stopReading()
        onStatus("Importing document...")
        documents.execute {
            var imported: File? = null
            try {
                val displayName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }.orEmpty().substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} _.-]"), "_")
                    .take(80).ifBlank { if (isPdf) "PDF" else "Text" }
                val file = File(library, "$displayName-${UUID.randomUUID().toString().take(8)}.${if (isPdf) "pdf" else "txt"}")
                imported = file
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Cannot open the shared document." }
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= if (isPdf) 150_000_000 else 8_000_000) { "Document is too large." }
                            output.write(buffer, 0, n)
                        }
                    }
                }
                val text = if (!isPdf) file.readText() else null
                main.post {
                    if (!destroyed) {
                        if (isPdf) openPdf(file) else acceptText(text)
                    }
                }
            } catch (error: Exception) {
                imported?.delete()
                main.post { onError("Cannot import document: ${error.message}") }
            }
        }
    }

    private fun openPdf(file: File, initialPage: Int = 0) {
        cancelArticleImport()
        saveDraft()
        stopReading()
        closePdf()
        pdfFile = file
        val generation = pdfGeneration
        pdfBusy = true
        onStatus("Opening PDF...")
        formatting.visibility = View.GONE
        scroll.visibility = View.GONE
        pdfImage.clear()
        pdfImage.visibility = View.VISIBLE
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(editor.windowToken, 0)
        editor.clearFocus()
        documents.execute {
            try {
                val opened = PdfDocument(applicationContext, file)
                val outline = runCatching { opened.contents() }.getOrDefault(emptyList())
                main.post {
                    if (destroyed || generation != pdfGeneration) {
                        opened.close()
                    } else {
                        pdf = opened
                        contents = outline
                        page = initialPage.coerceIn(0, opened.pageCount - 1)
                        pdfControls.visibility = View.VISIBLE
                        pageLabel.visibility = View.VISIBLE
                        heading.visibility = View.GONE
                        pdfImage.visibility = View.VISIBLE
                        loadPage(page)
                    }
                }
            } catch (error: Exception) {
                main.post {
                    if (destroyed || generation != pdfGeneration) return@post
                    pdfBusy = false
                    showNotes()
                    onError("Cannot open PDF: ${error.message}")
                }
            }
        }
    }

    private fun changePage(target: Int) {
        if (pdfBusy || target !in 0 until (pdf?.pageCount ?: 0)) return
        stopReading(preserveAhead = true)
        loadPage(target)
    }

    private fun loadPage(target: Int, autoRead: Boolean = false) {
        val opened = pdf ?: return
        pdfBusy = true
        val prepared = nextPages[target]?.takeIf { autoRead && it.document === opened }
        if (prepared != null) {
            prepared.image.whenComplete { image, error ->
                if (destroyed || pdf !== opened) return@whenComplete
                if (prepared.image.isCancelled) {
                    pdfBusy = false
                    return@whenComplete
                }
                if (nextPages[target] === prepared) nextPages.remove(target)
                if (error != null) loadPage(target, autoRead)
                else displayPage(opened, target, image, autoRead)
            }
            return
        }
        val width = pdfImage.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        onStatus("Loading page ${target + 1}...")
        documents.execute {
            try {
                val text = opened.text(target)
                val bitmap = opened.render(target, width)
                main.post {
                    if (destroyed || pdf !== opened) {
                        bitmap.recycle()
                        return@post
                    }
                    displayPage(opened, target, PageImage(text, bitmap), autoRead)
                }
            } catch (error: Exception) {
                main.post {
                    if (!destroyed && pdf === opened) {
                        pdfBusy = false
                        onError("Cannot read page: ${error.message}")
                    }
                }
            }
        }
    }

    private fun displayPage(opened: PdfDocument, target: Int, image: PageImage, autoRead: Boolean) {
        pdfImage.setPage(image.text, image.bitmap, target)
        activateDisplayedPage(opened, target, image.text, autoRead)
        prepareVisiblePages()
    }

    private fun activateDisplayedPage(
        opened: PdfDocument, target: Int, text: PdfPageText, autoRead: Boolean, restoreCursor: Boolean = true,
    ) {
        page = target
        pdfBusy = false
        heading.text = pdfFile!!.nameWithoutExtension.substringBeforeLast('-')
        pageLabel.text = "${page + 1} / ${opened.pageCount}"
        val savedPage = prefs.getInt("pdfPage:${pdfFile!!.name}", -1)
        pdfCursor = if (restoreCursor && !autoRead && savedPage == target)
            prefs.getInt("pdfCursor:${pdfFile!!.name}", 0).coerceIn(0, text.text.length) else 0
        if (pdfCursor > 0) pdfImage.highlight(pdfCursor, pdfCursor + 1)
        prefs.edit().putString("pdfFile", pdfFile!!.name).putInt("pdfPage", page)
            .putInt("pdfPage:${pdfFile!!.name}", page).apply()
        onStatus(if (text.text.isBlank()) "No selectable text on this page. Scanned PDFs need OCR."
            else if (pdfImage.continuous) "Continuous PDF. Scroll through pages; double-tap a word to read."
            else "Double-tap a word to read. Drag to scroll; use the bottom-right arrows to turn pages.")
        if (autoRead && playing) {
            pdfSpeech = PdfSpeechText.prepare(text, selectedVoice?.languageTag)
            readChunks = pdfSpeech.chunks(0, selectedVoice?.let { speechLocale(it) } ?: Locale.getDefault())
            chunkIndex = 0
            selectedVoice?.let { speakChunk(it) }
        }
    }

    private fun prepareVisiblePages() {
        val opened = pdf ?: return
        if (!pdfImage.continuous) return
        val generation = pdfGeneration
        val width = pdfImage.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        (maxOf(0, page - 2)..minOf(opened.pageCount - 1, page + 2)).forEach { target ->
            if (pdfImage.hasPage(target) || !visiblePageLoads.add(target)) return@forEach
            documents.execute {
                try {
                    val text = opened.text(target)
                    val bitmap = opened.render(target, width)
                    main.post {
                        if (generation == pdfGeneration) visiblePageLoads.remove(target)
                        if (destroyed || pdf !== opened || generation != pdfGeneration) bitmap.recycle()
                        else pdfImage.addPage(target, text, bitmap)
                    }
                } catch (_: Exception) {
                    main.post { if (generation == pdfGeneration) visiblePageLoads.remove(target) }
                }
            }
        }
    }

    private fun prepareFollowingPage(voice: VoiceChoice) {
        val opened = pdf ?: return
        if (!playing) return
        val targets = (page + 1..minOf(page + 2, opened.pageCount - 1)).toSet()
        nextPages.keys.filter { it !in targets }.forEach { recyclePage(nextPages.remove(it)!!) }
        val width = pdfImage.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        targets.filter { it !in nextPages }.forEach { target ->
            val future = CompletableFuture<PageImage>()
            nextPages[target] = NextPage(opened, target, future)
            documents.execute {
                try {
                    if (future.isCancelled) return@execute
                    val image = PageImage(opened.text(target), opened.render(target, width))
                    main.post {
                        if (destroyed || pdf !== opened || future.isCancelled) {
                            image.bitmap.recycle()
                            future.cancel(false)
                        } else {
                            future.complete(image)
                            if (playing && selectedVoice?.id == voice.id) preparePageSpeech(voice)
                        }
                    }
                } catch (error: Exception) {
                    main.post { future.completeExceptionally(error) }
                }
            }
        }
        preparePageSpeech(voice)
    }

    private fun preparePageSpeech(voice: VoiceChoice) {
        val texts = nextPages.toSortedMap().values
            .takeWhile { it.image.isDone && !it.image.isCompletedExceptionally }
            .map { prepared ->
                val mapped = PdfSpeechText.prepare(prepared.image.getNow(null)!!.text, voice.languageTag)
                val chunks = mapped.chunks(0, speechLocale(voice))
                ReadingText.queue(chunks, 0, { mapped.withinSource(it.start, it.end).text }, rules::apply).text
            }
        speech.prepareAhead(texts, voice, speed)
    }

    private fun clearFollowingPage() {
        val unused = nextPages.values.toList()
        nextPages.clear()
        unused.forEach(::recyclePage)
    }

    private fun recyclePage(prepared: NextPage) {
        if (prepared.image.isDone && !prepared.image.isCompletedExceptionally) {
            prepared.image.getNow(null)?.bitmap?.recycle()
        } else prepared.image.cancel(false)
    }

    private fun closePdf() {
        clearFollowingPage()
        visiblePageLoads.clear()
        pdfGeneration++
        val old = pdf
        pdf = null
        contents = emptyList()
        pdfSpeech = PdfSpeechText.EMPTY
        currentPdfSpeech = null
        pdfBusy = false
        if (old != null) documents.execute { old.close() }
    }

    private fun renderZoom(width: Int) {
        val opened = pdf ?: return
        if (pdfBusy) return
        val target = page
        documents.execute {
            try {
                val bitmap = opened.render(target, width)
                main.post {
                    if (!destroyed && pdf === opened && page == target && !pdfBusy) pdfImage.replaceBitmap(bitmap)
                    else bitmap.recycle()
                }
            } catch (_: Exception) {
                // Keep the existing page if a higher-resolution render is no longer available.
            }
        }
    }

    private fun readerMenu() {
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "Open document" to ::pickDocument,
            "Library" to ::showLibrary,
        )
        if (pdfFile != null) {
            actions += "Notes" to ::showNotes
            actions += "PDF options" to ::pdfOptions
        }
        actions += "Tools" to ::more
        AlertDialog.Builder(this).setTitle("Speakaloud")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }.show()
    }

    private fun pdfOptions() {
        val options = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(Switch(this@MainActivity).apply {
                text = "Dark PDF"
                minHeight = dp(48)
                isChecked = pdfImage.darkMode
                setOnCheckedChangeListener { _, checked ->
                    pdfImage.darkMode = checked
                    prefs.edit().putBoolean("pdfDarkMode", checked).apply()
                }
            }, LinearLayout.LayoutParams(-1, -2))
            addView(Switch(this@MainActivity).apply {
                text = "Continuous scrolling"
                minHeight = dp(48)
                isChecked = pdfImage.continuous
                setOnCheckedChangeListener { _, checked ->
                    pdfImage.continuous = checked
                    prefs.edit().putBoolean("continuousPdf", checked).apply()
                    prepareVisiblePages()
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        val dialog = AlertDialog.Builder(this).setTitle("PDF options")
            .setView(ScrollView(this).apply { addView(options) }).setPositiveButton("Done", null).create()
        options.addView(button("Table of contents") { dialog.dismiss(); showContents() },
            LinearLayout.LayoutParams(-1, dp(48)))
        options.addView(button("Fit page width") { pdfImage.fitWidth(); dialog.dismiss() },
            LinearLayout.LayoutParams(-1, dp(48)))
        dialog.show()
    }

    private fun showContents() {
        if (contents.isEmpty()) onStatus("This document has no table of contents.")
        else AlertDialog.Builder(this).setTitle("Contents")
            .setItems(contents.map { it.first }.toTypedArray()) { _, index -> changePage(contents[index].second) }.show()
    }

    private fun goToPage() {
        val count = pdf?.pageCount ?: return
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((page + 1).toString())
            selectAll()
        }
        val dialog = AlertDialog.Builder(this).setTitle("Go to page (1-$count)").setView(input)
            .setPositiveButton("Go", null).setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val number = input.text.toString().toIntOrNull()
                if (number == null || number !in 1..count) input.error = "Enter a page from 1 to $count"
                else { changePage(number - 1); dialog.dismiss() }
            }
        }
        dialog.show()
    }

    private fun chooseSpeed() {
        val title = label("Speed: ${"%.2f".format(speed)}x", 18, Color.WHITE)
        val seek = SeekBar(this).apply {
            max = 250
            progress = ((speed - 0.5f) * 100).toInt()
            contentDescription = "Speech speed"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    speed = (progress + 50) / 100f
                    title.text = "Speed: ${"%.2f".format(speed)}x"
                    speedButton.text = "${"%.2f".format(speed)}x"
                    prefs.edit().putFloat("speed", speed).apply()
                    if (fromUser && playing) stopReading()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addView(title)
            addView(seek)
        }
        AlertDialog.Builder(this).setTitle("Reading speed").setView(container).setPositiveButton("Done", null).show()
    }

    private fun showLibrary() {
        LibraryDialog.show(this,
            load = {
                library.listFiles()?.filter { it.isFile && it.extension in listOf("pdf", "html", "txt") }
                    ?.sortedByDescending { it.lastModified() }.orEmpty()
            },
            open = { file ->
                if (file.extension == "pdf") openPdf(file, prefs.getInt("pdfPage:${file.name}", 0))
                else {
                    archiveDraft()
                    showNotes()
                    editor.setText(if (file.extension == "html")
                        Html.fromHtml(file.readText(), Html.FROM_HTML_MODE_COMPACT) else file.readText())
                    editor.setSelection(0)
                    saveDraft()
                }
            },
            delete = ::deleteLibraryFiles,
        )
    }

    private fun deleteLibraryFiles(files: List<File>, completed: (String) -> Unit) {
        val targets = files.distinct()
        if (targets.any { it.canonicalFile.parentFile != library.canonicalFile ||
                it.extension !in listOf("pdf", "html", "txt") }
        ) {
            completed("Only documents in this app's library can be removed.")
            return
        }
        if (pdfFile in targets) showNotes()
        documents.execute {
            val removed = targets.filter { runCatching { it.isFile && it.delete() }.getOrDefault(false) }
            prefs.edit().apply {
                removed.forEach { file ->
                    remove("pdfPage:${file.name}")
                    remove("pdfCursor:${file.name}")
                }
            }.apply()
            main.post {
                if (destroyed) return@post
                val failed = targets.size - removed.size
                val message = if (failed == 0) "${removed.size} library item(s) removed."
                    else "${removed.size} removed; $failed could not be removed."
                onStatus(message)
                completed(message)
            }
        }
    }

    private fun more() {
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            "Paste clipboard" to {
                val clipboard = getSystemService(ClipboardManager::class.java)
                if (clipboard.hasPrimaryClip() &&
                    clipboard.primaryClipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true
                ) {
                    acceptText(clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString())
                } else onStatus("Copy some text first.")
            }
        )
        if (pdfFile == null) actions += "Save note to library" to {
            archiveDraft()
            onStatus("Note saved to library.")
        }
        actions += (if (pdfFile == null) "Share text" else "Share page text") to {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, readingText())
            }, "Share text"))
        }
        actions += "Pronunciation rules" to ::editRules
        actions += "Android voice settings" to {
            try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            catch (_: Exception) { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
        }
        actions += "Clear audio cache" to {
            stopReading()
            speech.clearAudioCache()
            onStatus("Audio cache cleared.")
        }
        AlertDialog.Builder(this).setTitle("Tools")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }.show()
    }

    private fun editRules() {
        PronunciationDialog.show(this, rules, object : PronunciationDialog.Actions {
            override fun preview(text: String, status: (String) -> Unit, finished: () -> Unit) {
                stopReading()
                val voice = selectedVoice
                if (voice == null) {
                    status("Choose a voice in the reader first.")
                    finished()
                    return
                }
                previewStatus = status
                previewFinished = finished
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                speech.speak(text, voice, speed)
            }

            override fun stopPreview() {
                if (previewStatus == null) return
                speech.stop()
                previewStatus = null
                previewFinished = null
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }) {
            stopReading()
            onStatus("Pronunciation rules saved.")
        }
    }

    override fun onPause() {
        saveDraft()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        cancelArticleImport()
        main.removeCallbacksAndMessages(null)
        speech.close()
        pdfImage.clear()
        closePdf()
        documents.shutdown()
        super.onDestroy()
    }

    companion object {
        private val incomingActions = setOf(Intent.ACTION_SEND, Intent.ACTION_PROCESS_TEXT, Intent.ACTION_VIEW)
    }
}
