package org.bindx.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Speech-in transcription on a text model that hears audio (Gemma 4 audio, LFM3 Audio/Omni): the shared
 * orchestration core used by Spoke's integrated speech-in and by the daemon when an STT request names such a
 * model (Manager Playground and Benchmark). The recording goes to the model as a silent TEXT_LLM turn with a
 * transcribe-only prompt and thinking off, the audio riding on [InferenceRequest.audioMemories] as clips of at
 * most [AudioMemoryHelper.MAX_CLIP_SECONDS] s, at most [AudioMemoryHelper.MAX_CLIPS] clips per request.
 *
 * Prompt: the daemon's worker prefers the ASR prompt the model's chat template defines (llama.cpp
 * `common_chat_get_asr_prompt`, e.g. LFM3 "Perform ASR in English."); [PROMPT] is the generic default for a model
 * whose template has none (Gemma). It is the user turn after the audio, so the model transcribes instead of
 * describing the sound.
 */
object SpeechInTranscription {
    const val PROMPT = "Transcribe the audio verbatim. Output only the transcript."

    /** About 100 words for 30 s of speech; 512 covers the 10-clip budget with room. */
    const val MAX_TOKENS = 512

    const val ROUTE = "STT transcription \u00b7 integrated speech-in"

    /** Longest audio one request can carry: [AudioMemoryHelper.MAX_CLIPS] clips of [AudioMemoryHelper.MAX_CLIP_SECONDS] s. */
    const val MAX_REQUEST_SECONDS = AudioMemoryHelper.MAX_CLIPS * AudioMemoryHelper.MAX_CLIP_SECONDS

    /** How far before a clip boundary [splitNearSilence] looks for the quietest place to cut. */
    const val SILENCE_SEARCH_SAMPLES = AudioMemoryHelper.SAMPLE_RATE * 2

    /** Frame the quietest-place search measures energy over (20 ms). */
    const val SILENCE_FRAME_SAMPLES = AudioMemoryHelper.SAMPLE_RATE / 50

    /**
     * The request without its clips; attach them with [clips] and [AudioMemoryHelper.attachAudio].
     * No session id: the transcription belongs to no chat session, so no session state is read or written.
     * [InferenceRequest.historyInPrompt] is true so the daemon never adds chat history to the prompt.
     */
    fun request(requestId: String, modelId: String): InferenceRequest {
        require(modelId.isNotBlank()) { "Integrated speech-in has no text model to transcribe with." }
        return InferenceRequest(
            requestId = requestId,
            prompt = PROMPT,
            systemPrompt = null,
            modality = Modality.TEXT_LLM,
            preferredModelId = modelId,
            executionMode = ExecutionMode.INTERACTIVE,
            allowCloudFallback = false,
            sessionId = null,
            textParams = TextGenerationParams(maxTokens = MAX_TOKENS, maxThoughtTokens = 0),
            maxThoughtTokens = 0,
            silent = true,
            historyInPrompt = true,
        )
    }

    /** The recording (16 kHz mono PCM16 WAV) as clips of at most [AudioMemoryHelper.MAX_CLIP_SAMPLES] (hard cuts). */
    fun clips(wav: ByteArray): List<AudioMemoryHelper.AudioInput> =
        split(pcm16FromWav(wav)).map { AudioMemoryHelper.AudioInput(it) }

    /**
     * The recording as clips cut near silence ([splitNearSilence]), checked against the per-request budget.
     * Audio longer than [MAX_REQUEST_SECONDS] throws [IllegalArgumentException] naming the limit; nothing is
     * truncated.
     */
    fun clipsNearSilence(pcm: ShortArray): List<AudioMemoryHelper.AudioInput> {
        val pieces = splitNearSilence(pcm)
        require(pieces.size <= AudioMemoryHelper.MAX_CLIPS) {
            "Audio is ${"%.1f".format(java.util.Locale.US, pcm.size / AudioMemoryHelper.SAMPLE_RATE.toDouble())} s; " +
                "speech-in takes at most $MAX_REQUEST_SECONDS s per request " +
                "(${AudioMemoryHelper.MAX_CLIPS} chunks of ${AudioMemoryHelper.MAX_CLIP_SECONDS} s). Split the audio and send it in parts."
        }
        return pieces.map { AudioMemoryHelper.AudioInput(it) }
    }

    /** Float32 pieces in -1..1 of at most [AudioMemoryHelper.MAX_CLIP_SAMPLES] samples each, cut exactly at the limit. */
    fun split(pcm: ShortArray): List<FloatArray> {
        val max = AudioMemoryHelper.MAX_CLIP_SAMPLES
        val out = mutableListOf<FloatArray>()
        var offset = 0
        while (offset < pcm.size) {
            val end = minOf(offset + max, pcm.size)
            out += FloatArray(end - offset) { pcm[offset + it] / 32768f }
            offset = end
        }
        return out
    }

