package org.bindx.core

import android.os.Build
import android.os.SharedMemory
import android.system.ErrnoException
import android.system.OsConstants
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Audio input transport for a model that hears (Gemma 4 speech-in).
 * Each clip lives in its own `SharedMemory` region named `bindx_audio_clip`, sealed `PROT_READ` before
 * the parcel is sent. A request carries the regions as an ordered list
 * ([InferenceRequest.audioMemories]); index 0 is the first clip the user spoke. The model hears all of
 * them in one turn, in that order. Audio rides beside the text and the images; it replaces neither.
 *
 * Every region starts with a 20-byte `BXA1` header (magic, sample rate, channels, sample count, format),
 * big-endian like the frame header. The samples follow as 16 kHz mono float32, little-endian, in -1..1.
 * The daemon maps each region read-only into a direct [ByteBuffer] and does not copy it onto the heap.
 *
 * Limits, checked when the request is built and again on the daemon: at most [MAX_CLIPS] clips, each
 * at most [MAX_CLIP_SECONDS] seconds, and at most [MAX_TOTAL_BYTES] bytes across all regions. A clip
 * at another sample rate or channel count, an empty clip, a sample that is not finite, or a region with
 * a bad header is refused. Nothing is resampled, cut, or dropped silently.
 *
 * JVM unit tests have no ashmem (`SharedMemory.create` is a stub, `SDK_INT` is 0). Those runs keep a
 * direct buffer next to a marker [SharedMemory], with the same header.
 */
object AudioMemoryHelper {
    const val REGION_NAME = "bindx_audio_clip"
    const val SAMPLE_RATE = 16_000
    const val CHANNELS = 1
    const val FORMAT_FLOAT32_LE = 1
    const val HEADER_BYTES = 20

    /** Longest clip the audio encoder takes in one piece. Longer dictation is cut into clips by the client. */
    const val MAX_CLIP_SECONDS = 30
    const val MAX_CLIP_SAMPLES = SAMPLE_RATE * MAX_CLIP_SECONDS

    /** Most clips one request may carry: five minutes of speech. */
    const val MAX_CLIPS = 10

    /** Most bytes (headers included) all regions of one request may hold: [MAX_CLIPS] full clips. */
    const val MAX_TOTAL_BYTES: Long = MAX_CLIPS.toLong() * (HEADER_BYTES + MAX_CLIP_SAMPLES.toLong() * 4)

    private const val MAGIC = 0x42584131 // BXA1

    private val jvmBytes: MutableMap<SharedMemory, ByteBuffer> =
        Collections.synchronizedMap(IdentityHashMap())

    /** One clip to place in its own region. [samples] are float32 PCM in -1..1. */
    class AudioInput(
        val samples: FloatArray,
        val sampleRate: Int = SAMPLE_RATE,
        val channels: Int = CHANNELS,
    )

    fun regionSize(sampleCount: Int): Long = HEADER_BYTES + sampleCount.toLong() * 4

    /**
     * Copies each of [clips] into its own read-only shared region and returns a request that carries
     * them, in order, on [InferenceRequest.audioMemories]. Throws [IllegalArgumentException] for an
     * empty list, more than [MAX_CLIPS] clips, a clip that breaks a limit, or a request that already
     * carries audio. No region is left open when it throws.
     */
    fun attachAudio(request: InferenceRequest, clips: List<AudioInput>): InferenceRequest {
        require(request.audioMemories.isEmpty()) { "Request already carries ${request.audioMemories.size} audio clips" }
        requireInputsWithinBudget(clips)
        val regions = ArrayList<SharedMemory>(clips.size)
        try {
            for (clip in clips) regions += createRegion(clip)
        } catch (e: Exception) {
            regions.forEach { discard(it) }
            throw e
        }
        return request.copy(audioMemories = regions)
    }

    /**
     * Checks [clips] against every limit without allocating a region. Clients call it to fail before
     * any copy work. Throws [IllegalArgumentException] with the reason.
     */
    fun requireInputsWithinBudget(clips: List<AudioInput>) {
        require(clips.isNotEmpty()) { "At least one audio clip is required" }
        require(clips.size <= MAX_CLIPS) { "Too many audio clips: ${clips.size} > $MAX_CLIPS" }
        var total = 0L
        clips.forEachIndexed { index, clip ->
            requireClip(index, clip)
            total += regionSize(clip.samples.size)
            require(total <= MAX_TOTAL_BYTES) {
                "Audio clips exceed the $MAX_TOTAL_BYTES byte budget (needs at least $total)"
            }
        }
    }

