package org.bindx.sample.tts

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import org.bindx.client.InferenceEvent
import org.bindx.client.ui.playground.DecodedWav
import org.bindx.client.ui.playground.PlaygroundAudioPlayerCard
import org.bindx.client.ui.playground.StreamingBase64Decoder
import org.bindx.client.ui.playground.StreamingWavPlayer
import org.bindx.client.ui.playground.TtsAudioHelper
import org.bindx.client.ui.playground.TtsSamplePhraseChips
import org.bindx.client.ui.playground.TtsSamplePhrases
import org.bindx.client.ui.sample.SampleEngineStatusBar
import org.bindx.client.ui.sample.SampleTheme
import org.bindx.client.ui.sample.SampleTopBar
import org.bindx.client.ui.sample.nextEngineStatus
import org.bindx.client.ui.sample.rememberBindXConnection
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.runtime.common.audio.SpeechTextSanitizer
import org.bindx.runtime.common.audio.SpeechWords
import org.bindx.runtime.common.ui.TtsOptionsContent
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions
import org.bindx.runtime.common.ui.VoiceNames
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            SampleTheme {
                SampleTtsScreen()
            }
        }
    }
}

@Composable
private fun SampleTtsScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 1. Connect to BindX daemon requesting only the TTS modality.
    val connection = rememberBindXConnection(requestedModalities = setOf(Modality.TTS))
    val selectedModel = connection.selectedModel

    // Reuse shared sample phrases from :sdk-ui assets.
    val samplePhrases = remember { TtsSamplePhrases.load(context) }
    var selectedPhraseIndex by remember { mutableIntStateOf(0) }
    var promptText by remember { mutableStateOf(samplePhrases.firstOrNull().orEmpty()) }

    // Normalize discovered model voices using Model Manager's VoiceNames helper.
    val availableVoices = remember(selectedModel?.id, selectedModel?.voices) {
        val normalized = VoiceNames.normalizeAndGroup(selectedModel?.voices.orEmpty())
        normalized.ifEmpty { listOf("Default (US)") }
    }

    // Load & persist TTS normalization rules + selected voice per model via TtsOptionsPrefs.
    var ttsOptions by remember(selectedModel?.id, availableVoices) {
        val modelId = selectedModel?.id ?: "default"
        val preferred = TtsRuleOptions.preferredRules(selectedModel?.ttsRules.orEmpty())
        val loaded = TtsOptionsPrefs.load(context, modelId, preferred)
        val validVoice = availableVoices.firstOrNull { it.equals(loaded.voicePrompt, ignoreCase = true) }
            ?: availableVoices.first()
        mutableStateOf(loaded.copy(voicePrompt = validVoice))
    }

    // Apply Model Manager's speech text normalization rules before sending to the TTS engine.
    val normalizedText = remember(promptText, ttsOptions) {
        val raw = promptText.trim()
        if (!ttsOptions.hasActiveRules()) {
            raw
        } else {
            if (ttsOptions.acronyms) SpeechWords.ensure(context)
            SpeechTextSanitizer.sanitizeForSpeech(raw, ttsOptions)
        }
    }

    var activeJob by remember { mutableStateOf<Job?>(null) }
    var isSynthesizing by remember { mutableStateOf(false) }
    var engineStatus by remember { mutableStateOf<String?>(null) }
    var livePlayer by remember { mutableStateOf<StreamingWavPlayer?>(null) }
    var audioFile by remember { mutableStateOf<File?>(null) }
    var decodedWav by remember { mutableStateOf<DecodedWav?>(null) }
    var replayKey by remember { mutableIntStateOf(0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun stopAll() {
        activeJob?.cancel()
        activeJob = null
        livePlayer?.release()
        livePlayer = null
        isSynthesizing = false
        engineStatus = null
    }

    DisposableEffect(Unit) {
        onDispose { stopAll() }
    }

    fun speak() {
        val client = connection.client ?: return
        val model = selectedModel ?: return
        val textToSend = normalizedText.ifBlank { promptText.trim() }
        if (textToSend.isBlank() || isSynthesizing) return

        stopAll()
        audioFile?.delete()
        audioFile = null
        decodedWav = null
        errorMessage = null
        isSynthesizing = true

        activeJob = scope.launch {
            val player = StreamingWavPlayer()
            livePlayer = player
            val streamDecoder = StreamingBase64Decoder()
            val accumulatedBase64 = StringBuilder()

            try {
                // 2. Build a TTS InferenceRequest. The selected voice is passed in `systemPrompt`.
                val voicePrompt = ttsOptions.voicePrompt.takeIf { v ->
                    v.isNotBlank() &&
                        (!v.equals("Default (US)", ignoreCase = true) ||
                            model.voices.any { it.equals("Default (US)", ignoreCase = true) })
                }
                val request = InferenceRequest(
                    requestId = UUID.randomUUID().toString(),
                    prompt = textToSend,
                    systemPrompt = voicePrompt,
                    modality = Modality.TTS,
                    preferredModelId = model.id,
                    executionMode = ExecutionMode.INTERACTIVE,
                    textParams = TextGenerationParams(maxTokens = 2048),
                )

                // 3. Stream base64-encoded WAV chunks via BindXClient.streamEvents().
                //    Tokens are decoded incrementally and pushed to StreamingWavPlayer for low-latency audio.
                client.streamEvents(request)
                    .catch { e ->
                        player.release()
                        if (livePlayer === player) livePlayer = null
                        isSynthesizing = false
                        engineStatus = null
                        errorMessage = e.message ?: "Synthesis failed"
                    }
                    .collect { event ->
                        when (event) {
                            // Surface daemon lifecycle phases (loading weights, shaders, warmup, generating).
                            is InferenceEvent.StatusUpdate -> {
                                engineStatus = nextEngineStatus(
                                    engineStatus,
                                    event.statusCode,
                                    event.detailMessage,
                                    event.elapsedMillis,
                                )
                            }
                            is InferenceEvent.Token -> {
                                accumulatedBase64.append(event.text)
                                val pcmOrWav = streamDecoder.append(event.text)
                                if (pcmOrWav.isNotEmpty()) {
                                    player.push(pcmOrWav, scope)
                                }
                            }
                            is InferenceEvent.Complete -> {
                                isSynthesizing = false
                                engineStatus = null
                                val tail = streamDecoder.finish()
                                if (tail.isNotEmpty()) player.push(tail, scope)
                                player.endOfStream()
                                scope.launch {
                                    player.awaitDrained()
                                    if (livePlayer === player) {
                                        player.release()
                                        livePlayer = null
                                    }
                                }

                                // 4. Decode the complete WAV payload for replay/seeking in PlaygroundAudioPlayerCard.
                                val bytes = TtsAudioHelper.parseTtsPayload(accumulatedBase64.toString())
                                    ?.let(TtsAudioHelper::withConcreteWavSizes)
                                if (bytes != null && bytes.isNotEmpty()) {
                                    decodedWav = TtsAudioHelper.decodeWav(bytes)
                                    val out = File(context.cacheDir, "sample_tts_${System.currentTimeMillis()}.wav")
                                    out.writeBytes(bytes)
                                    audioFile = out
                                    replayKey++
                                } else {
                                    errorMessage = "No audio received from daemon."
                                }
                            }
                            is InferenceEvent.Error -> {
                                player.release()
                                if (livePlayer === player) livePlayer = null
                                isSynthesizing = false
                                engineStatus = null
                                errorMessage = "TTS error [${event.code}]: ${event.message}"
                            }
                            else -> Unit
                        }
                    }
            } finally {
                engineStatus = null
                isSynthesizing = false
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                SampleTopBar(title = "Sample TTS", connection = connection)
                SampleEngineStatusBar(engineStatus)
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScrollWithIndicator(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Sample phrase selector chips
            TtsSamplePhraseChips(
                count = samplePhrases.size,
                selectedIndex = selectedPhraseIndex,
                onClick = { idx ->
                    selectedPhraseIndex = idx
                    promptText = samplePhrases[idx]
                },
            )

            OutlinedTextField(
                value = promptText,
                onValueChange = {
                    promptText = it
                    selectedPhraseIndex = TtsSamplePhrases.indexOf(samplePhrases, it)
                },
                label = { Text("Text to speak") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )

            // Non-Editable Text Block: Always displays the exact text sent directly to the TTS model
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val hasActiveRules = ttsOptions.hasActiveRules()
                val label = if (!hasActiveRules) {
                    "Text Sent to TTS Engine (Raw Prompt • Zero Sanitizing)"
                } else {
                    "Text Sent to TTS Engine (${ttsOptions.preset} Rules Applied)"
                }
                Text(
                    text = label,
                    color = if (!hasActiveRules) Color(0xFF64B5F6) else Color(0xFF10B981),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF161616),
                    border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = normalizedText.ifBlank { "(empty prompt)" },
                        color = Color(0xFFDDDDDD),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            // Reuse Model Manager's voice picker & text normalization options UI
            TtsOptionsContent(
                options = ttsOptions,
                onOptionsChanged = { updated ->
                    ttsOptions = updated
                    selectedModel?.id?.let { TtsOptionsPrefs.save(context, it, updated) }
                },
                availableVoicePrompts = availableVoices,
                showVoice = true,
            )

            Row(modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { if (isSynthesizing) stopAll() else speak() },
                    enabled = isSynthesizing || (connection.client != null && selectedModel != null && promptText.isNotBlank()),
                    colors = if (isSynthesizing) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = if (isSynthesizing) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSynthesizing) "Stop" else "Speak")
                }
            }

            errorMessage?.let { Text(it, color = Color(0xFFFCA5A5), fontSize = 12.sp) }

            // Saved WAV replay card reused from Model Manager
            val saved = audioFile
            if (saved != null && saved.exists()) {
                key(replayKey) {
                    PlaygroundAudioPlayerCard(
                        audioFile = saved,
                        decodedWav = decodedWav,
                        autoPlay = false,
                        livePlaying = livePlayer != null,
                        onStopLive = {
                            livePlayer?.release()
                            livePlayer = null
                        },
                    )
                }
            }
        }
    }
}
