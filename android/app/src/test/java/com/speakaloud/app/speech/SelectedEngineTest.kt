package com.speakaloud.app.speech

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.speech.tts.TextToSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class SelectedEngineTest {
    @Test fun failedSelectedEngineCannotSilentlyBindAnotherEngineOrImplicitIntent() {
        var binds = 0
        val base = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
                binds++
                return true
            }
        }
        val selected = SelectedEngineContext(base, "vendor.selected")
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        fun intent(pkg: String? = null) = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(pkg)
        assertTrue(selected.bindService(intent("vendor.selected"), connection, 0))
        assertFalse(selected.bindService(intent("vendor.fallback"), connection, 0))
        assertFalse(selected.bindService(intent(), connection, 0))
        assertTrue(selected.bindService(intent().setComponent(
            ComponentName("vendor.selected", "SpeechService")), connection, 0))
        assertEquals(2, binds)
    }
}
