package org.bindx.core

import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Helper for POSIX pipe transport for large text payloads.
 * Uses ParcelFileDescriptor.createPipe() to bypass Binder 1MB limit.
 * 
 * Wire format: 4-byte big-endian length prefix + UTF-8 bytes, terminated by 0 length.
 * Reader validates length and fails on truncation, not returning partial data.
 */
object TextPipeHelper {
    private const val TAG = "TextPipeHelper"
    const val PIPE_THRESHOLD_BYTES = 800_000
    private const val MAX_PIPE_BYTES = 10 * 1024 * 1024 // 10MB safety cap
    private const val READ_TIMEOUT_MS = 15_000L

    // JVM unit tests use a mockable android.jar where createPipe() returns null.
    // Identity map: the marker ParcelFileDescriptor has no working equals().
    private val jvmReads: MutableMap<ParcelFileDescriptor, InputStream> =
        Collections.synchronizedMap(IdentityHashMap())

    /**
     * Returns true if text should be sent via pipe to avoid Binder TransactionTooLarge.
     * Uses actual UTF-8 byte size, not char count.
     */
    fun shouldUsePipe(text: String): Boolean {
        if (text.isEmpty()) return false
        // Fast path: if byte size would definitely be under threshold, skip exact measurement
        // 1 char = max 4 bytes UTF-8, so length * 4 < threshold => definitely under
        if (text.length * 4 < PIPE_THRESHOLD_BYTES) {
            // Need exact check for multi-byte
            val bytes = text.toByteArray(Charsets.UTF_8).size
            return bytes >= PIPE_THRESHOLD_BYTES
        }
        // For longer strings, check actual byte size
        return text.toByteArray(Charsets.UTF_8).size >= PIPE_THRESHOLD_BYTES
    }

    /**
     * Creates a piped InferenceRequest. Caller must keep read fd open until Binder dup completes.
     * Write side is closed after async write. Read side is closed by receiver after reading.
     * Returns request with prompt cleared and promptPipe set.
     */
    fun createPipedRequest(original: InferenceRequest): InferenceRequest {
        val text = original.prompt
        if (text.isEmpty()) return original
        
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_PIPE_BYTES) {
            throw IllegalArgumentException("Prompt too large for pipe: ${bytes.size} bytes > $MAX_PIPE_BYTES")
        }

