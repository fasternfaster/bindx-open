package org.bindx.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * 16 kHz 16-bit mono linear PCM audio chunk transmitted over Lane 4 (Audio Chunk Lane).
 *
 * @property pcmData Raw linear PCM audio bytes (16 kHz, 16-bit signed mono, little-endian).
 * @property isLast True if this chunk marks the end of the streaming utterance.
 * @property sequenceNumber Monotonically increasing sequence index of the chunk in the stream.
 * @property timestampMs Timestamp (epoch or session relative) of chunk capture.
 */
@Parcelize
data class AudioChunk(
    val pcmData: ByteArray,
    val isLast: Boolean = false,
    val sequenceNumber: Long = 0L,
    val timestampMs: Long = 0L
) : Parcelable {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as AudioChunk
        if (!pcmData.contentEquals(other.pcmData)) return false
        if (isLast != other.isLast) return false
        if (sequenceNumber != other.sequenceNumber) return false
        if (timestampMs != other.timestampMs) return false
        return true
    }

    override fun hashCode(): Int {
        var result = pcmData.contentHashCode()
        result = 31 * result + isLast.hashCode()
        result = 31 * result + sequenceNumber.hashCode()
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}