    /**
     * Float32 pieces of at most [maxSamples] each. Where audio runs past a piece's limit, the cut goes at the
     * quietest [SILENCE_FRAME_SAMPLES] frame in the last [SILENCE_SEARCH_SAMPLES] before the limit, so a word is
     * rarely split. Every sample lands in exactly one piece.
     */
    fun splitNearSilence(pcm: ShortArray, maxSamples: Int = AudioMemoryHelper.MAX_CLIP_SAMPLES): List<FloatArray> {
        require(maxSamples > SILENCE_FRAME_SAMPLES) { "maxSamples $maxSamples is too small" }
        val out = mutableListOf<FloatArray>()
        var offset = 0
        while (offset < pcm.size) {
            val end = if (pcm.size - offset <= maxSamples) pcm.size else quietestCut(pcm, offset, offset + maxSamples)
            out += FloatArray(end - offset) { pcm[offset + it] / 32768f }
            offset = end
        }
        return out
    }

    /** End of a piece starting at [start] whose hard limit is [limit]: the start of the quietest frame before it. */
    internal fun quietestCut(pcm: ShortArray, start: Int, limit: Int): Int {
        val frame = SILENCE_FRAME_SAMPLES
        val from = maxOf(start + frame, limit - SILENCE_SEARCH_SAMPLES)
        var best = limit
        var bestEnergy = Long.MAX_VALUE
        var at = limit - frame
        while (at >= from) {
            var e = 0L
            for (i in at until at + frame) {
                val s = pcm[i].toLong()
                e += s * s
            }
            if (e < bestEnergy) {
                bestEnergy = e
                best = at + frame / 2
            }
            at -= frame
        }
        return best
    }

    /** The samples of a PCM WAV of 16 kHz, mono, 16-bit. Throws [IllegalArgumentException] for anything else. */
    fun pcm16FromWav(bytes: ByteArray): ShortArray {
        require(bytes.size >= 12 && ascii(bytes, 0) == "RIFF" && ascii(bytes, 8) == "WAVE") { "not a RIFF/WAVE file" }
        var format = -1
        var channels = -1
        var rate = -1
        var bits = -1
        var i = 12
        while (i + 8 <= bytes.size) {
            val id = ascii(bytes, i)
            val size = ByteBuffer.wrap(bytes, i + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            require(size >= 0 && i + 8L + size <= bytes.size) { "chunk '$id' runs past the end of the file" }
            val body = i + 8
            if (id == "fmt ") {
                require(size >= 16) { "fmt chunk is $size bytes" }
                val fmt = ByteBuffer.wrap(bytes, body, 16).order(ByteOrder.LITTLE_ENDIAN)
                format = fmt.short.toInt() and 0xFFFF
                channels = fmt.short.toInt() and 0xFFFF
                rate = fmt.int
                fmt.int
                fmt.short
                bits = fmt.short.toInt() and 0xFFFF
            } else if (id == "data") {
                require(format >= 0) { "data chunk comes before the fmt chunk" }
                require(format == 1) { "audio format $format is not PCM" }
                require(channels == AudioMemoryHelper.CHANNELS) { "$channels channels, speech-in needs mono" }
                require(rate == AudioMemoryHelper.SAMPLE_RATE) { "$rate Hz, speech-in needs ${AudioMemoryHelper.SAMPLE_RATE} Hz" }
                require(bits == 16) { "$bits-bit samples, speech-in needs 16-bit" }
                require(size >= 2) { "no samples" }
                val samples = ShortArray(size / 2)
                ByteBuffer.wrap(bytes, body, samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                return samples
            }
            i = body + size + (size and 1)
        }
        throw IllegalArgumentException("no data chunk")
    }

    private val thought = Regex("(?s)<think>(.*?)</think>")

    /**
     * The transcript in [raw]. Thinking was asked off, so any thought text, or an unclosed `<think>`, means it
     * was not, and that throws [IllegalStateException] rather than passing the thought on. A blank transcript
     * throws [IllegalArgumentException].
     */
    fun transcript(raw: String): String {
        val thoughts = thought.findAll(raw).joinToString("") { it.groupValues[1] }.trim()
        check(thoughts.isEmpty()) { "The model thought (${thoughts.length} chars) although thinking was asked off." }
        val text = thought.replace(raw, "")
        check(!text.contains("<think>")) { "The model opened a thought although thinking was asked off." }
        check(!text.contains("</think>")) { "The transcript carries a thought marker; the daemon strips them with thinking off." }
        val out = text.trim()
        require(out.isNotEmpty()) { "No speech recognized." }
        return out
    }

    private fun ascii(bytes: ByteArray, at: Int): String = String(bytes, at, 4, Charsets.US_ASCII)
}
