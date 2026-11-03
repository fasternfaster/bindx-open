package org.bindx.client

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.bindx.core.AudioChunk
import org.bindx.core.AudioRingMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.IBindXService
import org.bindx.core.InferenceRequest

/**
 * Shared ring-buffer pump for [BindXClient.streamAudio] and [BindXClient.streamAudioEvents].
 * The callback that turns worker events into flow items stays with each caller.
 */
internal suspend fun ProducerScope<*>.pumpAudioRing(
    service: IBindXService,
    request: InferenceRequest,
    chunks: Flow<AudioChunk>,
    isTerminal: AtomicBoolean,
    ready: CompletableDeferred<Unit>,
    callback: IAudioStreamCallback,
    requestFailure: (Int, String) -> BindXException,
) {
    val audioMemory = try {
        service.startAudioStream(request, callback)
    } catch (e: Exception) {
        close(e)
        return
    }
    if (audioMemory == null) {
        close(requestFailure(BindXError.ERROR_INTERNAL, "Failed to allocate audio SharedMemory ring buffer"))
        return
    }
    val mapped = try {
        AudioRingMemoryHelper.mapReadWrite(audioMemory)
    } catch (e: Exception) {
        AudioRingMemoryHelper.discard(audioMemory)
        close(e)
        return
    }

    val cleanedUp = AtomicBoolean(false)
    val cleanupMemory = {
        if (cleanedUp.compareAndSet(false, true)) {
            try { mapped.close() } catch (_: Exception) {}
            AudioRingMemoryHelper.discard(audioMemory)
        }
    }

    val chunkJob = launch {
        try {
            // Do not push PCM until the worker signals ready. A cold start overruns the ring.
            ready.await()
            if (isTerminal.get()) return@launch
            var bytesWritten = 0L
            chunks.collect { chunk ->
                val pcm = chunk.pcmData
                if (pcm.isNotEmpty()) {
                    bytesWritten = AudioRingMemoryHelper.writeCircular(
                        buffer = mapped.byteBuffer,
                        pcmData = pcm,
                        writeOffset = bytesWritten,
                    )
                    service.advanceAudioWritePointer(request.requestId, bytesWritten)
                }
                if (chunk.isLast) {
                    service.endAudioStream(request.requestId)
                }
            }
            service.endAudioStream(request.requestId)
        } catch (e: Exception) {
            try {
                service.cancelInference(request.requestId)
            } catch (_: Exception) {}
            close(e)
        } finally {
            cleanupMemory()
        }
    }

    awaitClose {
        chunkJob.cancel()
        cleanupMemory()
        if (!isTerminal.get()) {
            try {
                service.cancelInference(request.requestId)
            } catch (_: Exception) {}
        }
    }
}
