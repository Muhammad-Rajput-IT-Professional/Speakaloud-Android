package com.speakaloud.app.speech

import java.util.ArrayDeque
import java.util.concurrent.CancellationException

internal class SpeechBuffer<T : AutoCloseable>(
    private val capacity: Int, private val measure: (T) -> Long = { 1L },
) {
    private val lock = Object()
    private val items = ArrayDeque<T>()
    private var finished = false
    private var cancelled = false
    private var failure: Throwable? = null

    init { require(capacity > 0) }

    val hasCapacity: Boolean get() = synchronized(lock) { !finished && !cancelled && items.size < capacity }
    val weight: Long get() = synchronized(lock) { items.sumOf(measure) }
    val failed: Boolean get() = synchronized(lock) { failure != null }
    val ended: Boolean get() = synchronized(lock) { finished && items.isEmpty() }

    fun put(item: T) {
        synchronized(lock) {
            try {
                while (items.size == capacity && !cancelled && !finished) lock.wait()
                if (cancelled || finished) throw CancellationException()
                items.addLast(item)
                lock.notifyAll()
            } catch (e: Throwable) {
                item.close()
                throw e
            }
        }
    }

    fun take(timeoutMillis: Long = 0): T? = synchronized(lock) {
        while (items.isEmpty() && !finished && !cancelled) {
            lock.wait(timeoutMillis)
            if (timeoutMillis > 0 && items.isEmpty() && !finished && !cancelled) return@synchronized null
        }
        if (cancelled) throw CancellationException()
        if (items.isNotEmpty()) items.removeFirst().also { lock.notifyAll() }
        else {
            failure?.let { throw it }
            null
        }
    }

    fun finish(error: Throwable? = null) = synchronized(lock) {
        if (!finished) {
            finished = true
            failure = error
        }
        lock.notifyAll()
    }

    fun cancel() = synchronized(lock) {
        cancelled = true
        while (items.isNotEmpty()) items.removeFirst().close()
        lock.notifyAll()
    }
}
