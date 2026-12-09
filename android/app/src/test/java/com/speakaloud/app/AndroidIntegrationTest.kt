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
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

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
        rules.dictionary = "AKS = Azure Kubernetes Service"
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
