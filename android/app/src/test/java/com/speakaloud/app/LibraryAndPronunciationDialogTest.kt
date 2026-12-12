package com.speakaloud.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryAndPronunciationDialogTest {
    @get:Rule val folder = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun setup() {
        context.getSharedPreferences("reader", Context.MODE_PRIVATE).edit().clear().commit()
    }
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else emptyList()

    private data class PreviewRequest(val text: String, val status: (String) -> Unit, val finished: () -> Unit)
    private class PreviewActions : PronunciationDialog.Actions {
        val requests = mutableListOf<PreviewRequest>()
        var stops = 0
        override fun preview(text: String, status: (String) -> Unit, finished: () -> Unit) {
            requests += PreviewRequest(text, status, finished)
        }
        override fun stopPreview() { stops++ }
    }

    private fun AlertDialog.views() = descendants(window!!.decorView)
    private fun AlertDialog.input(description: String) =
        views().filterIsInstance<EditText>().single { it.contentDescription == description }
    private fun AlertDialog.output(description: String) =
        views().filterIsInstance<TextView>().single { it.contentDescription == description }
    private fun AlertDialog.click(text: String) =
        views().filterIsInstance<Button>().single { it.text == text }.performClick()
    private fun AlertDialog.testRow(index: Int = 0): AlertDialog {
        views().filterIsInstance<Button>().filter { it.text == "Test" }[index].performClick()
        shadowOf(Looper.getMainLooper()).idle()
        return ShadowAlertDialog.getLatestAlertDialog()
    }
    private fun withPronunciation(
        configure: (SpeechRules) -> Unit = {},
        onSaved: () -> Unit = {},
        test: (SpeechRules, PreviewActions, AlertDialog) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val rules = SpeechRules(context)
        val actions = PreviewActions()
        configure(rules)
        PronunciationDialog.show(controller.get(), rules, actions, onSaved)
        shadowOf(Looper.getMainLooper()).idle()
        val editor = ShadowAlertDialog.getLatestAlertDialog()
        try {
            test(rules, actions, editor)
        } finally {
            editor.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            controller.pause().stop().destroy()
        }
    }

    @Test fun libraryRemovalRequiresConfirmationRefreshesAndBulkClearKeepsOtherFiles() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val first = folder.newFile("First.pdf")
            val second = folder.newFile("Second.txt")
            val third = folder.newFile("Third.html")
            val original = folder.newFile("original-kept.pdf")
            val entries = mutableListOf(first, second, third)
            var opened: File? = null
            LibraryDialog.show(controller.get(), { entries.toList() }, { opened = it }) { selected, done ->
                selected.forEach { assertTrue(it.delete()); entries.remove(it) }
                done("Removed")
            }
            shadowOf(Looper.getMainLooper()).idle()
            val library = ShadowAlertDialog.getLatestAlertDialog()
            val list = descendants(library.window!!.decorView).filterIsInstance<ListView>().single()
            fun removeFirst() {
                val row = list.adapter.getView(0, null, list)
                descendants(row).filterIsInstance<Button>().single().performClick()
            }
            removeFirst()
            var confirmation = ShadowAlertDialog.getLatestAlertDialog()
            confirmation.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(first.exists())
            assertEquals(3, list.adapter.count)
            removeFirst()
            confirmation = ShadowAlertDialog.getLatestAlertDialog()
            confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(first.exists())
            assertTrue(second.exists())
            assertNull(opened)
            assertEquals(2, list.adapter.count)
            assertTrue(library.isShowing)
            library.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(second.exists())
            assertTrue(third.exists())
            library.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(second.exists())
            assertFalse(third.exists())
            assertTrue(original.exists())
            assertEquals(0, list.adapter.count)
            assertFalse(library.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled)
            assertTrue(descendants(library.window!!.decorView).filterIsInstance<TextView>()
                .any { it.text.startsWith("Your library is empty") && it.visibility == View.VISIBLE })
            library.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun pronunciationRowsValidateSelectedRuleAndSaveAllRows() {
        var saved = 0
        withPronunciation(onSaved = { saved++ }) { rules, _, editor ->
            val detected = editor.input("Detected text")
            val spoken = editor.input("Speak as")
            val defaults = editor.views().filterIsInstance<CheckBox>().single { it.text.startsWith("Also apply") }
            val regex = editor.views().filterIsInstance<CheckBox>().single { it.text == "Regex" }
            editor.click("Test")
            assertNotNull(detected.error)
            assertSame(editor, ShadowAlertDialog.getLatestAlertDialog())
            defaults.performClick()
            spoken.setText("Peace Be Upon Him")
            regex.performClick()
            detected.setText("[")
            editor.click("Test")
            assertSame(editor, ShadowAlertDialog.getLatestAlertDialog())
            assertNotNull(detected.error)
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(0, saved)
            assertTrue(rules.customRules.isEmpty())
            detected.setText("\\bP\\.?B\\.?U\\.?H\\b\\.?")
            editor.click("Add rule")
            val other = editor.views().filterIsInstance<EditText>().filter { it.contentDescription == "Detected text" }[1]
            other.setText("[")
            editor.views().filterIsInstance<CheckBox>().filter { it.text == "Regex" }[1].performClick()
            val tester = editor.testRow()
            tester.input("Pronunciation test text").setText("PBUH P.B.U.H. AMA")
            assertEquals("Peace Be Upon Him Peace Be Upon Him AMA",
                tester.output("Pronunciation preview").text.toString())
            tester.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertTrue(editor.isShowing)
            assertNotNull(other.error)
            assertEquals(0, saved)
            editor.views().filterIsInstance<Button>()
                .filter { it.contentDescription == "Remove pronunciation rule" }[1].performClick()
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertFalse(editor.isShowing)
            assertEquals(1, saved)
            assertFalse(rules.defaultsEnabled)
            assertTrue(rules.customRules.single().regex)
        }
    }

    @Test fun testerUsesOnlySelectedUnsavedDraftAndBackPreservesAllDrafts() {
        val stored = listOf(PronunciationRule("old", "saved"), PronunciationRule("AMA", "other"))
        withPronunciation(configure = { it.save(stored, true) }) { rules, actions, editor ->
            assertFalse(editor.views().any { it.contentDescription == "Pronunciation test text" })
            val detected = editor.views().filterIsInstance<EditText>().filter { it.contentDescription == "Detected text" }
            val spoken = editor.views().filterIsInstance<EditText>().filter { it.contentDescription == "Speak as" }
            detected[0].setText("PBUH")
            spoken[0].setText("AMA")
            spoken[1].setText("unsaved other")
            val tester = editor.testRow()
            assertEquals("", tester.input("Pronunciation test text").text.toString())
            tester.input("Pronunciation test text").setText("PBUH AMA P.B.U.H.")
            assertEquals("AMA AMA P.B.U.H.", tester.output("Pronunciation preview").text.toString())
            tester.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals("AMA AMA P.B.U.H.", actions.requests.single().text)
            tester.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(tester.isShowing)
            assertTrue(editor.isShowing)
            assertEquals("PBUH", detected[0].text.toString())
            assertEquals("AMA", spoken[0].text.toString())
            assertEquals("unsaved other", spoken[1].text.toString())
            assertEquals(stored, rules.customRules)
            assertTrue(rules.defaultsEnabled)
            val second = editor.testRow(1)
            assertEquals("", second.input("Pronunciation test text").text.toString())
            second.input("Pronunciation test text").setText("PBUH AMA")
            assertEquals("PBUH unsaved other", second.output("Pronunciation preview").text.toString())
            second.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            editor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            assertEquals(stored, rules.customRules)
        }
    }

    @Test fun emptyAndSkippedResultsCannotPlayAndAreClearlyDistinguished() {
        withPronunciation { _, actions, editor ->
            editor.input("Detected text").setText("skip")
            val tester = editor.testRow()
            val input = tester.input("Pronunciation test text")
            val play = tester.getButton(AlertDialog.BUTTON_POSITIVE)
            val status = tester.output("Pronunciation test status")
            assertEquals("", tester.output("Pronunciation preview").text.toString())
            assertFalse(play.isEnabled)
            assertTrue(status.text.contains("Enter text"))
            input.setText(" \n ")
            assertFalse(play.isEnabled)
            input.setText("skip SKIP")
            assertEquals("", tester.output("Pronunciation preview").text.toString())
            assertTrue(status.text.contains("Silent / skipped"))
            assertFalse(play.isEnabled)
            play.performClick()
            assertTrue(actions.requests.isEmpty())
            input.setText("keep skip")
            assertEquals("keep", tester.output("Pronunciation preview").text.toString())
            assertTrue(play.isEnabled)
            play.performClick()
            assertEquals("keep", actions.requests.single().text)
        }
    }

    @Test fun testerDoesNotTruncateInputOrTransformedOutput() {
        withPronunciation { _, actions, editor ->
            editor.input("Detected text").setText("tail")
            editor.input("Speak as").setText("replacement ".repeat(100).trim())
            val tester = editor.testRow()
            val text = "word ".repeat(150) + "tail"
            val expected = "word ".repeat(150) + "replacement ".repeat(100).trim()
            tester.input("Pronunciation test text").setText(text)
            assertEquals(text, tester.input("Pronunciation test text").text.toString())
            assertEquals(expected, tester.output("Pronunciation preview").text.toString())
            tester.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(expected, actions.requests.single().text)
        }
    }

    @Test fun playbackEditsStopAndCompletionIgnoreStaleCallbacks() {
        withPronunciation { _, actions, editor ->
            editor.input("Detected text").setText("word")
            editor.input("Speak as").setText("spoken")
            val tester = editor.testRow()
            val input = tester.input("Pronunciation test text")
            val play = tester.getButton(AlertDialog.BUTTON_POSITIVE)
            val status = tester.output("Pronunciation test status")
            input.setText("word")
            play.performClick()
            val first = actions.requests.last()
            assertEquals("Stop", play.text.toString())
            Thread { first.status("Speaking") }.apply { start(); join() }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Speaking", status.text.toString())
            val beforeEdit = actions.stops
            input.setText("")
            assertTrue(actions.stops > beforeEdit)
            assertEquals("Play", play.text.toString())
            assertFalse(play.isEnabled)
            input.setText("another word")
            play.performClick()
            val second = actions.requests.last()
            first.status("Stale")
            first.finished()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Stop", play.text.toString())
            assertNotEquals("Stale", status.text.toString())
            val beforeStop = actions.stops
            play.performClick()
            assertTrue(actions.stops > beforeStop)
            assertEquals("Play", play.text.toString())
            play.performClick()
            val third = actions.requests.last()
            second.finished()
            second.status("Also stale")
            assertEquals("Stop", play.text.toString())
            Thread { third.finished(); third.status("Late after finish") }.apply { start(); join() }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Play", play.text.toString())
            assertTrue(play.isEnabled)
            assertEquals("Ready to play.", status.text.toString())
        }
    }

    @Test fun backCancelAndParentDismissStopAudioAndInvalidateQueuedCallbacks() {
        withPronunciation { _, actions, editor ->
            editor.input("Detected text").setText("word")
            editor.input("Speak as").setText("spoken")
            val first = editor.testRow()
            first.input("Pronunciation test text").setText("word")
            first.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            val request = actions.requests.last()
            val oldStatus = first.output("Pronunciation test status")
            val statusBeforeDismiss = oldStatus.text.toString()
            Thread { request.status("Queued"); request.finished() }.apply { start(); join() }
            val beforeBack = actions.stops
            first.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(actions.stops > beforeBack)
            assertEquals(statusBeforeDismiss, oldStatus.text.toString())
            val second = editor.testRow()
            second.input("Pronunciation test text").setText("word")
            second.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            request.finished()
            request.status("Old dialog")
            assertEquals("Stop", second.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
            assertEquals("Preparing audio…", second.output("Pronunciation test status").text.toString())
            val beforeCancel = actions.stops
            second.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(actions.stops > beforeCancel)
            assertTrue(editor.isShowing)
            val third = editor.testRow()
            third.input("Pronunciation test text").setText("word")
            third.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            val beforeDismiss = actions.stops
            editor.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(third.isShowing)
            assertTrue(actions.stops > beforeDismiss)
        }
    }
}
