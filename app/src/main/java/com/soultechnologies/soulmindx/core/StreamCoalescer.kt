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

    /** True when enough time has passed since the last redraw, so the caller may publish. */
    fun shouldEmit(now: Long): Boolean {
        if (now - lastEmit < windowMs) return false
        lastEmit = now
        return true
    }

    /** Forget the last redraw, so the next delta publishes immediately. */
    fun reset() {
        lastEmit = 0L
    }
}
