package com.speakaloud.app

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Button
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import com.speakaloud.app.speech.VoiceChoice
import com.speakaloud.app.speech.VoiceGender
import com.speakaloud.app.speech.LocalModelInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, qualifiers = "w1280dp-h800dp")
class VoicePickerDialogTest {
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else emptyList()

    @Test fun tabletFiltersHeadersSelectionAndCallbackWorkTogether() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val aria = VoiceChoice("aria", "Aria", "edge", languageTag = "en-US", gender = VoiceGender.FEMALE)
        val native = VoiceChoice("opaque-female-id", "Device", "android:com.google.android.tts",
            languageTag = "en-GB")
        var selected: VoiceChoice? = null
        try {
            VoicePickerDialog.show(activity, listOf(native, aria), "aria") { selected = it }
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val views = descendants(dialog.window!!.decorView)
            val list = views.filterIsInstance<ListView>().single()
            assertEquals(4, list.adapter.count)
            assertEquals("Edge (1)", (list.adapter.getView(0, null, list) as TextView).text)
            assertFalse(list.adapter.isEnabled(0))
            assertTrue((list.adapter.getView(1, null, list) as TextView).text.startsWith("✓ Selected"))
            assertTrue(dialog.window!!.attributes.width <= (960 * activity.resources.displayMetrics.density).toInt())
            val spinners = views.filterIsInstance<Spinner>()
            assertEquals(3, spinners.size)
            val language = spinners.single { it.contentDescription == "Language / locale" }
            assertEquals("All languages", language.adapter.getItem(0))
            assertEquals("English (all locales)", language.adapter.getItem(1))
            assertEquals("English (United Kingdom) · en-GB", language.adapter.getItem(2))
            assertEquals("English (United States) · en-US", language.adapter.getItem(3))
            spinners.single { it.contentDescription == "Gender" }.setSelection(3)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, list.adapter.count)
            assertEquals("Google (1)", (list.adapter.getView(0, null, list) as TextView).text)
            assertTrue((list.adapter.getView(1, null, list) as TextView).text.contains("Not provided"))
            list.performItemClick(list.adapter.getView(1, null, list), 1, 1)
            assertEquals(native, selected)
            assertTrue(dialog.isShowing)
            assertTrue((list.adapter.getView(1, null, list) as TextView).text.startsWith("✓ Selected"))
            dialog.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun previewAndSharedModelDeletionStayInPickerAndRefreshAvailability() {
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            val first = VoiceChoice("piper:one", "First", "piper")
            val second = VoiceChoice("piper:two", "Second", "piper")
            var installed = true
            var previewed: VoiceChoice? = null
            var stops = 0
            var deleted: VoiceChoice? = null
            var deletedAll = false
            var finish: (() -> Unit)? = null
            val actions = object : VoicePickerDialog.Actions {
                override fun models(callback: (List<LocalModelInfo>) -> Unit) =
                    callback(listOf(LocalModelInfo("shared", 80_000_000, setOf(first.id, second.id), installed)))
                override fun preview(voice: VoiceChoice, status: (String) -> Unit, finished: () -> Unit) {
                    previewed = voice
                    finish = finished
                    status("Preview playing")
                }
                override fun stopPreview() { stops++ }
                override fun delete(voice: VoiceChoice?, completed: (String) -> Unit) {
                    deleted = voice
                    deletedAll = voice == null
                    installed = false
                    completed("Model deleted")
                }
            }
            try {
                VoicePickerDialog.show(controller.get(), listOf(first, second), first.id, actions) {}
                shadowOf(Looper.getMainLooper()).idle()
                val picker = ShadowAlertDialog.getLatestAlertDialog()
                val views = descendants(picker.window!!.decorView)
                fun button(label: String) = views.filterIsInstance<Button>().single { it.text == label }
                button("Test voice").performClick()
                assertEquals(first, previewed)
                assertTrue(views.filterIsInstance<TextView>().any { it.text == "Preview playing" })
                button("Stop test").performClick()
                assertEquals(1, stops)
                button("Test voice").performClick()
                finish!!.invoke()
                assertTrue(button("Test voice").isEnabled)
                button("Delete voice model").performClick()
                val confirmation = ShadowAlertDialog.getLatestAlertDialog()
                assertTrue(descendants(confirmation.window!!.decorView).filterIsInstance<TextView>()
                    .any { it.text.contains("shared by 2 voices") })
                confirmation.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(first, deleted)
                assertFalse(button("Delete voice model").isEnabled)
                assertTrue(picker.isShowing)
                assertTrue(views.filterIsInstance<TextView>().any { it.text.contains("Not downloaded") })
                button("Delete all local models").performClick()
                ShadowAlertDialog.getLatestAlertDialog()
                    .getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(deletedAll)
                button("Test voice").performClick()
                picker.dismiss()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(2, stops)
            } finally {
                controller.pause().stop().destroy()
            }
    }

    @Test fun searchAndEmptyCatalogDoNotProduceSelectableHeaders() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            VoicePickerDialog.show(controller.get(), listOf(VoiceChoice("1", "Aria", "edge")), null) {}
            shadowOf(Looper.getMainLooper()).idle()
            var dialog = ShadowAlertDialog.getLatestAlertDialog()
            var views = descendants(dialog.window!!.decorView)
            views.filterIsInstance<EditText>().single().setText("no match")
            assertEquals(0, views.filterIsInstance<ListView>().single().adapter.count)
            assertTrue(views.filterIsInstance<TextView>().any { it.text.contains("No matching voices") })
            dialog.dismiss()
            VoicePickerDialog.show(controller.get(), emptyList(), null) {}
            shadowOf(Looper.getMainLooper()).idle()
            dialog = ShadowAlertDialog.getLatestAlertDialog()
            views = descendants(dialog.window!!.decorView)
            assertEquals(0, views.filterIsInstance<ListView>().single().adapter.count)
            dialog.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
