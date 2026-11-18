package org.bindx.core

import android.os.Parcel
import android.os.Parcelable
import kotlinx.parcelize.Parceler
import kotlinx.parcelize.Parcelize

/**
 * Typed envelope metadata for turn completion (IPC-02.3, INSP-04, ENG-01.4).
 * Delivered out-of-band via [IInferenceCallback.onComplete] over Lane 1 AIDL.
 *
 * [contextTokens], [prefillMs] and the image and backend fields are written last, in that order. An older
 * parcel that stops before any of them reads 0 (or empty for [backend]).
 *
 * The phases do not overlap. [loadMs] is the weight load (0 on a resident model). [prefillMs] is the whole
 * prompt read, including the image work. [imagePreprocessMs] (resize and patchify) and [imageEncodeMs]
 * (vision encoder) are parts of it that an engine can time apart, 0 when it cannot (LiteRT reports one
 * read time that includes the encode). [ttftMs] runs from the start of the read to the first token, so
 * decode is [durationMs] minus [ttftMs]. [backend] is the hardware the turn ran on.
 *
 * The audio fields follow [backend]. [audioCount] and [audioMs] are the clips the turn carried and their
 * length. [audioTokens] and [audioEncodeMs] (audio encoder, part of [prefillMs]) are 0 when the engine
 * cannot report them (LiteRT reports one read time that includes the encode).
 *
 * [peakRssKb] follows the audio fields. It is the peak resident set size (Linux `VmHWM`, in KiB) of the
 * process that ran the model, over this turn only: the runtime resets the peak at the start of the turn,
 * so it includes the weights already resident plus everything the turn (and a cold load) added. It counts
 * anonymous, file-backed (mapped weights) and shared pages resident in that process; memory held only by a
 * GPU or NPU driver and never mapped into the process is not in it. 0 when the runtime did not measure it.
 * An older parcel that stops before it reads 0.
 *
 * [generationMs] follows [peakRssKb]. It is the time the engine spent producing the output, with the
 * weight load and the prompt read left out: the time a real-time factor divides by the audio length.
 * What it covers depends on the engine (speech turns only): Piper and Phonon, the synthesis call
 * without the ONNX session load; LFM3 speech-out, the frame loop and the audio decoder without the text
 * prompt read; Whisper, the transcribe call (mel, encoder and decoder) without the load; Sherpa, feed and
 * decode; LLM ASR (LFM3, Gemma audio on llama.cpp or LiteRT), the native audio-encoder time plus the
 * transcript decode ([durationMs] minus [ttftMs]), without the load and the fixed text-prompt prefill.
 * Platform TTS is the synthesize-to-file wall clock (labelled so in the UI). On a Web API text
 * turn with [apiTimings], it is the server's decode time. 0 when the runtime did not measure it.
 * An older parcel that stops before it reads 0.
 *
 * [toolCallsJson] follows [generationMs]. It is a JSON array of `{id, name, arguments}` when the model's
 * own template parsed a tool call and that call ended the generation. Empty when the reply is ordinary text.
 * An older parcel that stops before it reads empty.
 *
 * [apiTimings] follows [toolCallsJson]. True when a Web API server published its own read and generation
 * timings: [prefillMs] is the server's prompt eval, [generationMs] is the server's decode, and [promptTokens]
 * counts only the tokens evaluated this turn. The bubble labels [ttftMs] as TTFT. [loadMs] stays the
 * weight load and is 0 on these turns.
 * An older parcel that stops before it reads false.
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
    val imageCount: Int = 0,
    val imageTokens: Int = 0,
    val imagePreprocessMs: Long = 0L,
    val imageEncodeMs: Long = 0L,
    val backend: String = "",
    val audioCount: Int = 0,
    val audioMs: Long = 0L,
    val audioTokens: Int = 0,
    val audioEncodeMs: Long = 0L,
    val peakRssKb: Long = 0L,
    val generationMs: Long = 0L,
    val toolCallsJson: String = "",
    val apiTimings: Boolean = false,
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
            parcel.writeInt(imageCount)
            parcel.writeInt(imageTokens)
            parcel.writeLong(imagePreprocessMs)
            parcel.writeLong(imageEncodeMs)
            parcel.writeString(backend)
            parcel.writeInt(audioCount)
            parcel.writeLong(audioMs)
            parcel.writeInt(audioTokens)
            parcel.writeLong(audioEncodeMs)
            parcel.writeLong(peakRssKb)
            parcel.writeLong(generationMs)
            parcel.writeString(toolCallsJson)
            parcel.writeInt(if (apiTimings) 1 else 0)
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
            val imageCount = readOptionalInt(parcel.dataAvail(), parcel::readInt)
            val imageTokens = readOptionalInt(parcel.dataAvail(), parcel::readInt)
            val imagePreprocessMs = readOptionalLong(parcel.dataAvail(), parcel::readLong)
            val imageEncodeMs = readOptionalLong(parcel.dataAvail(), parcel::readLong)
            val backend = readOptionalString(parcel.dataAvail(), parcel::readString)
            val audioCount = readOptionalInt(parcel.dataAvail(), parcel::readInt)
            val audioMs = readOptionalLong(parcel.dataAvail(), parcel::readLong)
            val audioTokens = readOptionalInt(parcel.dataAvail(), parcel::readInt)
            val audioEncodeMs = readOptionalLong(parcel.dataAvail(), parcel::readLong)
            val peakRssKb = readOptionalLong(parcel.dataAvail(), parcel::readLong)
            val generationMs = readOptionalLong(parcel.dataAvail(), parcel::readLong)
            val toolCallsJson = readOptionalString(parcel.dataAvail(), parcel::readString)
            val apiTimings = readOptionalInt(parcel.dataAvail(), parcel::readInt) != 0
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
                imageCount = imageCount,
                imageTokens = imageTokens,
                imagePreprocessMs = imagePreprocessMs,
                imageEncodeMs = imageEncodeMs,
                backend = backend,
                audioCount = audioCount,
                audioMs = audioMs,
                audioTokens = audioTokens,
                audioEncodeMs = audioEncodeMs,
                peakRssKb = peakRssKb,
                generationMs = generationMs,
                toolCallsJson = toolCallsJson,
                apiTimings = apiTimings,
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

/** String as a length prefix and its chars. A parcel that ends before the value reads empty. */
internal fun readOptionalString(dataAvail: Int, readString: () -> String?): String {
    if (dataAvail < 4) return ""
    return readString().orEmpty()
}