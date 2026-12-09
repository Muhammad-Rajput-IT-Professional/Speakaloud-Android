package com.speakaloud.app.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class VoiceBrowserTest {
    private val voices = listOf(
        VoiceChoice("aria", "Aria", "edge", languageTag = "en-US", gender = VoiceGender.FEMALE),
        VoiceChoice("ryan", "Ryan", "edge", languageTag = "en-GB", gender = VoiceGender.MALE),
        VoiceChoice("denise", "Denise", "edge", languageTag = "fr-FR", gender = VoiceGender.FEMALE),
        VoiceChoice("en-us-x-male-local", "Device voice", "android:com.google.android.tts",
            languageTag = "en-US"),
    )

    @Test fun combinesSearchProviderLanguageAndGenderWithoutGuessingNativeGender() {
        assertEquals(listOf("aria"), VoiceBrowser.groups(voices,
            VoiceFilter(" ARI ", "Edge", "en", VoiceGender.FEMALE)).flatMap { it.voices }.map { it.id })
        assertEquals(listOf("ryan"), VoiceBrowser.groups(voices,
            VoiceFilter(language = "en-GB", gender = VoiceGender.MALE)).flatMap { it.voices }.map { it.id })
        val google = VoiceBrowser.groups(voices, VoiceFilter(provider = "Google")).single().voices.single()
        assertEquals(VoiceGender.NOT_PROVIDED, google.gender)
        assertTrue(VoiceBrowser.groups(voices, VoiceFilter(provider = "Google", gender = VoiceGender.MALE)).isEmpty())
        assertEquals(listOf(google), VoiceBrowser.groups(voices,
            VoiceFilter(gender = VoiceGender.NOT_PROVIDED)).single().voices)
    }

    @Test fun groupsUseFilteredCountsAndEnglishSearchKeepsLocalesDiscernible() {
        val groups = VoiceBrowser.groups(voices.reversed(), VoiceFilter(query = "English"))
        assertEquals(listOf("Edge", "Google"), groups.map { it.provider })
        assertEquals(listOf(2, 1), groups.map { it.voices.size })
        assertEquals(listOf("Aria", "Ryan"), groups.first().voices.map { it.label })
        assertTrue("en" in VoiceBrowser.languages(voices))
        assertTrue("en-US" in VoiceBrowser.languages(voices))
        assertTrue("en-GB" in VoiceBrowser.languages(voices))
        assertEquals("English · en", VoiceBrowser.languageLabel("en"))
        assertEquals("English (United States) · en-US", VoiceBrowser.languageLabel("en-US"))
        assertFalse(VoiceBrowser.groups(voices, VoiceFilter(query = "not provided")).isEmpty())
        assertTrue(VoiceBrowser.groups(voices, VoiceFilter(query = "missing voice")).isEmpty())
    }

    @Test fun installedProviderLabelsAreReadableAndUnknownGenderStaysUnknown() {
        assertEquals("Google", voiceProviderLabel("android:com.google.android.tts", "Speech services"))
        assertEquals("Samsung", voiceProviderLabel("android:com.samsung.SMT", "Samsung TTS"))
        assertEquals("Acme Speech", voiceProviderLabel("android:org.acme.tts", "Acme Speech"))
        val native = androidVoiceChoice("en-us-x-female-local", Locale.US, "org.acme.tts", "Acme Speech")
        assertEquals("Acme Speech", native.provider)
        assertEquals("en-US", native.languageTag)
        assertEquals(VoiceGender.NOT_PROVIDED, native.gender)
        assertEquals("Not provided", VoiceBrowser.languageLabel(null))
        assertEquals(VoiceGender.NOT_PROVIDED, VoiceGender.fromCatalog("unknown"))
        assertEquals(VoiceGender.MALE, VoiceGender.fromCatalog("Male"))
    }

    @Test fun englishIsPinnedBeforeAlphabeticalLanguagesWithoutDuplicatesAndKeepsLocaleFiltering() {
        val catalog = listOf(
            VoiceChoice("arabic", "Arabic voice", "edge", languageTag = "ar-SA"),
            VoiceChoice("us", "American voice", "android:com.google.android.tts", languageTag = "en-US"),
            VoiceChoice("french", "French voice", "edge", languageTag = "fr-FR"),
            VoiceChoice("british", "British voice", "android:com.google.android.tts", languageTag = "en-GB"),
            VoiceChoice("afrikaans", "Afrikaans voice", "edge", languageTag = "af-ZA"),
            VoiceChoice("duplicate", "Another American voice", "edge", languageTag = "en_US"),
        )
        val languages = VoiceBrowser.languages(catalog)
        assertEquals(listOf("en", "en-GB", "en-US", "af", "af-ZA", "ar", "ar-SA", "fr", "fr-FR"),
            languages)
        assertEquals(listOf("us", "british"), VoiceBrowser.groups(catalog,
            VoiceFilter(provider = "Google", language = languages.first()))
            .flatMap { it.voices }.map { it.id })
        assertEquals(listOf("us"), VoiceBrowser.groups(catalog,
            VoiceFilter(provider = "Google", language = "en-US"))
            .flatMap { it.voices }.map { it.id })
        assertEquals(listOf("british"), VoiceBrowser.groups(catalog,
            VoiceFilter(provider = "Google", language = "en-GB"))
            .flatMap { it.voices }.map { it.id })
    }

    @Test fun localMetadataTracksActualSpeakersWithoutChangingModelIdentity() {
        val choices = LocalModels.voices.filter { ":full" !in it.choice.id }
            .associateBy { it.choice.label.substringBefore(" ·") }
        listOf("Bella", "Sarah", "Lessac", "Amy").forEach {
            assertEquals("en-US", choices.getValue(it).choice.languageTag)
            assertEquals(VoiceGender.FEMALE, choices.getValue(it).choice.gender)
        }
        listOf("Emma", "Isabella", "Alba").forEach {
            assertEquals("en-GB", choices.getValue(it).choice.languageTag)
            assertEquals(VoiceGender.FEMALE, choices.getValue(it).choice.gender)
        }
        listOf("Adam", "Michael", "Ryan", "Danny", "George", "Lewis", "Alan").forEach {
            assertEquals(VoiceGender.MALE, choices.getValue(it).choice.gender)
        }
        assertEquals(9, choices.getValue("George").sid)
        assertEquals("piper:en_US-lessac-medium", choices.getValue("Lessac").choice.id)
    }
}
