package com.soultechnologies.soulmindx

import com.soultechnologies.soulmindx.core.StreamCoalescer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The redraw budget of one answer.
 *
 * Every token used to push a new state into Compose. A 500-token answer therefore meant 500
 * recompositions of the message list on a 4 GB phone, which is the weight he feels while the
 * model is already finished. The window keeps the typing effect and cuts the count.
 */
class StreamCoalescerTest {

    @Test
    fun aFastStreamRedrawsAFewTimesASecond() {
        val coalescer = StreamCoalescer(windowMs = 70)
        var redraws = 0
        // 500 deltas, one millisecond apart: half a second of a fast local model.
        for (i in 0 until 500) {
            if (coalescer.shouldEmit(1_000L + i)) redraws++
        }
        assertTrue("500 deltas produced $redraws redraws", redraws <= 8)
        assertTrue("nothing was drawn at all", redraws >= 1)
    }

    @Test
    fun aSlowStreamStillShowsEveryToken() {
        val coalescer = StreamCoalescer(windowMs = 70)
        var redraws = 0
        for (i in 0 until 10) {
            if (coalescer.shouldEmit(1_000L + i * 100L)) redraws++
        }
        assertEquals(10, redraws)
    }

    @Test
    fun theFirstDeltaIsNeverHeldBack() {
        val coalescer = StreamCoalescer(windowMs = 70)
        assertTrue(coalescer.shouldEmit(5L))
        assertFalse(coalescer.shouldEmit(6L))
        assertTrue(coalescer.shouldEmit(75L))
    }

    @Test
    fun resetPublishesTheNextDeltaImmediately() {
        val coalescer = StreamCoalescer(windowMs = 70)
        assertTrue(coalescer.shouldEmit(1_000L))
        assertFalse(coalescer.shouldEmit(1_001L))
        coalescer.reset()
        assertTrue(coalescer.shouldEmit(1_002L))
    }
}
