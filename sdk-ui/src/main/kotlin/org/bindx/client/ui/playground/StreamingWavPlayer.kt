package org.bindx.client.ui.playground

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bindx.runtime.common.audio.Pcm16OddTail

/**
 * Plays a growing WAV byte stream. The first 44 bytes are the header; later bytes are PCM16.
 * [release] stops the track. A finished clip is left playing so the tail is not cut off.
 */
class StreamingWavPlayer(
    initialSpeed: Float = 1.0f,
) {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val header = ByteArrayOutputStream()
    private var track: AudioTrack? = null
    private var writer: Job? = null
    private val oddTail = Pcm16OddTail()
    private var sampleRate: Int = 0
    private var bufferBytes: Int = 0
    private val framesWritten = AtomicInteger(0)
    private var released = false
    @Volatile private var playbackSpeed: Float = initialSpeed.coerceIn(0.5f, 2.0f)
    var started: Boolean = false
        private set

    fun setPlaybackSpeed(speed: Float) {
        val clamped = if (speed.isFinite()) speed.coerceIn(0.5f, 2.0f) else 1.0f
        playbackSpeed = clamped
        val current = track ?: return
        try {
            current.playbackParams = PlaybackParams().setSpeed(clamped).setPitch(1.0f)
        } catch (_: Exception) {
        }
    }

    fun push(chunk: ByteArray, scope: CoroutineScope) {
        if (chunk.isEmpty()) return
        if (!started) {
            header.write(chunk)
            val all = header.toByteArray()
            if (all.size < 44) return
            if (all[0] != 'R'.code.toByte() || all[1] != 'I'.code.toByte() ||
                all[2] != 'F'.code.toByte() || all[3] != 'F'.code.toByte()
            ) {
                return
            }
            val rate = (all[24].toInt() and 0xFF) or
                ((all[25].toInt() and 0xFF) shl 8) or
                ((all[26].toInt() and 0xFF) shl 16) or
                ((all[27].toInt() and 0xFF) shl 24)
            if (rate <= 0) return
            val opened = openTrack(rate) ?: return
            track = opened
            try {
                opened.playbackParams = PlaybackParams().setSpeed(playbackSpeed).setPitch(1.0f)
            } catch (_: Exception) {
            }
            opened.play()
            started = true
            writer = scope.launch(Dispatchers.IO) {
                try {
                    for (pcm in incoming) writeAll(opened, pcm)
                } catch (_: Exception) {
                }
            }
            header.reset()
            enqueue(all.copyOfRange(44, all.size))
        } else {
            enqueue(chunk)
        }
    }

    fun endOfStream() {
        oddTail.finish()?.let { incoming.trySend(it) }
        incoming.close()
    }

    /**
     * Waits until the track has played the frames already written, then a little longer for the speaker.
     * Returns immediately when [release] already stopped the track.
     */
    suspend fun awaitDrained() {
        if (released || !started) return
        try {
            writer?.join()
        } catch (_: Exception) {
        }
        if (released) return
        val opened = track ?: return
        val rate = sampleRate
        val need = framesWritten.get()
        if (rate <= 0 || need <= 0) return
        val bufferMs = (bufferBytes.coerceAtLeast(1) * 1000L / (rate * 2) / playbackSpeed.toDouble()).toLong()
        val speakerMs = 400L
        val deadline = SystemClock.elapsedRealtime() + bufferMs + speakerMs
        while (currentCoroutineContext().isActive && !released) {
            val head = try {
                opened.playbackHeadPosition.toLong() and 0xffffffffL
            } catch (_: Exception) {
                return
            }
            if (head >= need) {
                delay(speakerMs)
                return
            }
            if (SystemClock.elapsedRealtime() >= deadline) return
            delay(20)
        }
    }

    fun release() {
        if (released) return
        released = true
        writer?.cancel()
        incoming.close()
        val current = track
        track = null
        started = false
        try {
            current?.pause()
            current?.flush()
            current?.release()
        } catch (_: Exception) {
        }
    }

    private fun enqueue(pcm: ByteArray) {
        oddTail.push(pcm)?.let { incoming.trySend(it) }
    }

    private fun openTrack(rate: Int): AudioTrack? {
        val min = AudioTrack.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (min <= 0) return null
        val size = max(min, rate * 2)
        sampleRate = rate
        bufferBytes = size
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(size)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            null
        }
    }

    private fun writeAll(opened: AudioTrack, pcm: ByteArray) {
        var off = 0
        while (off < pcm.size) {
            val wrote = opened.write(pcm, off, pcm.size - off, AudioTrack.WRITE_BLOCKING)
            if (wrote <= 0) return
            framesWritten.addAndGet(wrote / 2)
            off += wrote
        }
    }
}
