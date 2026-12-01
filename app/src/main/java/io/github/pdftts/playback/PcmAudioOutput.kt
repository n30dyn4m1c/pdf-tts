package io.github.pdftts.playback

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.io.IOException

/**
 * Streams float PCM to an [AudioTrack] and reports which segment is audible.
 *
 * Writes are non-blocking + suspending, so stop/pause/cancel take effect
 * immediately without blocked threads. Each written segment records its start
 * frame ("marker"); comparing markers with the track's playback head tells us
 * exactly which sentence the listener hears, independent of how far ahead
 * synthesis is. A new instance is created per playback session, so frame
 * counters never need resetting.
 */
class PcmAudioOutput(val sampleRate: Int) {

    private val track: AudioTrack = run {
        val minBytes = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT,
        )
        // ~0.5 s of device-side buffering: smooth playback, but still a short highlight lag.
        val bufferBytes = maxOf(minBytes, sampleRate * 4 / 2)
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferBytes)
            .build()
    }

    private var framesWritten = 0L
    private val markers = ArrayDeque<Pair<Int, Long>>() // (segment index, first frame)

    /** Frames actually played so far (the head position is an unsigned 32-bit counter). */
    val framesPlayed: Long get() = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL

    /** Audio queued but not yet heard. */
    val framesBuffered: Long get() = (framesWritten - framesPlayed).coerceAtLeast(0)

    fun play() {
        if (track.state == AudioTrack.STATE_INITIALIZED) track.play()
    }

    fun pause() {
        if (track.state == AudioTrack.STATE_INITIALIZED) track.pause()
    }

    /**
     * Queues one segment's audio followed by [silenceFrames] of silence.
     * Suspends while [paused] is true and while the device buffer is full.
     */
    suspend fun write(segmentIndex: Int, samples: FloatArray, silenceFrames: Int, paused: StateFlow<Boolean>) {
        markers.addLast(segmentIndex to framesWritten)
        writeFully(samples, paused)
        if (silenceFrames > 0) writeFully(FloatArray(silenceFrames), paused)
    }

    private suspend fun writeFully(samples: FloatArray, paused: StateFlow<Boolean>) {
        var offset = 0
        while (offset < samples.size) {
            if (paused.value) paused.first { !it }
            val n = track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_NON_BLOCKING)
            if (n < 0) throw IOException("Audio output error ($n)")
            offset += n
            framesWritten += n
            if (n == 0) delay(20) // device buffer full; wait for it to drain a little
        }
    }

    /** Segment currently audible, or null before the first write. */
    fun audibleSegment(): Int? {
        val played = framesPlayed
        while (markers.size > 1 && markers[1].second <= played) markers.removeFirst()
        return markers.firstOrNull()?.first
    }

    /** Suspends until everything written has been played. */
    suspend fun drain(paused: StateFlow<Boolean>) {
        while (framesPlayed < framesWritten) {
            if (paused.value) paused.first { !it }
            delay(40)
        }
    }

    fun release() {
        runCatching { track.pause(); track.flush() }
        track.release()
    }
}
