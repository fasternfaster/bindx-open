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
 * Lane 3 frame transport (`IPC-03`).
 * Each image lives in its own `SharedMemory` region named `bindx_frame`, sealed `PROT_READ` before
 * the parcel is sent. A request carries the regions as an ordered list
 * ([InferenceRequest.frameMemories]); index 0 is the first image the user attached. Every region
 * starts with the same 20-byte `BXF1` header (magic, width, height, stride, format).
 * The daemon maps each region read-only into a direct [ByteBuffer]. It does not copy the pixels
 * onto the Java heap. A text request with a resident projector reads those buffers in native code
 * (`VIS-01.4`).
 *
 * Limits, checked when the request is built and again on the daemon: at most [MAX_FRAMES] regions
 * and at most [MAX_TOTAL_BYTES] bytes across all regions. A request with a bad count, a region over
 * the budget, or a region with a bad header is refused. Nothing is dropped or downscaled silently.
 *
 * JVM unit tests have no ashmem (`SharedMemory.create` is a stub, `SDK_INT` is 0). Those runs
 * keep a direct buffer next to a marker [SharedMemory], with the same header.
 */
object FrameMemoryHelper {
    const val REGION_NAME = "bindx_frame"
    const val FORMAT_RGBA_8888 = 1
    const val FORMAT_JPEG = 2
    /** PNG bytes. Decoders must keep the stored values: gAMA/cHRM/iCCP are not applied. */
    const val FORMAT_PNG = 3
    const val HEADER_BYTES = 20
    const val MAX_WIDTH = 3840
    const val MAX_HEIGHT = 2160
    const val MAX_EDGE = 16384
    const val MAX_PIXELS: Long = 16_777_216L

    /** Most images one request may carry. */
    const val MAX_FRAMES = 10

    /** Most bytes (headers included) all regions of one request may hold: 42 MiB. */
    const val MAX_TOTAL_BYTES: Long = 42L * 1024 * 1024

    /** Default sampling rate of a video clip on [InferenceRequest.framesAreVideo]: 2 frames per second. */
    const val VIDEO_FPS = 2

    /** Default frame budget for standard turns (16 seconds at [VIDEO_FPS]). */
    const val MAX_VIDEO_FRAMES = 32
    const val DEFAULT_MAX_VIDEO_FRAMES = 32

    /** Protocol-level upper limit across any resident vision model. */
    const val PROTOCOL_MAX_VIDEO_FRAMES = 768

    private const val MAGIC = 0x42584631 // BXF1

    private val jvmBytes: MutableMap<SharedMemory, ByteBuffer> =
        Collections.synchronizedMap(IdentityHashMap())

    /** One image to place in its own region. [bytes] holds RGBA_8888 pixels or compressed JPEG/PNG data. */
    class FrameInput(
        val bytes: ByteBuffer,
        val width: Int,
        val height: Int,
        val format: Int = FORMAT_RGBA_8888,
    ) {
        constructor(bytes: ByteArray, width: Int, height: Int, format: Int) :
            this(ByteBuffer.wrap(bytes), width, height, format)
    }

    fun regionSize(width: Int, height: Int): Int {
        validateDimensions(width, height)
        return HEADER_BYTES + width * height * 4
    }

    fun compressedRegionSize(bytesLength: Int): Int {
        return HEADER_BYTES + bytesLength
    }

    /**
     * Copies each of [frames] into its own read-only shared region and returns a request that
     * carries them, in order, on [InferenceRequest.frameMemories]. The text prompt stays in the
     * parcel. Throws [IllegalArgumentException] for an empty list, more than [MAX_FRAMES] images,
     * a bad size or format, more than [MAX_TOTAL_BYTES] in total, or a request that already
     * carries frames. No region is left open when it throws.
     */
    fun attachFrames(request: InferenceRequest, frames: List<FrameInput>): InferenceRequest {
        require(request.frameMemories.isEmpty()) { "Request already carries ${request.frameMemories.size} frames" }
        requireInputsWithinBudget(frames)
        val regions = ArrayList<SharedMemory>(frames.size)
        try {
            for (frame in frames) regions += createRegion(frame)
        } catch (e: Exception) {
            regions.forEach { discard(it) }
            throw e
        }
        return request.copy(frameMemories = regions)
    }

