package org.bindx.core

import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.SharedMemory
import kotlinx.parcelize.Parceler
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.TypeParceler
import kotlinx.parcelize.WriteWith

/**
 * Thin IPC request envelope across AIDL Binder (IMG-01.2.3).
 * Modality-specific knobs live in nested [textParams] / [imageParams] bags — not mega-optionals here.
 * For payloads >800KB, prompt is sent via promptPipe (ParcelFileDescriptor pipe)
 * instead of Binder parcel to avoid TransactionTooLargeException.
 * When promptPipe is non-null, prompt field is cleared and receiver must read from pipe.
 * Images ride on [frameMemories] (one `SharedMemory`, `PROT_READ`, per image), not in the parcel bytes.
 * The list is ordered: index 0 is the first image the user attached. A vision-capable text model
 * sees all of them in one turn. An empty list means the turn has no image.
 * Build it with [FrameMemoryHelper.attachFrames]. At most [FrameMemoryHelper.MAX_FRAMES] images and
 * [FrameMemoryHelper.MAX_TOTAL_BYTES] bytes in all; the daemon refuses a request over either.
 * Each region is passed by file descriptor, so the Binder transaction limit does not apply to it.
 * The receiver owns the regions and closes every one of them when the turn ends.
 * For image turns (`TEXT_TO_IMAGE`), [frameMemories] holds exactly one source image and
 * [maskMemory] the inpaint mask (white = repaint, black = keep), both on Lane 3 in the same frame format.
 *
 * [allowWebApi] remains a placeholder; selective remote escalation is future work.
 *
 * [parentSessionId] and [branchId] are appended after [maxThoughtTokens].
 * A trunk leaves both null. A branch sends the forked-from session id and a stable branch id.
 *
 * [silent] is written after the lineage fields. An older parcel that stops before it reads false.
 * A silent turn evaluates and then restores the resident session cache.
 * A silent turn with [audioMemories] is an STT transcription: the selected text model hears the clips in a
 * throwaway session with thinking off (the daemon forces maxThoughtTokens to 0), commits nothing to the
 * resident session cache and writes no audit row; the app records the transcription.
 *
 * [historyInPrompt] is written last. A client sets it when [prompt] already carries the whole active
 * conversation (every earlier User and Assistant turn on the branch it is continuing, as Spoke Chat
 * does). The daemon then uses the prompt as sent and never rebuilds history from its audit log, so a
 * regenerated reply or a discarded branch cannot leak into the prefill. A client that sends only the
 * new message leaves it false and keeps the audit-log replay for its own session. An older parcel that
 * stops before it reads false.
 *
 * [audioMemories] is written after [historyInPrompt]. It carries the turn's spoken audio for a model that
 * hears (Gemma 4 speech-in): one `SharedMemory` per clip, 16 kHz mono float32, in the order spoken. It sits
 * beside [prompt] and [frameMemories] and replaces neither. Build it with [AudioMemoryHelper.attachAudio].
 * At most [AudioMemoryHelper.MAX_CLIPS] clips of [AudioMemoryHelper.MAX_CLIP_SECONDS] seconds each; the
 * daemon refuses a request over a limit, and refuses audio for a model that cannot hear. The receiver
 * closes every region when the turn ends. An older parcel that stops before it reads an empty list.
 *
 * [framesAreVideo] is written last. When true, [frameMemories] are the frames of one video clip, sampled
 * at [FrameMemoryHelper.VIDEO_FPS] frames per second in playback order, not separate images. A model with a
 * video path (LFM3-VL, LFM3-Omni) sees them as one clip with timestamps; any other model refuses the turn.
 * Build it with [FrameMemoryHelper.attachVideoFrames]: at most [FrameMemoryHelper.MAX_VIDEO_FRAMES] frames.
 * The prompt holds no marker for a video; the daemon places the clip before the text. An older parcel that
 * stops before it reads false.
 *
 * [acceleration] is written after [framesAreVideo]. Null (the default) keeps the model's saved acceleration
 * setting. One of [Acceleration.ALL] runs this turn on that profile instead: [Acceleration.AUTO] is the default
 * cascade, [Acceleration.GPU], [Acceleration.NPU] and [Acceleration.CPU] require that hardware. The daemon
 * refuses the turn when the model or device cannot run the profile, or when the turn ends up on other hardware;
 * it never falls back. Text models only: a TTS, STT or image request that sets it is refused. An older parcel
 * that stops before it reads null.
 *
 * [chatMessagesJson] and [toolsJson] are written last, in that order. Both are OpenAI chat-completion JSON.
 * [chatMessagesJson] is an array of role messages (system, user, assistant, tool). [toolsJson] is an array of
 * `{type:function, function:{name, description, parameters}}`. Null leaves the turn on the flattened prompt.
 * [CHAT_MESSAGES_IN_PROMPT] in [chatMessagesJson] means the messages array is the prompt body, used when that
 * array does not fit in the parcel. An older parcel that stops before either value reads null.
 *
 * [expectWarmMedia] is written last. When true, the client omitted earlier session images assuming they are
 * already resident in the session KV cache; if the session KV is missing or cold, the worker must fail fast
 * with [BindXError.ERROR_MEDIA_CACHE_MISS] (412) without generating tokens so the client can retry with full frames.
 * An older parcel that stops before it reads false.
 *
 * [modelConstraint] is written last (AST-05.1). Optional structured constraint descriptor for model selection;
 * null leaves selection on [preferredModelId] / [minTier] / user favorites. An older parcel that stops before it
 * reads null.
 */
