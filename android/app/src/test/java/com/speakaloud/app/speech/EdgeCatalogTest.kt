package com.speakaloud.app.speech

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EdgeCatalogTest {
    private val catalog = """[{"Name":"Microsoft Server Speech Text to Speech Voice (en-US, AriaNeural)","ShortName":"en-US-AriaNeural","Locale":"en-US","FriendlyName":"Aria","Gender":"Female"}]"""

    @Test fun smallCompleteCatalogueDoesNotRequireFourMegabytesOfResponseData() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            assertTrue(chain.request().url.encodedPath.endsWith("/voices/list"))
            assertEquals("2-143.0.3650.75", chain.request().url.queryParameter("Sec-MS-GEC-Version"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(catalog.toResponseBody()).build()
        }.build()
        val voices = EdgeSpeech(client).voices(SpeechSession())
        assertEquals(1, voices.size)
        assertEquals("edge", voices.single().engine)
        assertEquals("Aria · en-US", voices.single().label)
        assertEquals("Microsoft Server Speech Text to Speech Voice (en-US, AriaNeural)", voices.single().id)
        assertEquals("Edge", voices.single().provider)
        assertEquals("en-US", voices.single().languageTag)
        assertEquals(VoiceGender.FEMALE, voices.single().gender)
    }

    @Test fun forbiddenResponseRetriesOnceWithServerClockInsteadOfLegacyToken() {
        val attempts = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val first = attempts.getAndIncrement() == 0
            if (!first) assertEquals(
                "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
                chain.request().url.queryParameter("Sec-MS-GEC"),
            )
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (first) 403 else 200).message(if (first) "Forbidden" else "OK")
                .header("Date", "Tue, 14 Nov 2023 22:13:20 GMT")
                .body((if (first) "" else catalog).toResponseBody()).build()
        }.build()
        assertEquals(1, EdgeSpeech(client).voices(SpeechSession()).size)
        assertEquals(2, attempts.get())
    }

    @Test fun absentGenderIsNotGuessedFromVoiceName() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body(catalog.replace(",\"Gender\":\"Female\"", "").toResponseBody()).build()
        }.build()
        assertEquals(VoiceGender.NOT_PROVIDED, EdgeSpeech(client).voices(SpeechSession()).single().gender)
    }

    @Test fun cancellingDiscoveryCancelsTheOutstandingHttpCall() {
        val entered = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            entered.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue(chain.call().isCanceled())
            throw IOException("Cancelled")
        }.build()
        val executor = Executors.newSingleThreadExecutor()
        val session = SpeechSession()
        try {
            val future = executor.submit<Boolean> {
                try {
                    EdgeSpeech(client).voices(session)
                    false
                } catch (_: IOException) {
                    true
                }
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            session.cancelNetwork()
            assertTrue(future.get(2, TimeUnit.SECONDS))
        } finally {
            session.cancelNetwork()
            executor.shutdownNow()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