    /**
     * As [attachFrames], for one video clip: [frames] are sampled at [VIDEO_FPS] in playback order and
     * the request is marked [InferenceRequest.framesAreVideo]. At most [MAX_VIDEO_FRAMES] frames; compress
     * them (JPEG) so the clip fits [MAX_TOTAL_BYTES].
     */
    fun attachVideoFrames(request: InferenceRequest, frames: List<FrameInput>, maxVideoFrames: Int = MAX_VIDEO_FRAMES): InferenceRequest {
        require(request.frameMemories.isEmpty()) { "Request already carries ${request.frameMemories.size} frames" }
        requireInputsWithinBudget(frames, video = true, maxVideoFrames = maxVideoFrames)
        val regions = ArrayList<SharedMemory>(frames.size)
        try {
            for (frame in frames) regions += createRegion(frame)
        } catch (e: Exception) {
            regions.forEach { discard(it) }
            throw e
        }
        return request.copy(frameMemories = regions, framesAreVideo = true)
    }

    /** Most regions a request may carry: [maxVideoFrames] for a video clip, else [MAX_FRAMES]. */
    fun maxFrames(video: Boolean, maxVideoFrames: Int = MAX_VIDEO_FRAMES): Int = if (video) maxVideoFrames else MAX_FRAMES

    /**
     * Checks [frames] against [MAX_FRAMES] and [MAX_TOTAL_BYTES] and checks each one's size and
     * format, without allocating a region. Clients call it to fail before any decode or copy work.
     * Throws [IllegalArgumentException] with the reason.
     */
    fun requireInputsWithinBudget(frames: List<FrameInput>, video: Boolean = false, maxVideoFrames: Int = MAX_VIDEO_FRAMES) {
        require(frames.isNotEmpty()) { "At least one frame is required" }
        val max = maxFrames(video, maxVideoFrames)
        require(frames.size <= max) { "Too many frames: ${frames.size} > $max" }
        var total = 0L
        for (frame in frames) {
            total += regionBytes(frame)
            require(total <= MAX_TOTAL_BYTES) {
                "Frames exceed the $MAX_TOTAL_BYTES byte budget (needs at least $total)"
            }
        }
    }

    /**
     * Checks a received list of regions against [MAX_FRAMES] and [MAX_TOTAL_BYTES]. The daemon
     * calls it before it maps anything. Throws [IllegalArgumentException].
     */
    fun requireWithinBudget(memories: List<SharedMemory>, video: Boolean = false, maxVideoFrames: Int = MAX_VIDEO_FRAMES) {
        val max = maxFrames(video, maxVideoFrames)
        require(memories.size <= max) { "Too many frames: ${memories.size} > $max" }
        var total = 0L
        for (memory in memories) total += sizeOf(memory)
        require(total <= MAX_TOTAL_BYTES) { "Frames use $total bytes, over the $MAX_TOTAL_BYTES byte budget" }
    }

    /** Closes every region in [memories], ignoring errors. */
    fun closeAll(memories: List<SharedMemory>) {
        for (memory in memories) discard(memory)
    }

    /**
     * Carries the inpaint mask (RGBA_8888, white = repaint) on [InferenceRequest.maskMemory].
     * The mask is always one region.
     */
    fun attachMask(request: InferenceRequest, rgba: ByteBuffer, width: Int, height: Int): InferenceRequest =
        request.copy(maskMemory = createRegion(FrameInput(rgba, width, height, FORMAT_RGBA_8888)))