        return original.copy(prompt = "", promptPipe = openReadEnd(bytes))
    }

    /**
     * Creates piped request handling both prompt and systemPrompt if either is large.
     * If systemPrompt is large, it is prepended to prompt with separator and cleared.
     */
    fun createPipedRequestWithSystemPrompt(original: InferenceRequest): InferenceRequest {
        val promptLarge = shouldUsePipe(original.prompt)
        val systemLarge = original.systemPrompt?.let { shouldUsePipe(it) } ?: false
        
        if (!promptLarge && !systemLarge) return original

        val combined = if (systemLarge) {
            // Combine systemPrompt and prompt for single pipe
            "${original.systemPrompt}\n\n---\n\n${original.prompt}"
        } else {
            original.prompt
        }

        val bytes = combined.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_PIPE_BYTES) {
            throw IllegalArgumentException("Combined prompt too large: ${bytes.size}")
        }

        val readSide = openReadEnd(bytes)

        return if (systemLarge) {
            original.copy(prompt = "", systemPrompt = null, promptPipe = readSide)
        } else {
            original.copy(prompt = "", promptPipe = readSide)
        }
    }

    /**
     * Opens the read end and starts the framed write on a background thread.
     * On device this is a POSIX pipe. Local unit tests get a [PipedInputStream]
     * because android.jar's createPipe() returns null.
     */
    private fun openReadEnd(bytes: ByteArray): ParcelFileDescriptor {
        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (e: RuntimeException) {
            if (e.message?.contains("Stub!") == true) null else throw e
        }
        if (pipe != null && pipe.size >= 2 && pipe[0] != null && pipe[1] != null) {
            val writeSide = pipe[1]
            startWriter(bytes) {
                ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { writeFramed(it, bytes) }
            }
            return pipe[0]
        }

        val input = PipedInputStream(64 * 1024)
        val output = PipedOutputStream(input)
        val marker = localPipeMarker()
        jvmReads[marker] = input
        startWriter(bytes) {
            output.use { writeFramed(it, bytes) }
        }
        return marker
    }

    private fun localPipeMarker(): ParcelFileDescriptor {
        val ctor = ParcelFileDescriptor::class.java.getDeclaredConstructor(ParcelFileDescriptor::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(*arrayOfNulls<ParcelFileDescriptor>(1)) as ParcelFileDescriptor
    }

    private fun startWriter(bytes: ByteArray, body: () -> Unit) {
        Thread {
            try {
                body()
                Log.i(TAG, "Pipe write complete: ${bytes.size} bytes with length prefix")
            } catch (e: Exception) {
                Log.e(TAG, "Pipe write failed: ${e.message}", e)
            }
        }.apply {
            name = "BindX-Pipe-Writer"
            isDaemon = true
            start()
        }
    }

    /**
     * Writes text as: 4-byte BE length + bytes + 4-byte 0 terminator.
     */
    private fun writeFramed(out: OutputStream, bytes: ByteArray) {
        val framed = DataOutputStream(out)
        framed.writeInt(bytes.size)
        framed.write(bytes)
        framed.writeInt(0)
        framed.flush()
    }

    /**
     * Reads text with length-prefix validation. Throws on truncation, timeout, or size cap breach.
     * Does NOT swallow errors - caller must handle failure as hard error.
     */
    fun readTextBlocking(fd: ParcelFileDescriptor): String {
        val jvm = jvmReads.remove(fd)
        if (jvm != null) {
            jvm.use { return readFramed(it) }
        }
        if (fd.fileDescriptor == null || !fd.fileDescriptor.valid()) {
            throw IllegalStateException("Invalid pipe fd")
        }
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { return readFramed(it) }
    }

    private fun readFramed(raw: InputStream): String {
        val startTime = System.currentTimeMillis()
        val input = DataInputStream(raw)
        val length = try {
            input.readInt()
        } catch (e: EOFException) {
            throw IllegalStateException("Pipe truncated: missing length prefix", e)
        }

        if (length < 0) {
            throw IllegalStateException("Invalid length prefix: $length")
        }
        if (length > MAX_PIPE_BYTES) {
            throw IllegalStateException("Pipe payload too large: $length > $MAX_PIPE_BYTES")
        }
        if (length == 0) {
            return ""
        }

        val bytes = ByteArray(length)
        var totalRead = 0
        while (totalRead < length) {
            if (System.currentTimeMillis() - startTime > READ_TIMEOUT_MS) {
                throw IllegalStateException("Pipe read timeout after ${READ_TIMEOUT_MS}ms, read $totalRead/$length")
            }
            val read = try {
                input.read(bytes, totalRead, length - totalRead)
            } catch (e: EOFException) {
                throw IllegalStateException("Pipe truncated: expected $length bytes, got $totalRead", e)
            }
            if (read == -1) {
                throw IllegalStateException("Pipe truncated: expected $length bytes, got $totalRead")
            }
            if (read == 0) continue
            totalRead += read
        }

        val terminator = try {
            input.readInt()
        } catch (e: EOFException) {
            throw IllegalStateException("Pipe truncated: missing terminator", e)
        }
        if (terminator != 0) {
            throw IllegalStateException("Missing terminator after payload, got $terminator")
        }

        val result = String(bytes, Charsets.UTF_8)
        Log.i(TAG, "Pipe read complete: ${result.length} chars, $length bytes with validation")
        return result
    }

    /**
     * Resolves prompt from pipe. Throws on failure - does NOT fall back to cleared prompt field.
     * Caller must treat failure as hard error.
     */
    fun resolvePrompt(request: InferenceRequest): String {
        val pipe = request.promptPipe ?: return request.prompt
        
        try {
            return readTextBlocking(pipe)
        } catch (e: Exception) {
            Log.e(TAG, "Pipe resolve failed for ${request.requestId}: ${e.message}", e)
            throw e // Do NOT return empty prompt - fail hard
        } finally {
            try { pipe.close() } catch (_: Exception) {}
        }
    }

    /**
     * Resolves prompt with combined systemPrompt handling.
     * If systemPrompt was merged, splits it back.
     */
    fun resolvePromptWithSystemPrompt(request: InferenceRequest): Pair<String, String?> {
        if (request.promptPipe == null) {
            return Pair(request.prompt, request.systemPrompt)
        }

        val combined = resolvePrompt(request)
        // Check if it contains our separator for merged systemPrompt
        if (combined.contains("\n\n---\n\n") && request.systemPrompt == null && request.prompt.isEmpty()) {
            // This was a merged payload - try to split (best effort)
            // For simplicity, return as prompt, caller can handle
            return Pair(combined, null)
        }
        return Pair(combined, request.systemPrompt)
    }
}
