package org.bindx.core

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Lane 2 stalls abort after this long. A slow reader that keeps draining is not a stall. */
const val LANE2_WRITE_TIMEOUT_MS = 5_000

class Lane2WriteTimeoutException(
    val timeoutMs: Int,
    written: Int = -1,
    total: Int = -1,
) : IOException(
    if (written >= 0 && total >= 0) {
        "Lane 2 write timed out after ${timeoutMs}ms ($written/$total bytes)"
    } else {
        "Lane 2 write timed out after ${timeoutMs}ms"
    },
)

enum class Lane2Poll {
    READY,
    TIMEOUT,
    CLOSED,
}

/**
 * One `poll()` on [fd] for [event] (`POLLIN` or `POLLOUT`).
 * [timeoutMs] `< 0` waits until the fd is ready or closed.
 */
fun pollFd(fd: FileDescriptor, event: Int, timeoutMs: Int): Lane2Poll {
    val infinite = timeoutMs < 0
    val deadline = if (infinite) Long.MAX_VALUE else monoNowMs() + timeoutMs
    while (true) {
        val left = if (infinite) -1 else (deadline - monoNowMs()).toInt()
        if (!infinite && left <= 0) return Lane2Poll.TIMEOUT
        val pollFd = StructPollfd()
        pollFd.fd = fd
        pollFd.events = event.toShort()
        val count = try {
            Os.poll(arrayOf(pollFd), if (infinite) -1 else left)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.EINTR) continue
            throw IOException(error.message, error)
        }
        val revents = pollFd.revents.toInt()
        if (revents and event != 0) return Lane2Poll.READY
        val closed = OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL
        if (revents and closed != 0) return Lane2Poll.CLOSED
        if (count == 0) return Lane2Poll.TIMEOUT
    }
}

/**
 * Writes [bytes] after each `POLLOUT`.
 * [pollOut] returns `1` when writable, `0` on timeout, and `-1` when the read end is gone.
 * [writeSome] returns a positive count, `0` to retry, or `-1` when the read end is gone.
 */
fun writePolled(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    timeoutMs: Int,
    clock: () -> Long = ::monoNowMs,
    pollOut: (timeoutMs: Int) -> Int,
    writeSome: (src: ByteArray, offset: Int, length: Int) -> Int,
) {
    if (length <= 0) return
    val deadline = clock() + timeoutMs
    var written = 0
    while (written < length) {
        val remaining = (deadline - clock()).toInt()
        if (remaining <= 0) {
            throw Lane2WriteTimeoutException(timeoutMs, written, length)
        }
        when (pollOut(remaining.coerceAtLeast(1))) {
            0 -> throw Lane2WriteTimeoutException(timeoutMs, written, length)
            -1 -> throw IOException("EPIPE")
            else -> {
                val n = writeSome(bytes, offset + written, length - written)
                when {
                    n < 0 -> throw IOException("EPIPE")
                    n == 0 -> Unit
                    else -> written += n
                }
            }
        }
    }
}

/** Non-blocking `poll(POLLOUT)` + `write()` for a real pipe fd. */
fun writeFdFully(
    fd: FileDescriptor,
    bytes: ByteArray,
    offset: Int,
    length: Int,
    timeoutMs: Int,
) {
    val sink = polledFdSink(fd)
    sink.writeFully(bytes, offset, length, timeoutMs)
}

/**
 * JVM pipes have no fd. The write stays on the caller thread so
 * [java.io.PipedInputStream] still sees a live writer. A watchdog closes the
 * stream when [timeoutMs] elapses, which unblocks the write.
 */
fun writeStreamFully(
    out: OutputStream,
    bytes: ByteArray,
    offset: Int,
    length: Int,
    timeoutMs: Int,
) {
    if (length <= 0) return
    val finished = AtomicBoolean(false)
    val timedOut = AtomicBoolean(false)
    val deadline = monoNowMs() + timeoutMs
    val watchdog = Thread({
        while (!finished.get()) {
            val remaining = deadline - monoNowMs()
            if (remaining <= 0) {
                if (finished.compareAndSet(false, true)) {
                    timedOut.set(true)
                    try {
                        out.close()
                    } catch (_: Exception) {
                    }
                }
                return@Thread
            }
            try {
                Thread.sleep(remaining.coerceAtMost(20L))
            } catch (_: InterruptedException) {
                return@Thread
            }
        }
    }, "bindx-lane2-watch")
    watchdog.isDaemon = true
    watchdog.start()
    try {
        out.write(bytes, offset, length)
        out.flush()
        finished.set(true)
    } catch (error: IOException) {
        if (timedOut.get()) throw Lane2WriteTimeoutException(timeoutMs, 0, length)
        throw error
    } finally {
        finished.set(true)
        watchdog.interrupt()
    }
}

internal fun interface Lane2ByteSink {
    fun writeFully(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int)
}

private class PolledFdSink(private val fd: FileDescriptor) : Lane2ByteSink {
    override fun writeFully(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int) {
        writePolled(
            bytes = bytes,
            offset = offset,
            length = length,
            timeoutMs = timeoutMs,
            pollOut = { waitMs ->
                when (pollFd(fd, OsConstants.POLLOUT, waitMs)) {
                    Lane2Poll.READY -> 1
                    Lane2Poll.TIMEOUT -> 0
                    Lane2Poll.CLOSED -> -1
                }
            },
            writeSome = { src, at, count -> writeSome(fd, src, at, count) },
        )
    }
}

internal class FdSink(private val fd: FileDescriptor) : Lane2ByteSink {
    override fun writeFully(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int) {
        writeFdFully(fd, bytes, offset, length, timeoutMs)
    }
}

internal class JvmStreamSink(private val out: OutputStream) : Lane2ByteSink {
    override fun writeFully(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int) {
        writeStreamFully(out, bytes, offset, length, timeoutMs)
    }
}

private fun polledFdSink(fd: FileDescriptor): PolledFdSink {
    try {
        val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
        val nonBlocking = flags or OsConstants.O_NONBLOCK
        if (flags != nonBlocking) {
            Os.fcntlInt(fd, OsConstants.F_SETFL, nonBlocking)
        }
    } catch (error: ErrnoException) {
        throw IOException(error.message, error)
    }
    return PolledFdSink(fd)
}

private fun writeSome(fd: FileDescriptor, src: ByteArray, offset: Int, length: Int): Int {
    return try {
        val n = Os.write(fd, src, offset, length)
        if (n < 0) -1 else n
    } catch (error: ErrnoException) {
        val errno = error.errno
        if (errno == OsConstants.EINTR || errno == OsConstants.EAGAIN) {
            0
        } else if (errno == OsConstants.EPIPE) {
            -1
        } else {
            throw IOException(error.message, error)
        }
    }
}

private fun monoNowMs(): Long = System.nanoTime() / 1_000_000L
