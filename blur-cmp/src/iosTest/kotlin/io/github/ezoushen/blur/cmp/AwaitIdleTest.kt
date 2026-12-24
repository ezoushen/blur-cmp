package io.github.ezoushen.blur.cmp

import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import platform.CoreFoundation.CFRunLoopRunInMode
import platform.CoreFoundation.kCFRunLoopDefaultMode

@OptIn(ExperimentalForeignApi::class)
class AwaitIdleTest {
    private val queue = ArrayDeque<Runnable>()
    private val dispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue += block }
    }
    private var resumed = 0
    private val scope = CoroutineScope(dispatcher)

    private fun waitForIdle() = scope.launch {
        awaitIdle()
        resumed++
    }.also { runQueue() }

    private fun runQueue() { while (queue.isNotEmpty()) queue.removeFirst().run() }

    private fun runLoopUntilQueued() {
        repeat(100) { if (queue.isEmpty()) CFRunLoopRunInMode(kCFRunLoopDefaultMode, 0.01, false) }
        assertEquals(1, queue.size, "the run loop never went idle")
    }

    @Test
    fun resumesWhenTheRunLoopIsIdle() {
        waitForIdle()
        assertEquals(0, resumed)
        runLoopUntilQueued()
        runQueue()
        assertEquals(1, resumed)
    }

    /** Using the observer after it is freed only crashes once its memory is reused, hence the repeats. */
    @Test
    fun canBeCancelledBetweenIdleAndResuming() {
        repeat(300) {
            val job = waitForIdle()
            runLoopUntilQueued()
            job.cancel()
            runQueue()
        }
        assertEquals(0, resumed)
    }

    @Test
    fun canBeCancelledBeforeIdle() {
        waitForIdle().cancel()
        runQueue()
        CFRunLoopRunInMode(kCFRunLoopDefaultMode, 0.05, false)
        assertEquals(0, resumed)
        assertEquals(0, queue.size)
    }
}
