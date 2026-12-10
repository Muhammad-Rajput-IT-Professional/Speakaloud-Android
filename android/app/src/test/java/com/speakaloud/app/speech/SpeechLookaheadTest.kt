package com.speakaloud.app.speech

import org.junit.Assert.*
import org.junit.Test

class SpeechLookaheadTest {
    private fun page(millis: Long, eligible: Boolean = true) = SpeechLookahead.Page(millis, eligible)

    @Test fun seedsBothFuturePagesBeforeDeepeningCurrentBuffer() {
        assertEquals(0, SpeechLookahead.next(listOf(page(0), page(0), page(0))))
        assertEquals(1, SpeechLookahead.next(listOf(page(30_000), page(0), page(0))))
        assertEquals(2, SpeechLookahead.next(listOf(page(30_000), page(12_000), page(0))))
        assertEquals(0, SpeechLookahead.next(listOf(page(30_000), page(12_000), page(8_000))))
    }

    @Test fun fullOrFinishedCurrentBufferCannotBlockUpcomingGeneration() {
        assertEquals(1, SpeechLookahead.next(listOf(page(0, false), page(0), page(0))))
        assertEquals(2, SpeechLookahead.next(listOf(page(0, false), page(0, false), page(0))))
    }

    @Test fun protectsCurrentPlaybackAndBoundsLookahead() {
        assertEquals(0, SpeechLookahead.next(listOf(page(10_000), page(0), page(0))))
        assertNull(SpeechLookahead.next(listOf(page(90_000), page(60_000), page(30_000))))
        assertNull(SpeechLookahead.next(listOf(page(0, false), page(0, false))))
        assertNull(SpeechLookahead.next(emptyList()))
    }

    @Test fun playingAudioCountsTowardSafetyBudgetInsteadOfStarvingFuturePages() {
        assertEquals(1, SpeechLookahead.next(listOf(
            SpeechLookahead.Page(0, true, playingMillis = 45_000), page(0), page(0))))
        assertEquals(2, SpeechLookahead.next(listOf(
            SpeechLookahead.Page(10_000, true, playingMillis = 25_000), page(12_000), page(0))))
        assertEquals(0, SpeechLookahead.next(listOf(
            SpeechLookahead.Page(0, true, playingMillis = 5_000), page(0), page(0))))
    }

    @Test fun longPlayingClipStillLeavesAQueuedClipToWakeProductionLater() {
        assertEquals(1, SpeechLookahead.next(listOf(
            SpeechLookahead.Page(0, true, playingMillis = 180_000), page(0), page(0))))
        assertEquals(0, SpeechLookahead.next(listOf(
            SpeechLookahead.Page(0, true, playingMillis = 180_000), page(60_000), page(30_000))))
        assertNull(SpeechLookahead.next(listOf(
            SpeechLookahead.Page(100_000, true, playingMillis = 180_000), page(60_000), page(30_000))))
    }
}
