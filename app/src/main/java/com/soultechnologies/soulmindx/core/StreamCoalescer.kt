package com.soultechnologies.soulmindx.core

/**
 * Batches a stream of model deltas into a few redraws a second.
 *
 * The chat screen used to push a new state for every token. On a 4 GB phone that is hundreds of
 * recompositions for one answer, and it is why a long reply crawled while the model itself was
 * done. The window is short enough that the text still looks like it is being typed.
 */
class StreamCoalescer(private val windowMs: Long = 70L) {

    private var lastEmit = 0L
    private var emitted = false

    /** True when enough time has passed since the last redraw, so the caller may publish. */
    fun shouldEmit(now: Long): Boolean {
        // The first delta of an answer is published at once: holding it back made the reply look
        // late even when the model had already started writing.
        if (emitted && now - lastEmit < windowMs) return false
        emitted = true
        lastEmit = now
        return true
    }

    /** Forget the last redraw, so the next delta publishes immediately. */
    fun reset() {
        lastEmit = 0L
        emitted = false
    }
}