    /** As [attachMask], with the mask as compressed bytes (PNG by default). */
    fun attachMaskCompressed(
        request: InferenceRequest,
        compressedBytes: ByteArray,
        width: Int,
        height: Int,
        format: Int = FORMAT_PNG,
    ): InferenceRequest =
        request.copy(maskMemory = createRegion(FrameInput(compressedBytes, width, height, format)))

    /**
     * Uncrop mask, RGBA_8888: white (repaint) in a border of [left]/[top]/[right]/[bottom] pixels,
     * black (keep) inside. The client places its image inside the same border of the source frame.
     */
    fun borderMask(width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int): ByteBuffer {
        validateDimensions(width, height)
        require(left >= 0 && top >= 0 && right >= 0 && bottom >= 0) { "border must be >= 0" }
        require(left + right < width && top + bottom < height) { "border leaves no image" }
        val out = ByteBuffer.allocateDirect(width * height * 4)
        for (y in 0 until height) for (x in 0 until width) {
            val v: Byte = if (x < left || x >= width - right || y < top || y >= height - bottom) -1 else 0
            out.put(v).put(v).put(v).put(-1)
        }
        out.flip()
        return out
    }

    /**
     * Maps every region of [memories] read-only, in order. When any region fails to map, the ones
     * already mapped are released and the failure is thrown. Closing the result releases all of them.
     */
    fun mapAll(memories: List<SharedMemory>, closeOnRelease: Boolean = true): MappedFrames {
        val mapped = ArrayList<MappedFrame>(memories.size)
        try {
            for (memory in memories) mapped += map(memory, closeOnRelease)
        } catch (e: Exception) {
            mapped.forEach { it.close() }
            throw e
        }
        return MappedFrames(mapped)
    }

    /**
     * Maps [memory] read-only. [MappedFrame.pixels] is a direct buffer of the RGBA bytes.
     * When [closeOnRelease] is true (default), closing the frame unmaps and closes the region.
     * When false, closing the frame only unmaps the buffer and preserves [memory] for subsequent use.
     */
    fun map(memory: SharedMemory, closeOnRelease: Boolean = true): MappedFrame {
        val jvm = jvmBytes[memory]
        if (jvm != null) {
            val view = jvm.asReadOnlyBuffer()
            view.order(ByteOrder.BIG_ENDIAN)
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
            throw IllegalStateException("frame mapping is on the Java heap")
        }
        mapped.order(ByteOrder.BIG_ENDIAN)
        return decode(mapped) {
            SharedMemory.unmap(mapped)
            if (closeOnRelease) discard(memory)
        }
    }

