package io.github.ezoushen.blur.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImageReaderExtTest {
    @Test
    fun returnsNullWhenNoImageIsReady() {
        val reader = QueueFake(emptyList())

        assertNull(acquireLatestBounded(4, reader::acquire, reader::close))
        assertEquals(1, reader.acquires)
        assertTrue(reader.closed.isEmpty())
    }

    @Test
    fun returnsTheNewestAndClosesOlderImages() {
        val reader = QueueFake(listOf(1, 2, 3))

        assertEquals(3, acquireLatestBounded(4, reader::acquire, reader::close))
        assertEquals(listOf(1, 2), reader.closed)
        assertEquals(setOf(3), reader.open)
        assertEquals(4, reader.acquires)
    }

    @Test
    fun returnsTheOnlyImageWhenMaxImagesIsOne() {
        val reader = QueueFake(listOf(7))

        assertEquals(7, acquireLatestBounded(1, reader::acquire, reader::close))
        assertEquals(1, reader.acquires)
        assertTrue(reader.closed.isEmpty())
    }

    @Test
    fun stopsAtMaxImagesWhenTheReaderNeverReportsEmpty() {
        val reader = AlwaysReadyFake(maxImages = 4)

        assertEquals(3, acquireLatestBounded(4, reader::acquire, reader::close))
        assertEquals(4, reader.acquires)
        assertEquals(listOf(0, 1, 2), reader.closed)
        assertEquals(setOf(3), reader.open)
        assertEquals(2, reader.maxOpen)
    }

    @Test
    fun propagatesTooManyImagesOnTheFirstAcquire() {
        assertFailsWith<IllegalStateException> {
            acquireLatestBounded(4, { throw IllegalStateException("maxImages has already been acquired") }, {})
        }
    }

    @Test
    fun stopsDrainingWhenTooManyImagesAreHeld() {
        var acquires = 0
        val closed = mutableListOf<Int>()

        val result = acquireLatestBounded(
            maxImages = 4,
            acquireNext = {
                acquires++
                if (acquires == 1) 1 else throw IllegalStateException("maxImages has already been acquired")
            },
            close = closed::add,
        )

        assertEquals(1, result)
        assertEquals(2, acquires)
        assertTrue(closed.isEmpty())
    }

    @Test
    fun closesTheHeldImageWhenAcquiringThrows() {
        var acquires = 0
        val closed = mutableListOf<Int>()

        assertFailsWith<IllegalArgumentException> {
            acquireLatestBounded(
                maxImages = 4,
                acquireNext = {
                    acquires++
                    if (acquires == 1) 1 else throw IllegalArgumentException("unexpected")
                },
                close = closed::add,
            )
        }
        assertEquals(listOf(1), closed)
    }

    private class QueueFake(frames: List<Int>) {
        private val available = ArrayDeque(frames)
        val closed = mutableListOf<Int>()
        val open = mutableSetOf<Int>()
        var acquires = 0

        fun acquire(): Int? {
            acquires++
            check(acquires <= 16) { "acquireLatestBounded did not stop" }
            val frame = available.removeFirstOrNull() ?: return null
            open += frame
            return frame
        }

        fun close(frame: Int) {
            closed += frame
            open -= frame
        }
    }

    private class AlwaysReadyFake(private val maxImages: Int) {
        val closed = mutableListOf<Int>()
        val open = mutableSetOf<Int>()
        var acquires = 0
        var maxOpen = 0
        private var next = 0

        fun acquire(): Int {
            acquires++
            check(acquires <= maxImages + 2) { "acquireLatestBounded did not stop at maxImages=$maxImages" }
            val frame = next++
            open += frame
            maxOpen = maxOf(maxOpen, open.size)
            return frame
        }

        fun close(frame: Int) {
            closed += frame
            open -= frame
        }
    }
}
