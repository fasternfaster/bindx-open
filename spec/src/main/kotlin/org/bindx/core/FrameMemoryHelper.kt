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
 * Pixels live in `SharedMemory` named `bindx_frame`, sealed `PROT_READ` before the parcel is sent.
 * The daemon maps that region read-only into a direct [ByteBuffer]. It does not copy the pixels
 * onto the Java heap. A text request with a resident projector reads that buffer in native code
 * (`ENG-12.3`).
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

    private const val MAGIC = 0x42584631 // BXF1

    private val jvmBytes: MutableMap<SharedMemory, ByteBuffer> =
        Collections.synchronizedMap(IdentityHashMap())

    fun regionSize(width: Int, height: Int): Int {
        validateDimensions(width, height)
        return HEADER_BYTES + width * height * 4
    }

    fun compressedRegionSize(bytesLength: Int): Int {
        return HEADER_BYTES + bytesLength
    }

    /**
     * Copies [rgba] (remaining bytes, RGBA_8888) into a read-only shared region and returns
     * a request that carries it. The text prompt stays in the parcel.
     */
    fun attach(request: InferenceRequest, rgba: ByteBuffer, width: Int, height: Int): InferenceRequest {
        validateDimensions(width, height)
        val pixelBytes = width * height * 4
        if (rgba.remaining() != pixelBytes) {
            throw IllegalArgumentException("RGBA byte count ${rgba.remaining()} != $pixelBytes")
        }
        val memory = openRegion(regionSize(width, height))
        try {
            writeRegion(memory, rgba, width, height, FORMAT_RGBA_8888)
        } catch (e: Exception) {
            discard(memory)
            throw e
        }
        return request.copy(frameMemory = memory)
    }

    /**
     * Copies compressed image bytes (e.g. JPEG) into a read-only shared region and returns
     * a request carrying the frame.
     */
    fun attachCompressed(
        request: InferenceRequest,
        compressedBytes: ByteBuffer,
        width: Int,
        height: Int,
        format: Int = FORMAT_JPEG,
    ): InferenceRequest {
        validateDimensions(width, height)
        val dataSize = compressedBytes.remaining()
        if (dataSize <= 0) {
            throw IllegalArgumentException("Compressed byte count must be positive")
        }
        val memory = openRegion(compressedRegionSize(dataSize))
        try {
            writeRegion(memory, compressedBytes, width, height, format)
        } catch (e: Exception) {
            discard(memory)
            throw e
        }
        return request.copy(frameMemory = memory)
    }

    fun attachCompressed(
        request: InferenceRequest,
        compressedBytes: ByteArray,
        width: Int,
        height: Int,
        format: Int = FORMAT_JPEG,
    ): InferenceRequest = attachCompressed(request, ByteBuffer.wrap(compressedBytes), width, height, format)

    /** As [attach], but carries the inpaint mask on [InferenceRequest.maskMemory]. White = repaint. */
    fun attachMask(request: InferenceRequest, rgba: ByteBuffer, width: Int, height: Int): InferenceRequest {
        val frame = attach(request.copy(frameMemory = null), rgba, width, height).frameMemory
        return request.copy(maskMemory = frame)
    }

    /** As [attachCompressed], but carries the inpaint mask on [InferenceRequest.maskMemory]. */
    fun attachMaskCompressed(
        request: InferenceRequest,
        compressedBytes: ByteArray,
        width: Int,
        height: Int,
        format: Int = FORMAT_PNG,
    ): InferenceRequest {
        val frame = attachCompressed(request.copy(frameMemory = null), compressedBytes, width, height, format).frameMemory
        return request.copy(maskMemory = frame)
    }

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
        if (width > MAX_WIDTH || height > MAX_HEIGHT) {
            throw IllegalArgumentException("Frame exceeds 4K (${width}x$height)")
        }
    }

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
