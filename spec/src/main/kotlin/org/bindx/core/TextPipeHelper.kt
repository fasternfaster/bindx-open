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

        return original.copy(prompt = "", promptPipe = openReadEnd(bytes, null))
    }

    /**
     * Pipes prompt and, when it is also over the threshold, systemPrompt.
     * A small system prompt stays in the parcel. Returns [original] when nothing is large
     * or a pipe is already attached.
     */
    fun pipeIfNeeded(original: InferenceRequest): InferenceRequest {
        if (original.promptPipe != null) return original
        val system = original.systemPrompt
        val promptLarge = shouldUsePipe(original.prompt)
        val systemLarge = system != null && shouldUsePipe(system)
        if (!promptLarge && !systemLarge) return original

        val promptBytes = original.prompt.toByteArray(Charsets.UTF_8)
        val systemBytes = if (systemLarge) system?.toByteArray(Charsets.UTF_8) else null
        val total = promptBytes.size + (systemBytes?.size ?: 0)
        if (total > MAX_PIPE_BYTES) {
            throw IllegalArgumentException("Prompt too large for pipe: $total bytes > $MAX_PIPE_BYTES")
        }
        return original.copy(
            prompt = "",
            systemPrompt = if (systemBytes != null) null else original.systemPrompt,
            promptPipe = openReadEnd(promptBytes, systemBytes)
        )
    }

    /** @see pipeIfNeeded */
    fun createPipedRequestWithSystemPrompt(original: InferenceRequest): InferenceRequest = pipeIfNeeded(original)

    /**
     * Opens the read end and starts the framed write on a background thread.
     * On device this is a POSIX pipe. Local unit tests get a [PipedInputStream]
     * because android.jar's createPipe() returns null.
     */
    private fun openReadEnd(prompt: ByteArray, system: ByteArray?): ParcelFileDescriptor {
        val written = prompt.size + (system?.size ?: 0)
        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (e: RuntimeException) {
            if (e.message?.contains("Stub!") == true) null else throw e
        }
        if (pipe != null && pipe.size >= 2 && pipe[0] != null && pipe[1] != null) {
            val writeSide = pipe[1]
            startWriter(written) {
                ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { writeFramed(it, prompt, system) }
            }
            return pipe[0]
        }

        val input = PipedInputStream(64 * 1024)
        val output = PipedOutputStream(input)
        val marker = localPipeMarker()
        jvmReads[marker] = input
        startWriter(written) {
            output.use { writeFramed(it, prompt, system) }
        }
        return marker
    }

    private fun localPipeMarker(): ParcelFileDescriptor {
        val ctor = ParcelFileDescriptor::class.java.getDeclaredConstructor(ParcelFileDescriptor::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(*arrayOfNulls<ParcelFileDescriptor>(1)) as ParcelFileDescriptor
    }

    private fun startWriter(byteCount: Int, body: () -> Unit) {
        Thread {
            try {
                body()
                Log.i(TAG, "Pipe write complete: $byteCount bytes")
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
     * Frame: 4-byte BE prompt length, prompt bytes, 4-byte BE system length, system bytes.
     * System length 0 means the system prompt was not put on the pipe.
     */
    private fun writeFramed(out: OutputStream, prompt: ByteArray, system: ByteArray?) {
        val framed = DataOutputStream(out)
        framed.writeInt(prompt.size)
        if (prompt.isNotEmpty()) framed.write(prompt)
        val systemBytes = system ?: ByteArray(0)
        framed.writeInt(systemBytes.size)
        if (systemBytes.isNotEmpty()) framed.write(systemBytes)
        framed.flush()
    }

    /**
     * Reads text with length-prefix validation. Throws on truncation, timeout, or size cap breach.
     * Does NOT swallow errors - caller must handle failure as hard error.
     */
    fun readTextBlocking(fd: ParcelFileDescriptor): String = readFrame(fd).first

    private fun readFrame(fd: ParcelFileDescriptor): Pair<String, String?> {
        val jvm = jvmReads.remove(fd)
        if (jvm != null) {
            jvm.use { return readFramed(it) }
        }
        if (fd.fileDescriptor == null || !fd.fileDescriptor.valid()) {
            throw IllegalStateException("Invalid pipe fd")
        }
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { return readFramed(it) }
    }

    private fun readFramed(raw: InputStream): Pair<String, String?> {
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
        val promptBytes = readExact(input, length, startTime)
        val promptText = String(promptBytes, Charsets.UTF_8)
        val systemLen = try {
            input.readInt()
        } catch (e: EOFException) {
            throw IllegalStateException("Pipe truncated: missing system length", e)
        }
        if (systemLen < 0) {
            throw IllegalStateException("Invalid system length: $systemLen")
        }
        if (systemLen > MAX_PIPE_BYTES) {
            throw IllegalStateException("Pipe system prompt too large: $systemLen > $MAX_PIPE_BYTES")
        }
        val systemText = if (systemLen == 0) {
            null
        } else {
            String(readExact(input, systemLen, startTime), Charsets.UTF_8)
        }
        Log.i(TAG, "Pipe read complete: ${promptText.length} chars, $length bytes")
        return promptText to systemText
    }

    private fun readExact(input: DataInputStream, length: Int, startTime: Long): ByteArray {
        if (length == 0) return ByteArray(0)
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
        return bytes
    }

    /**
     * Reads the pipe when present. Throws on failure and does not fall back to the cleared prompt.
     * A system prompt that stayed in the parcel is kept. One that was piped is restored from the frame.
     */
    fun resolveRequest(request: InferenceRequest): InferenceRequest {
        val pipe = request.promptPipe ?: return request
        try {
            val (prompt, pipedSystem) = readFrame(pipe)
            return request.copy(
                prompt = prompt,
                systemPrompt = pipedSystem ?: request.systemPrompt,
                promptPipe = null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Pipe resolve failed for ${request.requestId}: ${e.message}", e)
            throw e
        } finally {
            try { pipe.close() } catch (_: Exception) {}
        }
    }

    fun resolvePrompt(request: InferenceRequest): String = resolveRequest(request).prompt

    fun resolvePromptWithSystemPrompt(request: InferenceRequest): Pair<String, String?> {
        val resolved = resolveRequest(request)
        return resolved.prompt to resolved.systemPrompt
    }
}