    /**
     * Checks a received list of regions against [MAX_CLIPS] and [MAX_TOTAL_BYTES]. The daemon calls it
     * before it maps anything. Throws [IllegalArgumentException].
     */
    fun requireWithinBudget(memories: List<SharedMemory>) {
        require(memories.size <= MAX_CLIPS) { "Too many audio clips: ${memories.size} > $MAX_CLIPS" }
        var total = 0L
        for (memory in memories) total += sizeOf(memory)
        require(total <= MAX_TOTAL_BYTES) { "Audio clips use $total bytes, over the $MAX_TOTAL_BYTES byte budget" }
    }

    /** Closes every region in [memories], ignoring errors. */
    fun closeAll(memories: List<SharedMemory>) {
        for (memory in memories) discard(memory)
    }

    /**
     * Maps every region of [memories] read-only, in order. When any region fails to map, the ones
     * already mapped are released and the failure is thrown. Closing the result releases all of them.
     */
    fun mapAll(memories: List<SharedMemory>, closeOnRelease: Boolean = true): MappedClips {
        val mapped = ArrayList<MappedClip>(memories.size)
        try {
            for (memory in memories) mapped += map(memory, closeOnRelease)
        } catch (e: Exception) {
            mapped.forEach { it.close() }
            throw e
        }
        return MappedClips(mapped)
    }

    /**
     * Maps [memory] read-only. [MappedClip.samples] is a direct little-endian buffer of the float32 samples.
     * When [closeOnRelease] is true (default), closing the clip unmaps and closes the region.
     */
    fun map(memory: SharedMemory, closeOnRelease: Boolean = true): MappedClip {
        val jvm = jvmBytes[memory]
        if (jvm != null) {
            val view = jvm.asReadOnlyBuffer()
            view.position(0)
            view.limit(jvm.limit())
            return decode(view) { if (closeOnRelease) discard(memory) }
        }
        val mapped = try {
            memory.mapReadOnly()
        } catch (e: ErrnoException) {
            throw IllegalStateException("mapReadOnly failed: ${e.message}", e)
        } ?: throw IllegalStateException("mapReadOnly returned null")
        if (!mapped.isDirect) {
            SharedMemory.unmap(mapped)
            throw IllegalStateException("audio mapping is on the Java heap")
        }
        return decode(mapped) {
            SharedMemory.unmap(mapped)
            if (closeOnRelease) discard(memory)
        }
    }

