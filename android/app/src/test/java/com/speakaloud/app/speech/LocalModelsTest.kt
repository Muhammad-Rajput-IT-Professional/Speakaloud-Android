package com.speakaloud.app.speech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LocalModelsTest {
    @Test fun deletingOneSharedModelPreservesOtherDownloadsAndPronunciationData() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.noBackupFilesDir, "speech-models")
        val models = LocalModels(context, OkHttpClient())
        val bundle = LocalModels.voices.first { it.choice.id.startsWith("piper:en_GB-vctk") }
        val other = LocalModels.voices.first { it.choice.id == "piper:en_GB-alan-medium" }
        fun install(voice: LocalVoice) = File(root, voice.model.name.removeSuffix(".tar.bz2")).apply {
            mkdirs()
            File(this, ".complete").writeText(voice.model.sha256 + "\n")
        }
        try {
            val target = install(bundle)
            val preserved = install(other)
            val data = File(root, "phonemizer-1.6.1/data").apply { parentFile!!.mkdirs(); writeText("data") }
            val partial = File(root, "${bundle.model.name}.download.part").apply { writeText("partial") }
            assertTrue(models.snapshot().single { bundle.choice.id in it.voiceIds }.installed)
            models.delete(bundle.choice.id)
            assertFalse(target.exists())
            assertFalse(partial.exists())
            assertTrue(preserved.exists())
            assertTrue(data.isFile)
            assertFalse(models.snapshot().single { bundle.choice.id in it.voiceIds }.installed)
            assertTrue(models.snapshot().single { other.choice.id in it.voiceIds }.installed)
            models.delete()
            assertFalse(root.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
