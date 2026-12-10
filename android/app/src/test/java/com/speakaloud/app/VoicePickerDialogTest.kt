package com.speakaloud.app

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Button
import android.widget.ListView
import android.widget.Spinner
import android.widget.ScrollView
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

    @Test
    @Config(qualifiers = "w384dp-h824dp-xxhdpi")
    fun phoneKeepsVoiceRowsVisibleAndModelControlsScrollable() {
        assertCompactListVisible(140)
    }

    @Test
    @Config(qualifiers = "w824dp-h384dp-xxhdpi")
    fun shortLandscapeWindowCannotCollapseTheVoiceList() {
        assertCompactListVisible(60)
    }

    private fun assertCompactListVisible(minimumDp: Int) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val voice = VoiceChoice("device", "Speech Recognition and Synthesis from Google · English " +
            "(United States) · a-long-installed-voice-identifier · Managed in Android TTS settings",
            "android:com.google.android.tts", languageTag = "en-US")
        try {
            VoicePickerDialog.show(activity, listOf(voice), voice.id) {}
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val decor = dialog.window!!.decorView
            val attributes = dialog.window!!.attributes
            decor.measure(View.MeasureSpec.makeMeasureSpec(attributes.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(attributes.height, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, attributes.width, attributes.height)
            shadowOf(Looper.getMainLooper()).idle()
            val views = descendants(decor)
            val list = views.filterIsInstance<ListView>().single()
            assertTrue("Voice list collapsed to ${list.height}px",
                list.height >= (minimumDp * activity.resources.displayMetrics.density).toInt())
            assertTrue("At least one actual voice must be laid out below its header", list.childCount >= 2)
            val deleteAll = views.filterIsInstance<Button>().single { it.text == "Delete all local models" }
            val management = views.filterIsInstance<ScrollView>().single { deleteAll in descendants(it) }
            assertTrue(management.canScrollVertically(1))
            management.scrollTo(0, management.getChildAt(0).height)
            assertTrue(management.canScrollVertically(-1))
            assertTrue(deleteAll.getGlobalVisibleRect(android.graphics.Rect()))
            dialog.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun switchingToSamsungClearsUnsupportedGenderInsteadOfHidingItsVoices() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val edge = VoiceChoice("edge", "Edge male", "edge", languageTag = "en-US", gender = VoiceGender.MALE)
        val samsung = VoiceChoice("samsung", "Samsung English", "android:com.samsung.SMT", languageTag = "en-US")
        try {
            VoicePickerDialog.show(controller.get(), listOf(edge, samsung), edge.id) {}
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val views = descendants(dialog.window!!.decorView)
            val spinners = views.filterIsInstance<Spinner>()
            val provider = spinners.single { it.contentDescription == "Engine / provider" }
            val gender = spinners.single { it.contentDescription == "Gender" }
            fun selectProvider(name: String) {
                provider.setSelection((0 until provider.count).single { provider.adapter.getItem(it) == name })
                shadowOf(Looper.getMainLooper()).idle()
            }
            selectProvider("Edge")
            gender.setSelection(2)
            shadowOf(Looper.getMainLooper()).idle()
            selectProvider("Samsung")
            assertEquals("All genders", gender.selectedItem)
            assertFalse(gender.isEnabled)
            val list = views.filterIsInstance<ListView>().single()
            assertEquals(2, list.adapter.count)
            assertEquals("Samsung (1)", (list.adapter.getView(0, null, list) as TextView).text)
            assertTrue(views.filterIsInstance<TextView>().any { it.text.contains("Gender not reported by Samsung") })
            selectProvider("Edge")
            assertTrue(gender.isEnabled)
            dialog.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun sharedAndroidVoiceIdsSelectAndCheckOnlyTheChosenProvider() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val google = VoiceChoice("en-us-language", "Google English", "android:com.google.android.tts")
        val samsung = google.copy(label = "Samsung English", engine = "android:com.samsung.SMT", provider = "Samsung")
        var selected: VoiceChoice? = null
        try {
            VoicePickerDialog.show(controller.get(), listOf(google, samsung), google.id,
                selectedEngine = google.engine) { selected = it }
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val list = descendants(dialog.window!!.decorView).filterIsInstance<ListView>().single()
            fun checked(position: Int) = (list.adapter.getView(position, null, list) as TextView)
                .text.startsWith("✓ Selected")
            assertTrue(checked(1))
            assertFalse(checked(3))
            list.performItemClick(list.adapter.getView(3, null, list), 3, 3)
            assertEquals(samsung, selected)
            assertFalse(checked(1))
            assertTrue(checked(3))
            dialog.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
