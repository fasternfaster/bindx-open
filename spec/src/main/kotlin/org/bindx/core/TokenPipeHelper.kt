package org.bindx.core

import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Parsed representation of in-band wire frames on the outbound token pipe (IPC-02.3).
 */
sealed class TokenFrame {
    data class Chunk(val text: String) : TokenFrame()
    object Flush : TokenFrame()
    data class Complete(
        val promptTokens: Int,
        val completionTokens: Int,
        val durationMs: Long,
        val finishReason: String
    ) : TokenFrame()
    data class Error(
        val errorCode: Int,
        val errorMessage: String
    ) : TokenFrame()
}

/**
 * In-band token streaming pipe protocol implementation (IPC-02.3).
 *
 * Wire Framing Format:
 * [4-byte big-endian frame_length][1-byte tag][payload]
 * where frame_length = 1 + payload.size
 *
 * Tags:
 * - 0x01 (CHUNK): UTF-8 text chunk
 * - 0x02 (FLUSH): UI frame synchronization marker
 * - 0x03 (COMPLETE): promptTokens (4B) + completionTokens (4B) + durationMs (8B) + finishReason (UTF-8)
 * - 0x04 (ERROR): errorCode (4B) + errorMessage (UTF-8)
 */
object TokenPipeHelper {
    const val TAG_CHUNK: Byte = 0x01
    const val TAG_FLUSH: Byte = 0x02
    const val TAG_COMPLETE: Byte = 0x03
    const val TAG_ERROR: Byte = 0x04

    /** Hard cap on framed payload+tag size to avoid OOM on desynced / garbage length fields. */
    const val MAX_FRAME_LENGTH: Int = 16 * 1024 * 1024

    private val jvmPipes = Collections.synchronizedMap(IdentityHashMap<ParcelFileDescriptor, Pair<InputStream, OutputStream>>())

    /**
     * Creates a connected pair of ParcelFileDescriptors for token streaming.
     * Index 0 is read-end, Index 1 is write-end.
     * Falls back to PipedInputStream / PipedOutputStream when running in JVM unit tests.
     */
    fun createPipe(): Array<ParcelFileDescriptor> {
        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (e: RuntimeException) {
            if (e.message?.contains("Stub!") == true || e.message?.contains("not mocked") == true) null else throw e
        }
        if (pipe != null && pipe.size >= 2 && pipe[0] != null && pipe[1] != null) {
            return pipe
        }

        // JVM unit test fallback
        val input = PipedInputStream(64 * 1024)
        val output = PipedOutputStream(input)
        val readMarker = localPipeMarker()
        val writeMarker = localPipeMarker()
        jvmPipes[readMarker] = Pair(input, output)
        jvmPipes[writeMarker] = Pair(input, output)
        return arrayOf(readMarker, writeMarker)
    }

    fun openInputStream(pfd: ParcelFileDescriptor): InputStream {
        val jvm = jvmPipes[pfd]
        if (jvm != null) return jvm.first
        return ParcelFileDescriptor.AutoCloseInputStream(pfd)
    }

    fun openOutputStream(pfd: ParcelFileDescriptor): OutputStream {
        val jvm = jvmPipes[pfd]
        if (jvm != null) return jvm.second
        return ParcelFileDescriptor.AutoCloseOutputStream(pfd)
    }

    /**
     * Lane 2 writer. Device fds use non-blocking `poll(POLLOUT)` bounded by
     * [writeTimeoutMs]. JVM pipes keep the write on the caller thread and
     * close the stream when the same deadline elapses.
     */
    fun openWriter(
        pfd: ParcelFileDescriptor,
        writeTimeoutMs: Int = LANE2_WRITE_TIMEOUT_MS,
    ): TokenPipeWriter {
        val jvm = jvmPipes[pfd]
        if (jvm != null) {
            return TokenPipeWriter(jvm.second, JvmStreamSink(jvm.second), writeTimeoutMs)
        }
        val fd = try {
            pfd.fileDescriptor
        } catch (_: Throwable) {
            null
        }
        val stream = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        if (fd != null && fd.valid()) {
            return TokenPipeWriter(stream, FdSink(fd), writeTimeoutMs)
        }
        return TokenPipeWriter(stream, JvmStreamSink(stream), writeTimeoutMs)
    }

    fun closePipe(pfd: ParcelFileDescriptor?) {
        if (pfd == null) return
        val jvm = jvmPipes.remove(pfd)
        if (jvm != null) {
            try { jvm.first.close() } catch (_: Exception) {}
            try { jvm.second.close() } catch (_: Exception) {}
        }
        try { pfd.close() } catch (_: Exception) {}
    }