    private fun validateDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0) {
            throw IllegalArgumentException("Frame size must be positive")
        }
        if (width > MAX_EDGE || height > MAX_EDGE) {
            throw IllegalArgumentException("Frame edge exceeds $MAX_EDGE (${width}x$height)")
        }
        if (width.toLong() * height.toLong() > MAX_PIXELS) {
            throw IllegalArgumentException("Frame exceeds $MAX_PIXELS pixels (${width}x$height)")
        }
    }

    private fun regionBytes(frame: FrameInput): Long {
        validateDimensions(frame.width, frame.height)
        return when (frame.format) {
            FORMAT_RGBA_8888 -> {
                val pixelBytes = frame.width.toLong() * frame.height * 4
                require(frame.bytes.remaining().toLong() == pixelBytes) {
                    "RGBA byte count ${frame.bytes.remaining()} != $pixelBytes"
                }
                HEADER_BYTES + pixelBytes
            }
            FORMAT_JPEG, FORMAT_PNG -> {
                require(frame.bytes.remaining() > 0) { "Compressed byte count must be positive" }
                HEADER_BYTES + frame.bytes.remaining().toLong()
            }
            else -> throw IllegalArgumentException("Unsupported frame format ${frame.format}")
        }
    }

    private fun createRegion(frame: FrameInput): SharedMemory {
        val size = regionBytes(frame)
        val memory = openRegion(size.toInt())
        try {
            writeRegion(memory, frame.bytes, frame.width, frame.height, frame.format)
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
            throw IllegalStateException("SharedMemory frames require Android 8.1 (API 27)")
        }
        val ctor = SharedMemory::class.java.getDeclaredConstructor()
        ctor.isAccessible = true
        val marker = ctor.newInstance()
        jvmBytes[marker] = ByteBuffer.allocateDirect(size).order(ByteOrder.BIG_ENDIAN)
        return marker
    }

    private fun writeRegion(
        memory: SharedMemory,
        payload: ByteBuffer,
        width: Int,
        height: Int,
        format: Int = FORMAT_RGBA_8888,
    ) {
        val jvm = jvmBytes[memory]
        if (jvm != null) {
            encode(jvm, payload, width, height, format)
            return
        }
        val mapped = try {
            memory.mapReadWrite()
        } catch (e: ErrnoException) {
            throw IllegalStateException("mapReadWrite failed: ${e.message}", e)
        } ?: throw IllegalStateException("mapReadWrite returned null")
        try {
            encode(mapped, payload, width, height, format)
        } finally {
            SharedMemory.unmap(mapped)
        }
        if (!memory.setProtect(OsConstants.PROT_READ)) {
            throw IllegalStateException("Could not set PROT_READ on frame")
        }
    }

    private fun encode(
        dest: ByteBuffer,
        payload: ByteBuffer,
        width: Int,
        height: Int,
        format: Int = FORMAT_RGBA_8888,
    ) {
        dest.clear()
        dest.order(ByteOrder.BIG_ENDIAN)
        dest.putInt(MAGIC)
        dest.putInt(width)
        dest.putInt(height)
        val stride = if (format == FORMAT_RGBA_8888) width * 4 else payload.remaining()
        dest.putInt(stride)
        dest.putInt(format)
        val src = payload.duplicate()
        dest.put(src)
        dest.flip()
    }

    private fun decode(buf: ByteBuffer, release: () -> Unit): MappedFrame {
        try {
            val magic = buf.int
            if (magic != MAGIC) throw IllegalStateException("Bad frame magic")
            val width = buf.int
            val height = buf.int
            val stride = buf.int
            val format = buf.int
            validateDimensions(width, height)
            val dataBytes = if (format == FORMAT_RGBA_8888) {
                val pixelBytes = width * height * 4
                if (stride != pixelBytes / height) {
                    throw IllegalStateException("Unexpected stride $stride")
                }
                pixelBytes
            } else if (format == FORMAT_JPEG || format == FORMAT_PNG) {
                stride
            } else {
                throw IllegalStateException("Unsupported frame format $format")
            }
            if (buf.remaining() < dataBytes) {
                throw IllegalStateException("Truncated frame: ${buf.remaining()} < $dataBytes")
            }
            val pixels = buf.slice()
            pixels.limit(dataBytes)
            if (!pixels.isDirect || pixels.hasArray()) {
                throw IllegalStateException("frame pixels are on the Java heap")
            }
            return MappedFrame(width, height, pixels, format, release)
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

    /** The mapped images of one request, in the order they were attached. */
    class MappedFrames(val frames: List<MappedFrame>) : Closeable {
        val size: Int get() = frames.size
        operator fun get(index: Int): MappedFrame = frames[index]

        override fun close() {
            frames.forEach { it.close() }
        }
    }

    class MappedFrame(
        val width: Int,
        val height: Int,
        val pixels: ByteBuffer,
        val format: Int = FORMAT_RGBA_8888,
        private val release: () -> Unit
    ) : Closeable {
        constructor(
            width: Int,
            height: Int,
            pixels: ByteBuffer,
            release: () -> Unit
        ) : this(width, height, pixels, FORMAT_RGBA_8888, release)

        private val closed = AtomicBoolean(false)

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
