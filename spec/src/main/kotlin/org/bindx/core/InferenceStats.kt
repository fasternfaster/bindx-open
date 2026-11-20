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
 *
 * [loadedContextTokens] and [contextGrew] follow [apiTimings] (ENG-16.3.5). [loadedContextTokens] is the
 * active context window length backing the session during this turn (0 when unknown or not reported).
 * [contextGrew] is true when Grow-To-Ceiling stepped the context window up and reloaded the model before
 * running this turn. An older parcel that stops before either field reads 0 / false.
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
    val loadedContextTokens: Int = 0,
    val contextGrew: Boolean = false,
) : Parcelable {
    internal fun writeToSink(sink: StatsParcelSink) {
        sink.writeString(finishReason)
        sink.writeInt(promptTokens)
        sink.writeInt(completionTokens)
        sink.writeLong(durationMs)
        sink.writeLong(loadMs)
        sink.writeLong(ttftMs)
        sink.writeInt(if (isColdLoad) 1 else 0)
        sink.writeInt(contextTokens)
        sink.writeLong(prefillMs)
        sink.writeInt(imageCount)
        sink.writeInt(imageTokens)
        sink.writeLong(imagePreprocessMs)
        sink.writeLong(imageEncodeMs)
        sink.writeString(backend)
        sink.writeInt(audioCount)
        sink.writeLong(audioMs)
        sink.writeInt(audioTokens)
        sink.writeLong(audioEncodeMs)
        sink.writeLong(peakRssKb)
        sink.writeLong(generationMs)
        sink.writeString(toolCallsJson)
        sink.writeInt(if (apiTimings) 1 else 0)
        sink.writeInt(loadedContextTokens)
        sink.writeInt(if (contextGrew) 1 else 0)
    }

    internal companion object : Parceler<InferenceStats> {
        override fun InferenceStats.write(parcel: Parcel, flags: Int) {
            writeToSink(
                object : StatsParcelSink {
                    override fun writeInt(value: Int) = parcel.writeInt(value)
                    override fun writeLong(value: Long) = parcel.writeLong(value)
                    override fun writeString(value: String?) = parcel.writeString(value)
                },
            )
        }

        override fun create(parcel: Parcel): InferenceStats = readFromSource(
            object : StatsParcelSource {
                override fun dataAvail(): Int = parcel.dataAvail()
                override fun readInt(): Int = parcel.readInt()
                override fun readLong(): Long = parcel.readLong()
                override fun readString(): String? = parcel.readString()
            },
        )

        internal fun readFromSource(source: StatsParcelSource): InferenceStats {
            val finishReason = source.readString() ?: "STOP"
            val promptTokens = source.readInt()
            val completionTokens = source.readInt()
            val durationMs = source.readLong()
            val loadMs = source.readLong()
            val ttftMs = source.readLong()
            val isColdLoad = source.readInt() != 0
            val contextTokens = readOptionalInt(source.dataAvail(), source::readInt)
            val prefillMs = readOptionalLong(source.dataAvail(), source::readLong)
            val imageCount = readOptionalInt(source.dataAvail(), source::readInt)
            val imageTokens = readOptionalInt(source.dataAvail(), source::readInt)
            val imagePreprocessMs = readOptionalLong(source.dataAvail(), source::readLong)
            val imageEncodeMs = readOptionalLong(source.dataAvail(), source::readLong)
            val backend = readOptionalString(source.dataAvail(), source::readString)
            val audioCount = readOptionalInt(source.dataAvail(), source::readInt)
            val audioMs = readOptionalLong(source.dataAvail(), source::readLong)
            val audioTokens = readOptionalInt(source.dataAvail(), source::readInt)
            val audioEncodeMs = readOptionalLong(source.dataAvail(), source::readLong)
            val peakRssKb = readOptionalLong(source.dataAvail(), source::readLong)
            val generationMs = readOptionalLong(source.dataAvail(), source::readLong)
            val toolCallsJson = readOptionalString(source.dataAvail(), source::readString)
            val apiTimings = readOptionalInt(source.dataAvail(), source::readInt) != 0
            val loadedContextTokens = readOptionalInt(source.dataAvail(), source::readInt)
            val contextGrew = readOptionalInt(source.dataAvail(), source::readInt) != 0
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
                loadedContextTokens = loadedContextTokens,
                contextGrew = contextGrew,
            )
        }
    }
}

internal interface StatsParcelSink {
    fun writeInt(value: Int)
    fun writeLong(value: Long)
    fun writeString(value: String?)
}

internal interface StatsParcelSource {
    fun dataAvail(): Int
    fun readInt(): Int
    fun readLong(): Long
    fun readString(): String?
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