package org.bindx.client.vad

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Silero VAD v5 (16 kHz) via ONNX Runtime — client-side speech probability for
 * silence gating ([SPOKE-06.1] / [IPC-04.2]) and barge-in ([SPOKE-04.3]).
 *
 * Bundled model: assets/org/bindx/client/vad/silero_vad.onnx
 * Frame: 512 samples @ 16 kHz (~32 ms), with Silero v5's 64-sample context prefix.
 * Call [acceptWaveform] with mono PCM float [-1, 1].
 */
class SileroVad private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) : AutoCloseable {

    @Volatile private var closed = false
    private var state: Array<FloatArray> = newState()
    /** Silero v5 rolls a 64-sample context into each ONNX window (see OnnxWrapper). */
    private var context: FloatArray = FloatArray(CONTEXT_SAMPLES)

    /** Last speech probability in [0, 1]. */
    @Volatile var lastProbability: Float = 0f
        private set

    /**
     * Feed exactly [FRAME_SAMPLES] floats (or a multiple; processes frame-by-frame).
     * Returns the latest frame's speech probability.
     */
    @Synchronized
    fun acceptWaveform(samples: FloatArray): Float {
        check(!closed) { "SileroVad closed" }
        if (samples.isEmpty()) return lastProbability
        var i = 0
        var prob = lastProbability
        while (i + FRAME_SAMPLES <= samples.size) {
            prob = runFrame(samples, i, FRAME_SAMPLES)
            i += FRAME_SAMPLES
        }
        // Partial tail: zero-pad to one frame so short bursts still score.
        val rem = samples.size - i
        if (rem > 0) {
            val pad = FloatArray(FRAME_SAMPLES)
            System.arraycopy(samples, i, pad, 0, rem)
            prob = runFrame(pad, 0, FRAME_SAMPLES)
        }
        lastProbability = prob
        return prob
    }

    /** Convenience for 16-bit mono PCM. */
    fun acceptPcm16(pcm: ShortArray, offset: Int = 0, length: Int = pcm.size - offset): Float {
        val f = FloatArray(length)
        for (i in 0 until length) {
            f[i] = pcm[offset + i] / 32768f
        }
        return acceptWaveform(f)
    }

    fun isSpeech(threshold: Float = DEFAULT_THRESHOLD): Boolean =
        lastProbability >= threshold

    @Synchronized
    fun reset() {
        state = newState()
        context = FloatArray(CONTEXT_SAMPLES)
        lastProbability = 0f
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try { session.close() } catch (_: Exception) {}
    }