    private fun localPipeMarker(): ParcelFileDescriptor {
        val ctor = ParcelFileDescriptor::class.java.getDeclaredConstructor(ParcelFileDescriptor::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(*arrayOfNulls<ParcelFileDescriptor>(1)) as ParcelFileDescriptor
    }

    /**
     * Reads a single framed record from the input stream.
     * Returns null upon reaching EOF cleanly before a frame begins.
     * Throws IOException or EOFException if stream truncates mid-frame.
     */
    fun readNextFrame(inputStream: InputStream): TokenFrame? {
        val dis = if (inputStream is DataInputStream) inputStream else DataInputStream(inputStream)
        val frameLength = try {
            dis.readInt()
        } catch (_: EOFException) {
            return null
        }
        if (frameLength < 1) {
            throw IOException("Invalid wire frame length: $frameLength")
        }
        if (frameLength > MAX_FRAME_LENGTH) {
            throw IOException(
                "Wire frame length exceeds limit: $frameLength > $MAX_FRAME_LENGTH"
            )
        }
        val tag = dis.readByte()
        val payloadLen = frameLength - 1
        val payload = ByteArray(payloadLen)
        dis.readFully(payload)

        return when (tag) {
            TAG_CHUNK -> TokenFrame.Chunk(String(payload, Charsets.UTF_8))
            TAG_FLUSH -> TokenFrame.Flush
            TAG_COMPLETE -> {
                if (payloadLen < 16) {
                    throw IOException("Truncated COMPLETE payload: expected at least 16 bytes, got $payloadLen")
                }
                val bais = DataInputStream(ByteArrayInputStream(payload))
                val promptTokens = bais.readInt()
                val completionTokens = bais.readInt()
                val durationMs = bais.readLong()
                val reasonBytes = ByteArray(payloadLen - 16)
                bais.readFully(reasonBytes)
                TokenFrame.Complete(promptTokens, completionTokens, durationMs, String(reasonBytes, Charsets.UTF_8))
            }
            TAG_ERROR -> {
                if (payloadLen < 4) {
                    throw IOException("Truncated ERROR payload: expected at least 4 bytes, got $payloadLen")
                }
                val bais = DataInputStream(ByteArrayInputStream(payload))
                val errorCode = bais.readInt()
                val msgBytes = ByteArray(payloadLen - 4)
                bais.readFully(msgBytes)
                TokenFrame.Error(errorCode, String(msgBytes, Charsets.UTF_8))
            }
            else -> throw IOException("Unknown frame tag: 0x${tag.toString(16)}")
        }
    }

    /**
     * Reads a continuous flow of frames until the stream closes.
     */
    fun readFrames(inputStream: InputStream): Flow<TokenFrame> = flow {
        while (true) {
            val frame = readNextFrame(inputStream) ?: break
            emit(frame)
        }
    }.flowOn(Dispatchers.IO)
    /**
     * Reads a raw chunk of payload bytes from [inputStream] decoded as UTF-8.
     * Returns null upon reaching standard POSIX EOF.
     */
    fun readRawChunk(inputStream: InputStream, buffer: ByteArray = ByteArray(4096)): String? {
        val read = inputStream.read(buffer)
        if (read == -1) return null
        return String(buffer, 0, read, Charsets.UTF_8)
    }
}

/**
 * Helper class to serialize and write wire frames to an output stream.
 */
class TokenPipeWriter internal constructor(
    out: OutputStream,
    private val pipeSink: Lane2ByteSink?,
    private val writeTimeoutMs: Int,
) : AutoCloseable {
    constructor(out: OutputStream) : this(out, null, LANE2_WRITE_TIMEOUT_MS)

    private val rawOut = out
    private val dos = DataOutputStream(out)

    /**
     * Writes raw payload bytes directly to the pipe without wire headers (IPC-02.3).
     * A pipe opened with [TokenPipeHelper.openWriter] aborts after [writeTimeoutMs]
     * when the reader is not draining.
     */
    fun writeRaw(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val sink = pipeSink
        if (sink != null) {
            sink.writeFully(bytes, 0, bytes.size, writeTimeoutMs)
            return
        }
        rawOut.write(bytes)
        rawOut.flush()
    }

    /**
     * Writes raw UTF-8 string directly to the pipe without wire headers (IPC-02.3).
     */
    fun writeRaw(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        writeRaw(bytes)
    }

    fun writeChunk(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        dos.writeInt(1 + bytes.size)
        dos.writeByte(TokenPipeHelper.TAG_CHUNK.toInt())
        dos.write(bytes)
        dos.flush()
    }

    fun writeFlush() {
        dos.writeInt(1)
        dos.writeByte(TokenPipeHelper.TAG_FLUSH.toInt())
        dos.flush()
    }

    fun writeComplete(
        promptTokens: Int,
        completionTokens: Int,
        durationMs: Long,
        finishReason: String
    ) {
        val reasonBytes = finishReason.toByteArray(Charsets.UTF_8)
        val payloadSize = 4 + 4 + 8 + reasonBytes.size
        dos.writeInt(1 + payloadSize)
        dos.writeByte(TokenPipeHelper.TAG_COMPLETE.toInt())
        dos.writeInt(promptTokens)
        dos.writeInt(completionTokens)
        dos.writeLong(durationMs)
        dos.write(reasonBytes)
        dos.flush()
    }

    fun writeError(errorCode: Int, errorMessage: String) {
        val msgBytes = errorMessage.toByteArray(Charsets.UTF_8)
        val payloadSize = 4 + msgBytes.size
        dos.writeInt(1 + payloadSize)
        dos.writeByte(TokenPipeHelper.TAG_ERROR.toInt())
        dos.writeInt(errorCode)
        dos.write(msgBytes)
        dos.flush()
    }

    override fun close() {
        dos.close()
    }
}
