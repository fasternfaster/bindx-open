package org.bindx.core

import android.os.Parcel
import android.os.Parcelable
import kotlinx.parcelize.Parceler
import kotlinx.parcelize.Parcelize

/**
 * Typed envelope metadata for turn completion (IPC-02.3, INSP-04, ENG-01.4).
 * Delivered out-of-band via [IInferenceCallback.onComplete] over Lane 1 AIDL.
 *
 * [contextTokens] and [prefillMs] are written last. An older parcel that stops
 * before either field reads 0.
 */
@Parcelize
data class InferenceStats(
    val finishReason: String = "STOP",
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val durationMs: Long = 0L,
    val loadMs: Long = 0L,
    val ttftMs: Long = 0L,
    val isColdLoad: Boolean = false,
    val contextTokens: Int = 0,
    val prefillMs: Long = 0L,
) : Parcelable {
    private companion object : Parceler<InferenceStats> {
        override fun InferenceStats.write(parcel: Parcel, flags: Int) {
            parcel.writeString(finishReason)
            parcel.writeInt(promptTokens)
            parcel.writeInt(completionTokens)
            parcel.writeLong(durationMs)
            parcel.writeLong(loadMs)
            parcel.writeLong(ttftMs)
            parcel.writeInt(if (isColdLoad) 1 else 0)
            parcel.writeInt(contextTokens)
            parcel.writeLong(prefillMs)
        }

        override fun create(parcel: Parcel): InferenceStats {
            val finishReason = parcel.readString() ?: "STOP"
            val promptTokens = parcel.readInt()
            val completionTokens = parcel.readInt()
            val durationMs = parcel.readLong()
            val loadMs = parcel.readLong()
            val ttftMs = parcel.readLong()
            val isColdLoad = parcel.readInt() != 0
            val contextTokens = readOptionalInt(parcel.dataAvail(), parcel::readInt)
            val prefillMs = readOptionalLong(parcel.dataAvail(), parcel::readLong)
            return InferenceStats(
                finishReason = finishReason,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                durationMs = durationMs,
                loadMs = loadMs,
                ttftMs = ttftMs,
                isColdLoad = isColdLoad,
                contextTokens = contextTokens,
                prefillMs = prefillMs,
            )
        }
    }
}

/** Int as 4 bytes. A parcel that ends before the value reads 0. */
internal fun readOptionalInt(dataAvail: Int, readInt: () -> Int): Int {
    if (dataAvail < 4) return 0
    return readInt()
}

/** Long as 8 bytes. A parcel that ends before the value reads 0. */
internal fun readOptionalLong(dataAvail: Int, readLong: () -> Long): Long {
    if (dataAvail < 8) return 0L
    return readLong()
}
