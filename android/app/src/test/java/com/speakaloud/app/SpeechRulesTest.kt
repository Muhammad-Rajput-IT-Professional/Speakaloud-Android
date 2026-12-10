package com.speakaloud.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeechRulesTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences("reader", Context.MODE_PRIVATE)

    @Before fun setup() { prefs.edit().clear().commit() }

    @Test fun legacyDictionaryRemainsUntilSaveAndMigratesWithoutLosingRules() {
        prefs.edit().putString("dictionary", "PBUH = Personal wording\nAKS = Azure Kubernetes Service")
            .putBoolean("defaultRules", false).commit()
        val rules = SpeechRules(context)
        val previous = rules.customRules
        assertEquals(listOf(PronunciationRule("PBUH", "Personal wording"),
            PronunciationRule("AKS", "Azure Kubernetes Service")), previous)
        assertTrue(prefs.contains("dictionary"))
        assertEquals("Personal wording Azure Kubernetes Service", rules.apply("PBUH AKS"))
        val updated = previous + PronunciationRule("\\bID\\d+\\b", "identifier", true)
        rules.save(updated, false)
        assertFalse(prefs.contains("dictionary"))
        assertEquals(updated, SpeechRules(context).customRules)
        assertEquals("identifier Personal wording", SpeechRules(context).apply("ID42 PBUH"))
    }

    @Test fun customRulesRemainActiveWithoutBuiltInsAndOverrideTheirMatchingTerms() {
        val rules = SpeechRules(context)
        rules.customRules = listOf(PronunciationRule("PBUH", "Peace Be Upon Him"))
        rules.defaultsEnabled = false
        assertEquals("Peace Be Upon Him AMA", rules.apply("pbuh AMA"))
        rules.defaultsEnabled = true
        assertEquals("Peace Be Upon Him Azure Monitor Agent", rules.apply("PBUH AMA"))
    }

    @Test fun literalAndRegexRowsHaveDifferentMatchingAndPlainSpokenReplacements() {
        val rules = SpeechRules(context)
        assertEquals("spoken XP.B.U.H. P-B-U-H.", rules.apply("P.B.U.H. XP.B.U.H. P-B-U-H.",
            listOf(PronunciationRule("P.B.U.H.", "spoken")), false))
        assertEquals("Peace Be Upon Him Peace Be Upon Him XPBUH",
            rules.apply("PBUH P.B.U.H. XPBUH",
                listOf(PronunciationRule("\\bP\\.?B\\.?U\\.?H\\b\\.?", "Peace Be Upon Him", true)), false))
        assertEquals("\$1 costs \$5", rules.apply("ID42",
            listOf(PronunciationRule("ID\\d+", "\$1 costs \$5", true)), false))
        assertEquals("Keep words.", rules.apply("Keep [42] words.",
            listOf(PronunciationRule("\\[\\d+\\]", "", true)), false))
    }

    @Test fun invalidRegexCannotPartiallyOverwriteSavedRulesOrBuiltInPreference() {
        val rules = SpeechRules(context)
        val original = listOf(PronunciationRule("PBUH", "Peace Be Upon Him"))
        rules.save(original, true)
        assertThrows(IllegalArgumentException::class.java) {
            rules.save(listOf(PronunciationRule("[", "broken", true)), false)
        }
        assertEquals(original, rules.customRules)
        assertTrue(rules.defaultsEnabled)
        assertThrows(IllegalArgumentException::class.java) {
            rules.save(listOf(PronunciationRule("", "missing source")), false)
        }
    }
}
