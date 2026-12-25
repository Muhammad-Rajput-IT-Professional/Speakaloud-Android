package com.speakaloud.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.text.Spannable
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Button
import android.widget.Switch
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.Shadows.shadowOf
import com.speakaloud.app.speech.SpeechController
import com.speakaloud.app.speech.SpeechRequest
import com.speakaloud.app.speech.PreparedSpeech
import com.speakaloud.app.speech.VoiceChoice
import com.speakaloud.app.speech.WordTiming
import com.speakaloud.app.speech.SpeechMark
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidIntegrationTest {
    private lateinit var context: Context

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("reader", Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteFile("draft.html")
    }

    @Test fun desktopRulesAndCustomPronunciationsCompose() {
        val rules = SpeechRules(context)
        rules.customRules = listOf(PronunciationRule("AKS", "Azure Kubernetes Service"))
        assertEquals("Azure Monitor Agent and Azure Kubernetes Service for example", rules.apply("AMA and AKS e.g. [1, 2]"))
        rules.defaultsEnabled = false
        assertEquals("AMA Azure Kubernetes Service [1]", rules.apply("AMA AKS [1]"))
    }

    @Test fun voicePreviewCallbacksCannotMoveReaderCursorOrFinishItsPage() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
            var message = ""
            var finished = false
            field("pdfCursor").setInt(activity, 431)
            field("playing").setBoolean(activity, true)
            field("previewStatus").set(activity, { value: String -> message = value })
            field("previewFinished").set(activity, { finished = true })
            activity.onRange(0, 5)
            activity.onDone()
            assertEquals(431, field("pdfCursor").getInt(activity))
            assertTrue(field("playing").getBoolean(activity))
            assertTrue(finished)
            assertEquals("Preview finished.", message)
            field("playing").setBoolean(activity, false)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun sharedTextAndSelectionAreRegisteredAndroidEntryPoints() {
        listOf(Intent.ACTION_SEND, Intent.ACTION_PROCESS_TEXT).forEach { action ->
            val intent = Intent(action).apply {
                type = "text/plain"
                addCategory(Intent.CATEGORY_DEFAULT)
                setPackage(context.packageName)
            }
            val targets = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            assertTrue("Missing $action entry point", targets.any { it.activityInfo.name == MainActivity::class.java.name })
            if (action == Intent.ACTION_PROCESS_TEXT) {
                assertEquals("Speakaloud", targets.single().loadLabel(context.packageManager).toString())
            }
        }

    }

    @Test fun pronunciationMappingKeepsWordJumpsCorrectAfterExpansionsAndDeletions() {
        val rules = SpeechRules(context)
        rules.save(listOf(PronunciationRule("TTYL", "Talk To You Later"),
            PronunciationRule("REMOVE", "")), false)
        val source = "Hello Jennie, I will TTYL. REMOVE Then continue."
        val mapped = rules.transform(source)
        assertEquals("Hello Jennie, I will Talk To You Later. Then continue.", mapped.text)
        assertEquals(mapped.text.indexOf("Talk"), mapped.offsetAt(source.indexOf("TTYL")))
        assertEquals(mapped.text.indexOf("continue"), mapped.offsetAt(source.indexOf("continue")))
        val start = mapped.text.indexOf("continue")
        assertEquals(source.indexOf("continue") until source.indexOf("continue") + 8,
            mapped.sourceRange(start, start + 8))
        assertEquals(source.indexOf("TTYL") until source.indexOf("TTYL") + 4,
            mapped.sourceRange(mapped.text.indexOf("Talk"), mapped.text.indexOf("Talk") + 4))
        val zeroWidth = rules.transform("abc", listOf(PronunciationRule("^", "Prefix ", true)), false)
        assertEquals("Prefix abc", zeroWidth.text)
        assertEquals(0, zeroWidth.offsetAt(0))
    }

    @Test fun pdfParagraphNavigationIgnoresWrappedLinesAndRecognizesSpacingAndIndentation() {
        val lines = listOf("First line continues", "with another printed line.", "Still same paragraph.",
            "Second paragraph begins.", "and keeps flowing.", "Third paragraph.")
        val source = lines.joinToString("\n")
        var offset = 0
        val top = listOf(10f, 30f, 50f, 90f, 110f, 130f)
        val words = lines.mapIndexed { index, line ->
            val start = offset
            offset += line.length + 1
            PdfWord(start, start + line.length, android.graphics.RectF(
                if (index == 5) 30f else 10f, top[index], 250f, top[index] + 14f))
        }
        val page = PdfPageText(source, 600f, 800f, words)
        assertEquals(listOf(0, source.indexOf("Second"), source.indexOf("Third")), page.paragraphStarts())
        assertFalse(PdfSpeechText.prepare(page, "en-US").text.contains('\n'))
    }

    @Test fun mediaControlsJumpBySentenceAndParagraphWithinTheSamePreparedRequest() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
            val editor = findEditor(activity.window.decorView)!!
            val text = "First sentence. Second sentence.\n\nNext paragraph continues\n\nLast paragraph ends."
            editor.setText(text)
            editor.setSelection(0)
            val voice = VoiceChoice("test", "Fixture", "android:test", languageTag = "en-US")
            field("selectedVoice").set(activity, voice)
            val speech = field("speech").get(activity) as SpeechController
            SpeechController::class.java.getDeclaredField("discoveryVersion").apply { isAccessible = true }
                .let { it.setInt(speech, it.getInt(speech) + 1) }
            val request = SpeechRequest(text.replace("\n\n", " "), voice, 1f,
                java.io.File(context.cacheDir, "main-prepared").apply { mkdirs() })
            request.chunks.forEachIndexed { index, chunk ->
                val file = java.io.File(request.directory, "fixture-$index.wav").apply { writeText("audio fixture") }
                ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.absolutePath),
                    ShadowMediaPlayer.MediaInfo(60_000, 0))
                val marks = WordTiming.words(chunk).mapIndexed { i, word ->
                    SpeechMark(i * 500L, word.start, word.end)
                }
                request.session.audio.put(PreparedSpeech(file, chunk, marks, 60_000))
                request.generatedThrough = chunk.end
            }
            request.session.audio.finish()
            request.finished()
            SpeechController::class.java.getDeclaredField("upcoming").apply { isAccessible = true }
                .set(speech, listOf(request))
            val views = descendants(activity.window.decorView)
            views.single { it.contentDescription == "Read" }.performClick()
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
            while (!request.session.startedPlayback) {
                check(System.nanoTime() < deadline)
                shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(2)
            }
            views.single { it.contentDescription == "Skip sentence" }.performClick()
            assertEquals(text.indexOf("Second"), editor.selectionStart)
            views.single { it.contentDescription == "Skip paragraph" }.performClick()
            assertEquals(text.indexOf("Next"), editor.selectionStart)
            views.single { it.contentDescription == "Previous sentence" }.performClick()
            assertEquals(text.indexOf("Second"), editor.selectionStart)
            views.single { it.contentDescription == "Skip paragraph" }.performClick()
            views.single { it.contentDescription == "Previous paragraph" }.performClick()
            assertEquals(0, editor.selectionStart)
            views.single { it.contentDescription == "Previous sentence" }.performClick()
            views.single { it.contentDescription == "Previous paragraph" }.performClick()
            assertEquals(0, editor.selectionStart)
            assertTrue(field("playing").getBoolean(activity))
            views.single { it.contentDescription == "Skip paragraph" }.performClick()
            assertEquals(request.text, (field("readingQueue").get(activity) as ReadingText.Queue).text)
            assertSame(request, SpeechController::class.java.getDeclaredField("activeRequest")
                .apply { isAccessible = true }.get(speech))
            val image = field("pdfImage").get(activity) as PdfPageView
            image.setPage(PdfPageText(text, 640f, 350f, emptyList()),
                android.graphics.Bitmap.createBitmap(640, 350, android.graphics.Bitmap.Config.ARGB_8888))
            field("pdfFile").set(activity, java.io.File(context.filesDir, "prepared-fixture.pdf"))
            image.onWordDoubleTap!!.invoke(text.indexOf("Second"))
            assertEquals(request.text, (field("readingQueue").get(activity) as ReadingText.Queue).text)
            assertSame(request, SpeechController::class.java.getDeclaredField("activeRequest")
                .apply { isAccessible = true }.get(speech))
            views.single { it.contentDescription == "Previous sentence" }.performClick()
            assertEquals(0, field("pdfCursor").getInt(activity))
            views.single { it.contentDescription == "Previous sentence" }.performClick()
            assertEquals(0, field("pdfCursor").getInt(activity))
            assertTrue(field("playing").getBoolean(activity))
            field("pdfFile").set(activity, null)
            editor.setSelection(0)
            MainActivity::class.java.declaredMethods.single { it.name == "readFromCursor" }
                .apply { isAccessible = true }.invoke(activity, null)
            val queue = field("readingQueue").get(activity) as ReadingText.Queue
            activity.onRange(queue.text.indexOf("Last"), queue.text.indexOf("Last") + 4)
            assertEquals(text.indexOf("Next"), editor.selectionStart)
            assertEquals(text.indexOf("Last"), field("readingCursor").getInt(activity))
            views.single { it.contentDescription == "Skip paragraph" }.performClick()
            assertFalse(field("playing").getBoolean(activity))
            assertFalse(views.any { it.contentDescription == "Stop" })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun pdfsCanOpenThroughAndroidDocumentProviders() {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse("content://documents/sample.pdf"), "application/pdf")
            addCategory(Intent.CATEGORY_DEFAULT)
            setPackage(context.packageName)
        }
        assertNotNull(context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY))
    }

    @Test fun incomingShareAndSelectedTextPopulateTheReaderAndPreserveDraft() {
        val shared = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Shared sample for Android.")
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java, shared).setup()
        try {
            val activity = controller.get()
            val editor = findEditor(activity.window.decorView)!!
            assertEquals("Shared sample for Android.", editor.text.toString())
            controller.newIntent(Intent(Intent.ACTION_PROCESS_TEXT).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_PROCESS_TEXT, "Selected sample for Android.")
            })
            assertEquals("Selected sample for Android.", editor.text.toString())
            val savedNotes = java.io.File(activity.filesDir, "library").listFiles().orEmpty()
                .filter { it.extension == "html" }.map { it.readText() }
            assertTrue(savedNotes.any { it.contains("Shared sample for Android.") })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun autosaveKeepsFormattingButDoesNotSavePlaybackHighlights() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val editor = findEditor(activity.window.decorView)!!
            editor.setText("A formatted note")
            editor.text.setSpan(StyleSpan(Typeface.BOLD), 2, 11, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            editor.text.setSpan(BackgroundColorSpan(Color.YELLOW), 2, 11, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            controller.pause()
            val saved = java.io.File(activity.filesDir, "draft.html").readText()
            assertTrue(saved.contains("<b>formatted</b>"))
            assertFalse(saved.contains("background-color"))
        } finally {
            controller.stop().destroy()
        }
    }

    @Test fun recreatingSharedTextActivityKeepsEditsInsteadOfReimportingOriginalShare() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Original shared text")
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        try {
            findEditor(controller.get().window.decorView)!!.setText("Edited note retained after rotation.")
            controller.recreate()
            assertEquals("Edited note retained after rotation.",
                findEditor(controller.get().window.decorView)!!.text.toString().trim())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun returningFromPdfSelectionModeRestoresEditableNotesFocus() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            MainActivity::class.java.getDeclaredField("pdfFile").apply { isAccessible = true }
                .set(activity, java.io.File(activity.filesDir, "layout-only.pdf"))
            val editor = findEditor(activity.window.decorView)!!
            editor.keyListener = null
            editor.setTextIsSelectable(true)
            fun menu(view: View): Button? {
                if (view is Button && view.text == "Menu") return view
                if (view is ViewGroup) for (i in 0 until view.childCount) menu(view.getChildAt(i))?.let { return it }
                return null
            }
            menu(activity.window.decorView)!!.performClick()
            ShadowAlertDialog.getLatestAlertDialog().listView.performItemClick(null, 2, 2)
            assertNotNull(editor.keyListener)
            assertFalse(editor.isTextSelectable)
            assertTrue(editor.isFocusableInTouchMode)
            assertTrue(editor.isClickable)
            assertTrue(editor.isLongClickable)
            assertTrue(editor.requestFocus())
            assertTrue(editor.onCheckIsTextEditor())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun playbackAndPageArrowsUseOneCompactRowOnTabletAndPhone() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            MainActivity::class.java.getDeclaredField("pdfControls").apply { isAccessible = true }
                .get(activity).let { (it as View).visibility = View.VISIBLE }
            MainActivity::class.java.getDeclaredField("pageLabel").apply { isAccessible = true }
                .get(activity).let { (it as View).visibility = View.VISIBLE }
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            val views = descendants(root)
            val speed = views.single { it.contentDescription == "Reading speed" }
            val previous = views.single { it.contentDescription == "Previous PDF page" }
            val next = views.single { it.contentDescription == "Next PDF page" }
            val pageNumber = views.single { it.contentDescription == "PDF page number; tap to go to a page" }
            val density = activity.resources.displayMetrics.density
            fun position(view: View) = IntArray(2).also { view.getLocationOnScreen(it) }
            listOf(1280, 384, 360).forEach { widthDp ->
                val width = (widthDp * density).toInt()
                val height = (800 * density).toInt()
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)
                assertTrue(position(speed)[1] + speed.height < position(previous)[1])
                assertEquals(position(previous)[1], position(next)[1])
                assertTrue(position(previous)[0] <= 8 * density)
                assertTrue(position(next)[0] + next.width >= width - 8 * density)
                assertTrue(previous.width >= 48 * density)
                assertTrue(next.width >= 48 * density)
                val controls = listOf("Previous paragraph", "Previous sentence", "Read", "Skip sentence", "Skip paragraph")
                    .map { description -> views.single { it.contentDescription == description } }
                val play = controls[2]
                assertEquals(width / 2f, position(play)[0] + play.width / 2f, 2f)
                controls.zipWithNext().forEach { (left, right) ->
                    assertTrue(position(left)[0] + left.width <= position(right)[0])
                    assertEquals(position(left)[1], position(right)[1])
                }
                controls.forEach { assertTrue(it.width >= 48 * density) }
                assertTrue(position(controls.last())[0] + controls.last().width <= width)
                assertEquals(position(play)[1], position(previous)[1])
                assertEquals(48 * density, play.parent.let { (it.parent as View).height }.toFloat(), 1f)
                assertTrue(position(previous)[0] + previous.width <= position(controls.first())[0])
                assertTrue(position(controls.last())[0] + controls.last().width <= position(next)[0])
                assertTrue(position(pageNumber)[1] + pageNumber.height <= position(play)[1])
                assertFalse(views.any { it.contentDescription == "Stop" })
            }
            speed.performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(descendants(dialog.window!!.decorView).filterIsInstance<android.widget.TextView>()
                .any { it.text == "Reading speed" })
            dialog.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun contextualMenusRemoveDuplicateControlsAndPdfOptionsPersistAcrossRecreation() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            fun menu() = descendants(activity.window.decorView).filterIsInstance<Button>()
                .single { it.text == "Menu" }.performClick()
            fun items(dialog: android.app.AlertDialog) =
                (0 until dialog.listView.adapter.count).map { dialog.listView.adapter.getItem(it).toString() }
            menu()
            var dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(listOf("Open document", "Library", "Tools"), items(dialog))
            dialog.dismiss()
            MainActivity::class.java.getDeclaredField("pdfFile").apply { isAccessible = true }
                .set(activity, java.io.File(activity.filesDir, "layout-only.pdf"))
            menu()
            dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(listOf("Open document", "Library", "Notes", "PDF options", "Tools"), items(dialog))
            dialog.listView.performItemClick(null, items(dialog).indexOf("Tools"), 0)
            dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertFalse(items(dialog).contains("Save note to library"))
            assertFalse(items(dialog).contains("PDF contents"))
            dialog.dismiss()
            menu()
            dialog = ShadowAlertDialog.getLatestAlertDialog()
            dialog.listView.performItemClick(null, items(dialog).indexOf("PDF options"), 0)
            dialog = ShadowAlertDialog.getLatestAlertDialog()
            val switches = descendants(dialog.window!!.decorView).filterIsInstance<Switch>()
            switches.single { it.text == "Dark PDF" }.performClick()
            switches.single { it.text == "Continuous scrolling" }.performClick()
            val prefs = activity.getSharedPreferences("reader", Context.MODE_PRIVATE)
            assertTrue(prefs.getBoolean("pdfDarkMode", false))
            assertTrue(prefs.getBoolean("continuousPdf", false))
            dialog.dismiss()
            controller.recreate()
            val page = descendants(controller.get().window.decorView).filterIsInstance<PdfPageView>().single()
            assertTrue(page.darkMode)
            assertTrue(page.continuous)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun deletingOpenLibraryDocumentClosesReaderAndKeepsDraftAndOtherFiles() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val library = java.io.File(activity.filesDir, "library").apply { mkdirs() }
            val selected = java.io.File(library, "delete-selected.pdf").apply { writeText("test fixture") }
            val retained = java.io.File(library, "delete-retained.txt").apply { writeText("Keep this") }
            val outside = java.io.File(activity.filesDir, "outside-library.txt").apply { writeText("Keep outside") }
            findEditor(activity.window.decorView)!!.setText("Keep my draft")
            controller.pause()
            val draft = java.io.File(activity.filesDir, "draft.html").readText()
            val prefs = activity.getSharedPreferences("reader", Context.MODE_PRIVATE)
            prefs.edit().putString("pdfFile", selected.name)
                .putInt("pdfPage:${selected.name}", 3).putInt("pdfCursor:${selected.name}", 42)
                .putInt("pdfPage:${retained.name}", 7).commit()
            val field = MainActivity::class.java.getDeclaredField("pdfFile").apply { isAccessible = true }
            field.set(activity, selected)
            val delete = MainActivity::class.java.getDeclaredMethod(
                "deleteLibraryFiles", List::class.java, kotlin.jvm.functions.Function1::class.java,
            ).apply { isAccessible = true }
            var message = ""
            val completed: (String) -> Unit = { message = it }
            delete.invoke(activity, listOf(outside), completed)
            assertTrue(outside.exists())
            assertEquals(selected, field.get(activity))
            delete.invoke(activity, listOf(selected), completed)
            val worker = MainActivity::class.java.getDeclaredField("documents").apply { isAccessible = true }
                .get(activity) as java.util.concurrent.ExecutorService
            worker.submit {}.get(10, java.util.concurrent.TimeUnit.SECONDS)
            assertFalse(prefs.contains("pdfPage:${selected.name}"))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(selected.exists())
            assertTrue(retained.exists())
            assertTrue(outside.exists())
            assertNull(field.get(activity))
            assertFalse(prefs.contains("pdfFile"))
            assertFalse(prefs.contains("pdfPage:${selected.name}"))
            assertFalse(prefs.contains("pdfCursor:${selected.name}"))
            assertEquals(7, prefs.getInt("pdfPage:${retained.name}", -1))
            assertEquals(draft, java.io.File(activity.filesDir, "draft.html").readText())
            assertTrue(message.contains("1 library item"))
            retained.delete()
            outside.delete()
        } finally {
            controller.stop().destroy()
        }
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else emptyList()

    private fun findEditor(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findEditor(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
