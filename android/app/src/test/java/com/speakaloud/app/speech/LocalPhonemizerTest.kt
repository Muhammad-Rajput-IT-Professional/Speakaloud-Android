package com.speakaloud.app.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LocalPhonemizerTest {
    @Test fun bundledRulesInstallAtomicallyAndCorruptionIsRepairedBeforeNativeInitialization() {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.noBackupFilesDir, "phonemizer-regression")
        val installer = LocalPhonemizer(context.assets)
        try {
            val installed = installer.prepare(root, SpeechSession()) {}
            val dictionary = File(installed, "espeak-ng-data/en_dict")
            val original = context.assets.open("espeak-ng-data/en_dict").use { it.readBytes() }
            assertArrayEquals(original, dictionary.readBytes())
            assertTrue(File(installed, ".complete").isFile)
            assertFalse(File(root, "phonemizer-1.6.1.staging").exists())
            dictionary.writeText("interrupted or corrupted extraction")
            installer.prepare(root, SpeechSession()) {}
            assertArrayEquals(original, dictionary.readBytes())
            assertFalse(File(root, "phonemizer-1.6.1.staging").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
