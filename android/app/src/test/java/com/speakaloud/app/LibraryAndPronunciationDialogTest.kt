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

    @Test fun pronunciationRowsValidatePreviewAndSaveRegexIndependentlyOfBuiltIns() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val rules = SpeechRules(context)
            var saved = 0
            PronunciationDialog.show(controller.get(), rules, "PBUH P.B.U.H. AMA") { saved++ }
            shadowOf(Looper.getMainLooper()).idle()
            var dialog = ShadowAlertDialog.getLatestAlertDialog()
            var views = descendants(dialog.window!!.decorView)
            val detected = views.filterIsInstance<EditText>().single { it.contentDescription == "Detected text" }
            val spoken = views.filterIsInstance<EditText>().single { it.contentDescription == "Speak as" }
            val defaults = views.filterIsInstance<CheckBox>().single { it.text.startsWith("Also apply") }
            val regex = views.filterIsInstance<CheckBox>().single { it.text == "Regex" }
            detected.setText("PBUH")
            spoken.setText("Peace Be Upon Him")
            defaults.performClick()
            val preview = views.filterIsInstance<TextView>().single { it.contentDescription == "Pronunciation preview" }
            assertEquals("Peace Be Upon Him P.B.U.H. AMA", preview.text.toString())
            regex.performClick()
            detected.setText("[")
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(dialog.isShowing)
            assertNotNull(detected.error)
            assertEquals(0, saved)
            assertTrue(rules.customRules.isEmpty())
            detected.setText("\\bP\\.?B\\.?U\\.?H\\b\\.?")
            assertEquals("Peace Be Upon Him Peace Be Upon Him AMA", preview.text.toString())
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertFalse(dialog.isShowing)
            assertEquals(1, saved)
            assertFalse(rules.defaultsEnabled)
            assertTrue(rules.customRules.single().regex)
            PronunciationDialog.show(controller.get(), rules, "PBUH") { saved++ }
            shadowOf(Looper.getMainLooper()).idle()
            dialog = ShadowAlertDialog.getLatestAlertDialog()
            views = descendants(dialog.window!!.decorView)
            views.filterIsInstance<Button>().single { it.text == "Add rule" }.performClick()
            views = descendants(dialog.window!!.decorView)
            assertEquals(2, views.filterIsInstance<EditText>().count { it.contentDescription == "Detected text" })
            views.filterIsInstance<Button>().first { it.contentDescription == "Remove pronunciation rule" }.performClick()
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            assertEquals(1, saved)
            assertEquals(1, rules.customRules.size)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
