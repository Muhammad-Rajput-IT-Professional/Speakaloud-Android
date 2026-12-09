package com.speakaloud.app.speech

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SpeechBufferTest {
    private class Clip : AutoCloseable {
        val closes = AtomicInteger()
        override fun close() { closes.incrementAndGet() }
    }

    @Test fun synthesisCanRunAheadButBlocksWhenLookAheadIsFull() {
        val buffer = SpeechBuffer<Clip>(1)
        val current = Clip()
        val upcoming = Clip()
        val later = Clip()
        val worker = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        try {
            buffer.put(current)
            assertSame(current, buffer.take())
            buffer.put(upcoming)
            val producer = worker.submit {
                started.countDown()
                buffer.put(later)
                buffer.finish()
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertFalse(producer.isDone)
            assertSame(upcoming, buffer.take())
            producer.get(2, TimeUnit.SECONDS)
            assertSame(later, buffer.take())
            assertNull(buffer.take())
            assertEquals(0, current.closes.get())
        } finally {
            buffer.cancel()
            worker.shutdownNow()
        }
    }

    @Test fun cancellationDisposesBufferedAndBlockedAudioAndWakesProducer() {
        val buffer = SpeechBuffer<Clip>(1)
        val queued = Clip()
        val blocked = Clip()
        val worker = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        try {
            buffer.put(queued)
            val producer = worker.submit<Boolean> {
                started.countDown()
                try {
                    buffer.put(blocked)
                    false
                } catch (_: CancellationException) { true }
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            buffer.cancel()
            assertTrue(producer.get(2, TimeUnit.SECONDS))
            buffer.cancel()
            assertEquals(1, queued.closes.get())
            assertEquals(1, blocked.closes.get())
            assertThrows(CancellationException::class.java) { buffer.take() }
        } finally {
            buffer.cancel()
            worker.shutdownNow()
        }
    }

    @Test fun cancellationAlsoWakesConsumerWaitingForFirstAudio() {
        val buffer = SpeechBuffer<Clip>(2)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val consumer = worker.submit<Boolean> {
                try { buffer.take(); false } catch (_: CancellationException) { true }
            }
            buffer.cancel()
            assertTrue(consumer.get(2, TimeUnit.SECONDS))
        } finally {
            buffer.cancel()
            worker.shutdownNow()
        }
    }

    @Test fun generationFailureIsDeliveredOnlyAfterPreparedAudioHasPlayed() {
        val buffer = SpeechBuffer<Clip>(2)
        val prepared = Clip()
        val failure = IllegalStateException("Next request failed")
        buffer.put(prepared)
        buffer.finish(failure)
        buffer.finish()
        assertSame(prepared, buffer.take())
        assertSame(failure, assertThrows(IllegalStateException::class.java) { buffer.take() })
        prepared.close()
        buffer.cancel()
        assertEquals(1, prepared.closes.get())
    }

    @Test fun durationBudgetAndCapacityFollowConsumptionAndCancellation() {
        val buffer = SpeechBuffer<Clip>(2) { 4_000L }
        val first = Clip()
        buffer.put(first)
        buffer.put(Clip())
        assertEquals(8_000L, buffer.weight)
        assertFalse(buffer.hasCapacity)
        assertSame(first, buffer.take())
        assertEquals(4_000L, buffer.weight)
        assertTrue(buffer.hasCapacity)
        first.close()
        buffer.cancel()
        assertEquals(0L, buffer.weight)
        assertFalse(buffer.hasCapacity)
    }
}