    private fun runFrame(samples: FloatArray, offset: Int, length: Int): Float {
        // Silero v5 ONNX expects [context(64) + frame(512)] = 576 samples at 16 kHz.
        val window = FloatArray(CONTEXT_SAMPLES + length)
        System.arraycopy(context, 0, window, 0, CONTEXT_SAMPLES)
        System.arraycopy(samples, offset, window, CONTEXT_SAMPLES, length)
        System.arraycopy(window, window.size - CONTEXT_SAMPLES, context, 0, CONTEXT_SAMPLES)

        val inputBuf = FloatBuffer.allocate(window.size)
        inputBuf.put(window)
        inputBuf.rewind()

        val stateBuf = FloatBuffer.allocate(2 * 128)
        for (r in 0 until 2) {
            for (c in 0 until 128) stateBuf.put(state[r][c])
        }
        stateBuf.rewind()

        val srBuf = LongBuffer.allocate(1)
        srBuf.put(SAMPLE_RATE.toLong())
        srBuf.rewind()

        OnnxTensor.createTensor(env, inputBuf, longArrayOf(1, window.size.toLong())).use { inputTensor ->
            OnnxTensor.createTensor(env, stateBuf, longArrayOf(2, 1, 128)).use { stateTensor ->
                OnnxTensor.createTensor(env, srBuf, longArrayOf()).use { srTensor ->
                    val inputs = mapOf(
                        "input" to inputTensor,
                        "state" to stateTensor,
                        "sr" to srTensor,
                    )
                    session.run(inputs).use { result ->
                        val out = result.get(0).value
                        val prob = when (out) {
                            is Array<*> -> {
                                val row = out[0]
                                when (row) {
                                    is FloatArray -> row[0]
                                    is Array<*> -> (row[0] as Float)
                                    else -> 0f
                                }
                            }
                            is FloatArray -> out[0]
                            else -> 0f
                        }
                        @Suppress("UNCHECKED_CAST")
                        val stateN = result.get(1).value as Array<Array<FloatArray>>
                        // shape [2, 1, 128]
                        for (r in 0 until 2) {
                            for (c in 0 until 128) {
                                state[r][c] = stateN[r][0][c]
                            }
                        }
                        return prob
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "SileroVad"
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 512
        /** Rolling context prefix required by Silero v5 ONNX (16 kHz). */
        const val CONTEXT_SAMPLES = 64
        const val DEFAULT_THRESHOLD = 0.5f
        private const val ASSET_PATH = "org/bindx/client/vad/silero_vad.onnx"

        fun create(context: Context): SileroVad {
            val env = OrtEnvironment.getEnvironment()
            val bytes = context.assets.open(ASSET_PATH).use { it.readBytes() }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val session = env.createSession(bytes, opts)
            Log.i(TAG, "Loaded Silero VAD from assets ($ASSET_PATH), ${bytes.size} bytes")
            return SileroVad(env, session)
        }

        private fun newState(): Array<FloatArray> = Array(2) { FloatArray(128) }
    }
}

/**
 * Stateful gate: maps frame probabilities to "forward this audio" and barge-in triggers.
 */
class SileroVadGate(
    private val vad: SileroVad,
    private val speechThreshold: Float = SileroVad.DEFAULT_THRESHOLD,
    private val bargeSustainMs: Long = 250L,
    private val ttsOnsetIgnoreMs: Long = 200L,
    private val endHangoverMs: Long = 300L,
) {
    data class Stats(
        var chunksSeen: Long = 0,
        var chunksForwarded: Long = 0,
        var firstForwardLatencyMs: Long = -1,
        var bargeTriggered: Boolean = false,
        var bargeLatencyMs: Long = -1,
        /** Continuous speech ms while TTS plays (nomination before trip). */
        var speechRunMs: Long = 0,
    )

    val stats = Stats()
    private var speechRunMs = 0L
    private var hangoverMs = 0L
    private var gateOpen = false
    private var feedStartMs = 0L
    private var ttsPlayingSinceMs: Long? = null
    private var bargeArmStartMs: Long? = null

    fun markTtsPlaying(playing: Boolean) {
        if (playing) {
            if (ttsPlayingSinceMs == null) ttsPlayingSinceMs = System.currentTimeMillis()
            bargeArmStartMs = null
            speechRunMs = 0
        } else {
            ttsPlayingSinceMs = null
            bargeArmStartMs = null
            speechRunMs = 0
        }
    }

    fun reset() {
        vad.reset()
        speechRunMs = 0
        hangoverMs = 0
        gateOpen = false
        feedStartMs = 0
        ttsPlayingSinceMs = null
        bargeArmStartMs = null
        stats.chunksSeen = 0
        stats.chunksForwarded = 0
        stats.firstForwardLatencyMs = -1
        stats.bargeTriggered = false
        stats.bargeLatencyMs = -1
        stats.speechRunMs = 0
    }

    /**
     * @return true if this PCM chunk should be forwarded over Binder (speech or hangover).
     * Also updates [stats.bargeTriggered] when TTS is playing and sustain is met.
     */
    fun acceptPcm16(pcm: ShortArray): Boolean {
        if (feedStartMs == 0L) feedStartMs = System.currentTimeMillis()
        stats.chunksSeen++
        val frameMs = (pcm.size * 1000L) / SileroVad.SAMPLE_RATE
        vad.acceptPcm16(pcm)
        val speech = vad.isSpeech(speechThreshold)

        val ttsSince = ttsPlayingSinceMs
        if (ttsSince != null) {
            val sinceTts = System.currentTimeMillis() - ttsSince
            if (sinceTts >= ttsOnsetIgnoreMs) {
                if (speech) {
                    if (bargeArmStartMs == null) bargeArmStartMs = System.currentTimeMillis()
                    speechRunMs += frameMs
                    stats.speechRunMs = speechRunMs
                    if (!stats.bargeTriggered && speechRunMs >= bargeSustainMs) {
                        stats.bargeTriggered = true
                        stats.bargeLatencyMs = System.currentTimeMillis() - (bargeArmStartMs ?: ttsSince)
                    }
                } else {
                    speechRunMs = 0
                    stats.speechRunMs = 0
                    bargeArmStartMs = null
                }
            }
        }

        if (speech) {
            gateOpen = true
            hangoverMs = endHangoverMs
        } else if (hangoverMs > 0) {
            hangoverMs -= frameMs
            if (hangoverMs <= 0) gateOpen = false
        } else {
            gateOpen = false
        }

        if (gateOpen) {
            stats.chunksForwarded++
            if (stats.firstForwardLatencyMs < 0) {
                stats.firstForwardLatencyMs = System.currentTimeMillis() - feedStartMs
            }
        }
        return gateOpen
    }
}
