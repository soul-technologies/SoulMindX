package com.soultechnologies.soulmindx.integrations.local

import androidx.annotation.Keep

/**
 * The JNI bridge to llama.cpp (app/src/main/cpp/local_model.cpp).
 *
 * Nothing here caches a model: the native side loads the file it is given, generates, and
 * frees it, so a model swap is a setting rather than a rebuild.
 */
@Keep
object LocalNative {

    init {
        System.loadLibrary("harness_local")
    }

    external fun create(): Long
    external fun isCancelled(handle: Long): Boolean
    external fun cancel(handle: Long)
    external fun destroy(handle: Long)

    /**
     * Formats [roles]/[contents] with the model's own chat template, generates up to
     * [output] tokens and hands each piece of text to [callback]. Returns
     * [promptTokens, generatedTokens, endedNaturally].
     */
    external fun generate(
        handle: Long,
        path: ByteArray,
        roles: Array<String>,
        contents: Array<ByteArray>,
        context: Int,
        input: Int,
        output: Int,
        threads: Int,
        callback: Callback,
    ): IntArray

    @Keep
    interface Callback {
        fun onToken(bytes: ByteArray): Boolean
    }
}
