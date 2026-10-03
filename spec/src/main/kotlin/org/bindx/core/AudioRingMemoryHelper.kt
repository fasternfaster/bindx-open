package org.bindx.core

import android.os.Build
import android.os.SharedMemory
import android.system.ErrnoException
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Lane 4 audio transport (`IPC-04.1`).
 * Circular 16 kHz 16-bit mono linear PCM audio ring buffer in `SharedMemory`.
 * Default size is 65536 bytes (~64 KB), providing ~2.048 seconds of audio buffering.
 *
 * JVM unit tests have no ashmem (`SharedMemory.create` is a stub, `SDK_INT` is 0). Those runs
 * keep a direct buffer next to a marker [SharedMemory].
 */
object AudioRingMemoryHelper {
    const val REGION_NAME = "bindx_audio_ring"
    const val BUFFER_SIZE = 65536 // 64 KB (~2.048s of 16 kHz 16-bit mono PCM)

    private val jvmBytes: MutableMap<SharedMemory, ByteBuffer> =
        Collections.synchronizedMap(IdentityHashMap())

    fun createRegion(size: Int = BUFFER_SIZE): SharedMemory {
        if (Build.VERSION.SDK_INT >= 27) {
            try {
                return SharedMemory.create(REGION_NAME, size)
            } catch (e: ErrnoException) {
                throw IllegalStateException("SharedMemory.create failed: ${e.message}", e)
            } catch (e: RuntimeException) {
                if (e.message?.contains("Stub!") != true) throw e
            }
        } else if (Build.VERSION.SDK_INT != 0) {
            throw IllegalStateException("SharedMemory audio ring requires Android 8.1 (API 27)")
        }
        val ctor = SharedMemory::class.java.getDeclaredConstructor()
        ctor.isAccessible = true
        val marker = ctor.newInstance()
        jvmBytes[marker] = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
        return marker
    }

    fun mapReadWrite(memory: SharedMemory): MappedBuffer {
        val jvm = jvmBytes[memory]
        if (jvm != null) {
            val duplicate = jvm.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            return MappedBuffer(duplicate) { /* no-op for direct buffer in JVM */ }
        }
        val mapped = try {
            memory.mapReadWrite()
        } catch (e: ErrnoException) {
            throw IllegalStateException("mapReadWrite failed: ${e.message}", e)
        } ?: throw IllegalStateException("mapReadWrite returned null")
        mapped.order(ByteOrder.LITTLE_ENDIAN)
        return MappedBuffer(mapped) {
            SharedMemory.unmap(mapped)
        }
    }

    fun mapReadOnly(memory: SharedMemory): MappedBuffer {
        val jvm = jvmBytes[memory]
        if (jvm != null) {
            val duplicate = jvm.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN)
            return MappedBuffer(duplicate) { /* no-op for direct buffer in JVM */ }
        }
        val mapped = try {
            memory.mapReadOnly()
        } catch (e: ErrnoException) {
            throw IllegalStateException("mapReadOnly failed: ${e.message}", e)
        } ?: throw IllegalStateException("mapReadOnly returned null")
        mapped.order(ByteOrder.LITTLE_ENDIAN)
        return MappedBuffer(mapped) {
            SharedMemory.unmap(mapped)
        }
    }

    fun discard(memory: SharedMemory) {
        jvmBytes.remove(memory)
        try {
            memory.close()
        } catch (_: Exception) {
        }
    }

    /**
     * Writes [pcmData] of [length] bytes circularly into [buffer] starting at [writeOffset].
     * Returns the updated monotonic write offset: writeOffset + length.
     */
    fun writeCircular(
        buffer: ByteBuffer,
        pcmData: ByteArray,
        offset: Int = 0,
        length: Int = pcmData.size,
        writeOffset: Long,
        bufferCapacity: Int = BUFFER_SIZE,
    ): Long {
        if (length <= 0) return writeOffset
        val startPos = (writeOffset % bufferCapacity).toInt()
        val firstPart = Math.min(length, bufferCapacity - startPos)
        val duplicate = buffer.duplicate()
        duplicate.position(startPos)
        duplicate.put(pcmData, offset, firstPart)
        val secondPart = length - firstPart
        if (secondPart > 0) {
            duplicate.position(0)
            duplicate.put(pcmData, offset + firstPart, secondPart)
        }
        return writeOffset + length
    }

    /**
     * Reads [length] bytes circularly from [buffer] starting at [readOffset] into [dest].
     * Returns the updated monotonic read offset: readOffset + length.
     */
    fun readCircular(
        buffer: ByteBuffer,
        dest: ByteArray,
        destOffset: Int = 0,
        length: Int,
        readOffset: Long,
        bufferCapacity: Int = BUFFER_SIZE,
    ): Long {
        if (length <= 0) return readOffset
        val startPos = (readOffset % bufferCapacity).toInt()
        val firstPart = Math.min(length, bufferCapacity - startPos)
        val duplicate = buffer.duplicate()
        duplicate.position(startPos)
        duplicate.get(dest, destOffset, firstPart)
        val secondPart = length - firstPart
        if (secondPart > 0) {
            duplicate.position(0)
            duplicate.get(dest, destOffset + firstPart, secondPart)
        }
        return readOffset + length
    }

    /**
     * Reads [length] bytes circularly from [buffer] starting at [readOffset] and converts them
     * to linear float samples (-1.0f..1.0f, 16-bit signed PCM little-endian).
     * [length] must be even (number of bytes for 16-bit samples).
     */
    fun readCircularToFloats(
        buffer: ByteBuffer,
        readOffset: Long,
        length: Int,
        bufferCapacity: Int = BUFFER_SIZE,
    ): Pair<FloatArray, Long> {
        val sampleCount = length / 2
        val floats = FloatArray(sampleCount)
        val tempBytes = ByteArray(length)
        val newOffset = readCircular(buffer, tempBytes, 0, length, readOffset, bufferCapacity)
        val bb = ByteBuffer.wrap(tempBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            floats[i] = bb.short / 32768.0f
        }
        return Pair(floats, newOffset)
    }

    class MappedBuffer(
        val byteBuffer: ByteBuffer,
        private val closeAction: () -> Unit,
    ) : Closeable {
        override fun close() {
            closeAction()
        }
    }
}