@Parcelize
@TypeParceler<Boolean, OptionalBooleanParceler>()
data class InferenceRequest(
    val requestId: String,
    val prompt: String,
    val systemPrompt: String? = null,
    val modality: String = Modality.TEXT_LLM,
    val preferredModelId: String? = null,
    val minTier: String = ModelTier.NANO,
    val executionMode: String = ExecutionMode.INTERACTIVE,
    val allowWebApi: Boolean = true,
    val sessionId: String? = null,
    val promptPipe: ParcelFileDescriptor? = null,
    val frameMemories: List<SharedMemory> = emptyList(),
    val textParams: @WriteWith<NullableTextGenerationParamsParceler> TextGenerationParams? = null,
    val imageParams: @WriteWith<NullableImageGenerationParamsParceler> ImageGenerationParams? = null,
    val maskMemory: SharedMemory? = null,
    val maxThoughtTokens: Int? = null,
    val parentSessionId: String? = null,
    val branchId: String? = null,
    val silent: Boolean = false,
    val historyInPrompt: Boolean = false,
    val audioMemories: List<SharedMemory> = emptyList(),
    val framesAreVideo: Boolean = false,
    val acceleration: @WriteWith<OptionalStringParceler> String? = null,
    val chatMessagesJson: @WriteWith<OptionalStringParceler> String? = null,
    val toolsJson: @WriteWith<OptionalStringParceler> String? = null,
    val expectWarmMedia: Boolean = false,
    val modelConstraint: @WriteWith<OptionalModelConstraintParceler> ModelConstraint? = null,
) : Parcelable {
    /**
     * Preloads have no prompt, and silent voice detection/transcription turns (`silent && audioMemories.isNotEmpty()`)
     * skip Inspector rows. Every other turn — even when `silent = true` — writes an Inspector audit row so apps
     * cannot evade audit logging.
     */
    fun writesInspectorRow(): Boolean =
        executionMode != ExecutionMode.PRELOAD && !(silent && audioMemories.isNotEmpty())

    companion object {
        /**
         * [chatMessagesJson] is this value when the messages array rode in the prompt body
         * instead of the parcel.
         */
        const val CHAT_MESSAGES_IN_PROMPT = "\u0001"
    }
}

/** Per-request acceleration profiles for [InferenceRequest.acceleration]. */
object Acceleration {
    const val AUTO = "AUTO"
    const val GPU = "GPU"
    const val NPU = "NPU"
    const val CPU = "CPU"

    val ALL = listOf(AUTO, GPU, NPU, CPU)

    fun isKnown(profile: String): Boolean = profile in ALL
}

/** Nullable String with a length prefix. A parcel that ends before the value reads null. */
internal object OptionalStringParceler : Parceler<String?> {
    override fun create(parcel: Parcel): String? = readOptionalNullableString(parcel.dataAvail(), parcel::readString)

    override fun String?.write(parcel: Parcel, flags: Int) {
        parcel.writeString(this)
    }
}

internal fun readOptionalNullableString(dataAvail: Int, readString: () -> String?): String? {
    if (dataAvail < 4) return null
    return readString()
}

/**
 * Boolean as a 4-byte int. A parcel that ends before the value reads false.
 * Used so [InferenceRequest.silent] and [InferenceRequest.historyInPrompt] can be added at the end of an existing parcel.
 */
internal object OptionalBooleanParceler : Parceler<Boolean> {
    override fun create(parcel: Parcel): Boolean = readOptionalBoolean(parcel.dataAvail(), parcel::readInt)

    override fun Boolean.write(parcel: Parcel, flags: Int) {
        parcel.writeInt(if (this) 1 else 0)
    }
}

internal fun readOptionalBoolean(dataAvail: Int, readInt: () -> Int): Boolean {
    if (dataAvail < 4) return false
    return readInt() != 0
}

/** Nullable [ModelConstraint] with a 4-byte presence prefix. A parcel that ends before it reads null. */
internal object OptionalModelConstraintParceler : Parceler<ModelConstraint?> {
    @Suppress("DEPRECATION")
    override fun create(parcel: Parcel): ModelConstraint? =
        readOptionalModelConstraint(parcel.dataAvail(), parcel::readInt) {
            parcel.readParcelable(ModelConstraint::class.java.classLoader)!!
        }

    override fun ModelConstraint?.write(parcel: Parcel, flags: Int) {
        if (this == null) {
            parcel.writeInt(0)
        } else {
            parcel.writeInt(1)
            parcel.writeParcelable(this, flags)
        }
    }
}

internal inline fun readOptionalModelConstraint(
    dataAvail: Int,
    readInt: () -> Int,
    readConstraint: () -> ModelConstraint,
): ModelConstraint? {
    if (dataAvail < 4) return null
    return if (readInt() != 0) readConstraint() else null
}
