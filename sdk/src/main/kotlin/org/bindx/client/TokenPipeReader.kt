package org.bindx.client

import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import java.io.BufferedInputStream
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.core.BindXError
import org.bindx.core.InferenceStats
import org.bindx.core.TokenFrame
import org.bindx.core.TokenPipeHelper

/**
 * What [launchTokenPipeReader] emits. [BindXClient.prompt] fills in text only.
 * [BindXClient.streamEvents] also emits the typed lifecycle events.
 */
internal class TokenPipeSink(
    val onText: suspend (String) -> Unit,
    val onComplete: suspend (InferenceStats) -> Unit = { _ -> },
    val onFramedError: suspend (Int, String) -> Unit = { _, _ -> },
    val onWorkerCrashed: suspend (String) -> Unit = { _ -> },
    val onDaemonDied: suspend (String) -> Unit = { _ -> },
)

/**
 * Lane 2 reader shared by [BindXClient.prompt] and [BindXClient.streamEvents].
 * Framed and raw paths, the token-count check, and the terminal closes stay here.
 */
internal fun ProducerScope<*>.launchTokenPipeReader(
    pfd: ParcelFileDescriptor,
    isTerminal: AtomicBoolean,
    statsDeferred: CompletableDeferred<InferenceStats>,
    sink: TokenPipeSink,
    requestFailure: (Int, String) -> BindXException,
    daemonTerminated: (String) -> BindXException,
): Job = launch(Dispatchers.IO) {
    var accumulatedTokens = 0
    var receivedComplete = false
    var isFramed = false
    try {
        val bis = BufferedInputStream(TokenPipeHelper.openInputStream(pfd))
        bis.use { inputStream ->
            bis.mark(5)
            val b0 = bis.read()
            if (b0 != -1) {
                val b1 = bis.read()
                bis.read()
                bis.read()
                val tag = bis.read()
                bis.reset()
                if (b0 == 0 && b1 == 0 && tag in 1..4) {
                    isFramed = true
                }
            }

            if (isFramed) {
                while (true) {
                    val frame = try {
                        TokenPipeHelper.readNextFrame(inputStream)
                    } catch (e: Exception) {
                        throw BindXException(
                            BindXError.ERROR_PIPE_TRUNCATED,
                            "Pipe read error before completion: ${e.message}"
                        )
                    } ?: break

                    when (frame) {
                        is TokenFrame.Chunk -> {
                            accumulatedTokens++
                            sink.onText(frame.text)
                        }
                        is TokenFrame.Flush -> {
                            // Frame boundary. Nothing is emitted.
                        }
                        is TokenFrame.Complete -> {
                            receivedComplete = true
                            if (accumulatedTokens != frame.completionTokens) {
                                throw BindXException(
                                    BindXError.ERROR_PIPE_TRUNCATED,
                                    "Token count drain assertion failed: expected ${frame.completionTokens}, received $accumulatedTokens"
                                )
                            }
                            val stats = InferenceStats(
                                finishReason = frame.finishReason,
                                promptTokens = frame.promptTokens,
                                completionTokens = frame.completionTokens,
                                durationMs = frame.durationMs
                            )
                            statsDeferred.complete(stats)
                            isTerminal.set(true)
                            sink.onComplete(stats)
                            close()
                            return@use
                        }
                        is TokenFrame.Error -> {
                            isTerminal.set(true)
                            sink.onFramedError(frame.errorCode, frame.errorMessage)
                            val ex = requestFailure(frame.errorCode, frame.errorMessage)
                            statsDeferred.completeExceptionally(ex)
                            close(ex)
                            return@use
                        }
                    }
                }
            } else {
                // Pure payload raw streaming (IPC-02.3).
                // A read() boundary can split a multi-byte character. A token is a stream slice.
                // TEXT_TO_IMAGE writes nothing here: progress, previews, and the image are Lane 1 events.
                val reader = InputStreamReader(inputStream, Charsets.UTF_8)
                val buf = CharArray(16384)
                while (true) {
                    val read = reader.read(buf)
                    if (read == -1) break
                    val text = String(buf, 0, read)
                    accumulatedTokens++
                    sink.onText(text)
                }
            }
        }

        if (isFramed && !receivedComplete && !isTerminal.get()) {
            throw BindXException(
                BindXError.ERROR_PIPE_TRUNCATED,
                "Pipe closed with premature EOF before receiving COMPLETE frame (accumulated $accumulatedTokens tokens)"
            )
        }

        if (!isFramed && !isTerminal.get()) {
            val stats = try {
                withTimeoutOrNull(500L) {
                    statsDeferred.await()
                }
            } catch (_: Exception) {
                null
            }
            if (stats == null) {
                if (!isTerminal.get()) {
                    val detail = "Inference worker process died (pipe EOF without AIDL onComplete)"
                    sink.onWorkerCrashed(detail)
                    throw WorkerCrashedException(detail)
                }
            } else {
                isTerminal.set(true)
                sink.onComplete(stats)
                close()
            }
        }
    } catch (e: CancellationException) {
        // Flow cancelled by consumer; exit cleanly without marking terminal error
    } catch (e: DeadObjectException) {
        isTerminal.set(true)
        val detail = "Daemon terminated during inference: ${e.message}"
        sink.onDaemonDied(detail)
        close(daemonTerminated(detail))
    } catch (e: Exception) {
        isTerminal.set(true)
        close(e)
    } finally {
        try { pfd.close() } catch (_: Exception) {}
    }
}