    /**
     * [samples] as a complete 16 kHz mono 16-bit PCM WAV file, header included. For engines whose API
     * takes an audio file (LiteRT-LM `Content.AudioBytes`) and for the audit copy. Samples are clamped
     * to -1..1 before they are scaled.
     */
    fun toWavPcm16(samples: FloatArray): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        out.put(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
        out.putInt(36 + dataBytes)
        out.put(byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte()))
        out.put(byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()))
        out.putInt(16)
        out.putShort(1) // PCM
        out.putShort(CHANNELS.toShort())
        out.putInt(SAMPLE_RATE)
        out.putInt(SAMPLE_RATE * CHANNELS * 2)
        out.putShort((CHANNELS * 2).toShort())
        out.putShort(16)
        out.put(byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))
        out.putInt(dataBytes)
        for (sample in samples) {
            out.putShort((sample.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        }
        return out.array()
    }

    private fun requireClip(index: Int, clip: AudioInput) {
        val n = index + 1
        require(clip.sampleRate == SAMPLE_RATE) { "Audio clip $n is ${clip.sampleRate} Hz; only $SAMPLE_RATE Hz is accepted" }
        require(clip.channels == CHANNELS) { "Audio clip $n has ${clip.channels} channels; only mono is accepted" }
        require(clip.samples.isNotEmpty()) { "Audio clip $n is empty" }
        require(clip.samples.size <= MAX_CLIP_SAMPLES) {
            "Audio clip $n is ${clip.samples.size} samples, over the ${MAX_CLIP_SECONDS}s limit ($MAX_CLIP_SAMPLES)"
        }
        for (sample in clip.samples) {
            require(sample.isFinite()) { "Audio clip $n holds a sample that is not a finite number" }
        }
    }

    private fun createRegion(clip: AudioInput): SharedMemory {
        val memory = openRegion(regionSize(clip.samples.size).toInt())
        try {
            writeRegion(memory, clip.samples)
        } catch (e: Exception) {
            discard(memory)
            throw e
        }
        return memory
    }

    private fun sizeOf(memory: SharedMemory): Long =
        jvmBytes[memory]?.limit()?.toLong() ?: memory.size.toLong()

    private fun openRegion(size: Int): SharedMemory {
        if (Build.VERSION.SDK_INT >= 27) {
            try {
                return SharedMemory.create(REGION_NAME, size)
            } catch (e: ErrnoException) {
                throw IllegalStateException("SharedMemory.create failed: ${e.message}", e)
            } catch (e: RuntimeException) {
                if (e.message?.contains("Stub!") != true) throw e
            }
        } else if (Build.VERSION.SDK_INT != 0) {
            throw IllegalStateException("SharedMemory audio requires Android 8.1 (API 27)")
        }
        val ctor = SharedMemory::class.java.getDeclaredConstructor()
        ctor.isAccessible = true
        val marker = ctor.newInstance()
        jvmBytes[marker] = ByteBuffer.allocateDirect(size)
        return marker
    }

    private fun writeRegion(memory: SharedMemory, samples: FloatArray) {
        val jvm = jvmBytes[memory]
        if (jvm != null) {
            encode(jvm, samples)
            return
        }
        val mapped = try {
            memory.mapReadWrite()
        } catch (e: ErrnoException) {
            throw IllegalStateException("mapReadWrite failed: ${e.message}", e)
        } ?: throw IllegalStateException("mapReadWrite returned null")
        try {
            encode(mapped, samples)
        } finally {
            SharedMemory.unmap(mapped)
        }
        if (!memory.setProtect(OsConstants.PROT_READ)) {
            throw IllegalStateException("Could not set PROT_READ on audio clip")
        }
    }

    private fun encode(dest: ByteBuffer, samples: FloatArray) {
        dest.clear()
        dest.order(ByteOrder.BIG_ENDIAN)
        dest.putInt(MAGIC)
        dest.putInt(SAMPLE_RATE)
        dest.putInt(CHANNELS)
        dest.putInt(samples.size)
        dest.putInt(FORMAT_FLOAT32_LE)
        dest.order(ByteOrder.LITTLE_ENDIAN)
        dest.asFloatBuffer().put(samples)
        dest.position(HEADER_BYTES + samples.size * 4)
        dest.flip()
    }

    private fun decode(buf: ByteBuffer, release: () -> Unit): MappedClip {
        try {
            buf.order(ByteOrder.BIG_ENDIAN)
            if (buf.remaining() < HEADER_BYTES) throw IllegalStateException("Truncated audio header")
            if (buf.int != MAGIC) throw IllegalStateException("Bad audio magic")
            val sampleRate = buf.int
            val channels = buf.int
            val sampleCount = buf.int
            val format = buf.int
            if (sampleRate != SAMPLE_RATE) throw IllegalStateException("Unsupported audio sample rate $sampleRate")
            if (channels != CHANNELS) throw IllegalStateException("Unsupported audio channel count $channels")
            if (format != FORMAT_FLOAT32_LE) throw IllegalStateException("Unsupported audio format $format")
            if (sampleCount <= 0 || sampleCount > MAX_CLIP_SAMPLES) {
                throw IllegalStateException("Audio sample count $sampleCount is outside 1..$MAX_CLIP_SAMPLES")
            }
            val dataBytes = sampleCount * 4
            if (buf.remaining() < dataBytes) {
                throw IllegalStateException("Truncated audio clip: ${buf.remaining()} < $dataBytes")
            }
            val samples = buf.slice()
            samples.limit(dataBytes)
            samples.order(ByteOrder.LITTLE_ENDIAN)
            if (!samples.isDirect || samples.hasArray()) {
                throw IllegalStateException("audio samples are on the Java heap")
            }
            return MappedClip(sampleCount, samples, release)
        } catch (e: Exception) {
            try {
                release()
            } catch (_: Exception) {
            }
            throw e
        }
    }

    private fun discard(memory: SharedMemory) {
        jvmBytes.remove(memory)
        try {
            memory.close()
        } catch (_: Exception) {
        }
    }

    /** The mapped clips of one request, in the order they were attached. */
    class MappedClips(val clips: List<MappedClip>) : Closeable {
        val size: Int get() = clips.size
        operator fun get(index: Int): MappedClip = clips[index]

        override fun close() {
            clips.forEach { it.close() }
        }
    }

    /** One mapped clip. [samples] is a direct little-endian float32 buffer of [sampleCount] samples. */
    class MappedClip(
        val sampleCount: Int,
        val samples: ByteBuffer,
        private val release: () -> Unit,
    ) : Closeable {
        private val closed = AtomicBoolean(false)

        val durationMs: Long get() = sampleCount * 1000L / SAMPLE_RATE

        /** Copies the samples onto the heap. Only for engines whose API takes bytes. */
        fun toFloatArray(): FloatArray {
            val out = FloatArray(sampleCount)
            samples.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
            return out
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                try {
                    release()
                } catch (_: Exception) {
                }
            }
        }
    }
}