package com.speakaloud.app.speech

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CancellationException

class LocalWordTimingTest {
    @Test fun androidPcm16WavSkipsOddMetadataAndKeepsSampleRateAndDuration() {
        val pcm = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0).putShort(16384).putShort(-16384).putShort(32767).array()
        withWave(wav(pcm, metadata = true)) { file ->
            val audio = LocalWordTiming.readWave(file, SpeechSession())
            assertEquals(24000, audio.sampleRate)
            assertArrayEquals(floatArrayOf(0f, .5f, -.5f, 32767 / 32768f), audio.samples, 0.00001f)
            assertEquals(4f / 24000, audio.samples.size.toFloat() / audio.sampleRate, 0f)
        }
    }

    @Test fun stereoDownmixUsesFramesNotInterleavedSampleCount() {
        val pcm = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(16384).putShort(0).putShort(-16384).putShort(16384).array()
        withWave(wav(pcm, channels = 2)) { file ->
            val audio = LocalWordTiming.readWave(file, SpeechSession())
            assertArrayEquals(floatArrayOf(.25f, 0f), audio.samples, 0f)
        }
    }

    @Test fun androidPcm8AndFloatAudioAreNormalizedForAlignment() {
        withWave(wav(byteArrayOf(0, -128, -1), bits = 8)) { file ->
            assertArrayEquals(floatArrayOf(-1f, 0f, 127 / 128f),
                LocalWordTiming.readWave(file, SpeechSession()).samples, 0f)
        }
        val pcm = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(-.75f).putFloat(0f).putFloat(.5f).array()
        withWave(wav(pcm, bits = 32, format = 3)) { file ->
            assertArrayEquals(floatArrayOf(-.75f, 0f, .5f),
                LocalWordTiming.readWave(file, SpeechSession()).samples, 0f)
        }
    }

    @Test fun cancelledSessionDoesNotEvenOpenAndroidWav() {
        val session = SpeechSession().apply { cancelled.set(true) }
        assertThrows(CancellationException::class.java) {
            LocalWordTiming.readWave(File("build", "absent-speech.wav"), session)
        }
    }

    @Test fun truncatedUnsupportedAndMisalignedAudioAreRejectedBeforeInference() {
        val valid = wav(byteArrayOf(0, 0, 1, 0))
        val invalid = listOf(
            valid.copyOf(valid.size - 1),
            wav(byteArrayOf(0, 0), format = 6),
            wav(byteArrayOf(0, 0, 0)),
            wav(byteArrayOf()),
            wav(byteArrayOf(0, 0), rate = 0),
        )
        invalid.forEach { bytes ->
            withWave(bytes) { file ->
                assertThrows(IllegalStateException::class.java) {
                    LocalWordTiming.readWave(file, SpeechSession())
                }
            }
        }
    }

    @Test fun nonFiniteFloatAudioCannotReachTheAcousticModel() {
        val pcm = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN).array()
        withWave(wav(pcm, bits = 32, format = 3)) { file ->
            assertThrows(IllegalStateException::class.java) {
                LocalWordTiming.readWave(file, SpeechSession())
            }
        }
    }

    private fun withWave(bytes: ByteArray, block: (File) -> Unit) {
        val file = File("build", "word-timing-${UUID.randomUUID()}.wav")
        file.parentFile!!.mkdirs()
        try {
            file.writeBytes(bytes)
            block(file)
        } finally { file.delete() }
    }

    private fun wav(
        pcm: ByteArray, bits: Int = 16, channels: Int = 1, format: Int = 1,
        rate: Int = 24000, metadata: Boolean = false,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        fun part(id: String, data: ByteArray) {
            body.write(id.toByteArray(Charsets.US_ASCII))
            body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
            body.write(data)
            if (data.size % 2 != 0) body.write(0)
        }
        val block = channels * bits / 8
        val fmt = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(format.toShort()).putShort(channels.toShort()).putInt(rate)
            .putInt(rate * block).putShort(block.toShort()).putShort(bits.toShort()).array()
        part("fmt ", fmt)
        if (metadata) part("JUNK", byteArrayOf(1, 2, 3))
        part("data", pcm)
        return "RIFF".toByteArray(Charsets.US_ASCII) +
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(body.size() + 4).array() +
            "WAVE".toByteArray(Charsets.US_ASCII) + body.toByteArray()
    }
}
