package com.soultechnologies.soulmindx.voice

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder

/**
 * The microphone and the speaker for a live call.
 *
 * Capture is 16 kHz mono 16-bit, which is what the live model takes; playback is 24 kHz mono
 * 16-bit, which is what it returns. Both run on their own thread or stream so the call never
 * waits for a whole sentence. The caller must hold the microphone permission before [startCapture].
 */
class LiveAudio(
    private val onChunk: (ByteArray) -> Unit,
    private val onLevel: (Float) -> Unit
) {

    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var captureThread: Thread? = null

    @Volatile
    private var capturing = false

    @SuppressLint("MissingPermission")
    fun startCapture(): Boolean {
        if (capturing) return true
        val minBuffer = AudioRecord.getMinBufferSize(
            CAPTURE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) return false
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                CAPTURE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuffer * 4
            )
        }.getOrNull() ?: return false
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }
        record = recorder
        capturing = true
        runCatching { recorder.startRecording() }
        captureThread = Thread {
            val buffer = ByteArray(CHUNK_BYTES)
            while (capturing) {
                val read = runCatching { recorder.read(buffer, 0, buffer.size) }.getOrDefault(0)
                if (read > 0) {
                    val chunk = buffer.copyOf(read)
                    onLevel(peakLevel(chunk))
                    onChunk(chunk)
                }
            }
        }.also { it.start() }
        return true
    }

    fun stopCapture() {
        capturing = false
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        captureThread = null
        onLevel(0f)
    }

    fun startPlayback(): Boolean {
        if (track != null) return true
        val minBuffer = AudioTrack.getMinBufferSize(
            PLAYBACK_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val player = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(PLAYBACK_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer * 2, 8192))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return false
        if (player.state != AudioTrack.STATE_INITIALIZED) {
            player.release()
            return false
        }
        track = player
        runCatching { player.play() }
        return true
    }

    fun play(pcm16: ByteArray) {
        if (pcm16.isEmpty()) return
        runCatching { track?.write(pcm16, 0, pcm16.size) }
    }

    /** Stop the voice that is playing right now, for when he starts talking over it. */
    fun flushPlayback() {
        runCatching { track?.pause(); track?.flush(); track?.play() }
    }

    fun stop() {
        stopCapture()
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
    }

    private fun peakLevel(chunk: ByteArray): Float {
        var peak = 0
        var index = 0
        while (index + 1 < chunk.size) {
            val sample = ((chunk[index].toInt() and 0xFF) or (chunk[index + 1].toInt() shl 8)).toShort().toInt()
            val magnitude = if (sample < 0) -sample else sample
            if (magnitude > peak) peak = magnitude
            index += 2
        }
        return (peak / 32768f).coerceIn(0f, 1f)
    }

    companion object {
        const val CAPTURE_RATE = 16000
        const val PLAYBACK_RATE = 24000
        private const val CHUNK_BYTES = 3200 // 100 ms of 16 kHz mono 16-bit
    }
}
