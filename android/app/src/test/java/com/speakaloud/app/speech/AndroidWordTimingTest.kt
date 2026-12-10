package com.speakaloud.app.speech

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class AndroidWordTimingTest {
    private val chunk = SpeechChunk("😀 One, two words.", 31)
    private val aligned = WordTiming.words(chunk).mapIndexed { index, word ->
        SpeechMark(100L + index * 300, word.start, word.end)
    }

    @Test fun missingAndSamsungSentenceRangesUseAcousticWordAlignment() {
        val sentence = listOf(SpeechMark(0, chunk.start, chunk.end))
        listOf(emptyList(), sentence).forEach { native ->
            var calls = 0
            val result = androidWordMarks(chunk, native, SpeechSession()) { calls++; aligned }
            assertEquals(1, calls)
            assertSame(aligned, result)
            assertEquals(listOf("One", "two", "words"), result.map {
                chunk.text.substring(it.start - chunk.start, it.end - chunk.start)
            })
        }
    }

    @Test fun completeNativeWordsKeepTheirExactTimesWithoutRunningAlignment() {
        val native = aligned.mapIndexed { index, mark ->
            mark.copy(millis = 67L + index * 231)
        }.toMutableList()
        // Engines may include punctuation in an otherwise valid word callback.
        native[0] = native[0].copy(end = native[0].end + 1)
        native[2] = native[2].copy(end = native[2].end + 1)
        assertSame(native, androidWordMarks(chunk, native, SpeechSession()) {
            fail("Good native callbacks must not install or run alignment")
            emptyList()
        })
    }

    @Test fun mixedPartialOverlappingAndUntimedCallbacksCannotMasqueradeAsWords() {
        val bad = listOf(
            aligned.dropLast(1),
            aligned.toMutableList().apply { this[0] = first().copy(end = chunk.end) },
            aligned.toMutableList().apply { this[1] = this[1].copy(start = this[1].start + 1) },
            aligned.map { it.copy(millis = 0) },
            aligned.reversed(),
            aligned.toMutableList().apply { this[0] = first().copy(millis = -1) },
            aligned.toMutableList().apply { this[0] = first().copy(start = chunk.start - 1) },
        )
        bad.forEach { native ->
            assertSame(aligned, androidWordMarks(chunk, native, SpeechSession()) { aligned })
        }
    }

    @Test fun cancelledSessionCannotStartAlignmentOrReturnNativeMarks() {
        val session = SpeechSession().apply { cancelled.set(true) }
        listOf(emptyList(), aligned).forEach { native ->
            assertThrows(CancellationException::class.java) {
                androidWordMarks(chunk, native, session) {
                    fail("Cancelled work must not start alignment")
                    emptyList()
                }
            }
        }
    }

    @Test fun cancellationDuringInferenceDiscardsItsFinishedMarks() {
        val session = SpeechSession()
        assertThrows(CancellationException::class.java) {
            androidWordMarks(chunk, emptyList(), session) {
                session.cancelled.set(true)
                aligned
            }
        }
    }

    @Test fun alignmentCancellationIsNotSwallowedOrReplacedWithSentenceMarks() {
        assertThrows(CancellationException::class.java) {
            androidWordMarks(chunk, listOf(SpeechMark(0, chunk.start, chunk.end)), SpeechSession()) {
                throw CancellationException()
            }
        }
    }
}
