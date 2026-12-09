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
@Config(sdk = [34])
class BundledAlignmentTest {
    @Test fun firstInstallUsesVerifiedBundledDataWithoutAnyNetworkRequest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.noBackupFilesDir, "speech-models").apply { mkdirs() }
        val client = OkHttpClient.Builder().addInterceptor {
            throw AssertionError("Bundled word timing must not access the network")
        }.build()
        val models = LocalModels(context, client)
        val asset = LocalModels::class.java.getDeclaredField("ALIGNMENT")
            .apply { isAccessible = true }.get(null) as ModelAsset
        val install = LocalModels::class.java.declaredMethods.single { it.name == "install" }
            .apply { isAccessible = true }
        try {
            val directory = install.invoke(models, asset, SpeechSession(), { _: String -> }) as File
            assertTrue(File(directory, "final.alimdl").length() > 0)
            assertTrue(File(directory, "lexicon.txt").length() > 0)
            assertEquals(asset.sha256, File(directory, ".complete").readLines().first())
            assertFalse(File(root, "${asset.name}.download").exists())
            assertFalse(File(root, "${directory.name}.staging").exists())
        } finally {
            models.release()
            root.deleteRecursively()
        }
    }
}
