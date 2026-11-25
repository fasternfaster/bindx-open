package org.bindx.sample.stt

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.AudioStreamEvent
import org.bindx.client.InferenceEvent
import org.bindx.client.ui.playground.DecodedWav
import org.bindx.client.ui.playground.PlaygroundAudioPlayerCard
import org.bindx.client.ui.playground.TtsAudioHelper
import org.bindx.client.ui.sample.SampleEngineStatusBar
import org.bindx.client.ui.sample.SampleTheme
import org.bindx.client.ui.sample.SampleTopBar
import org.bindx.client.ui.sample.nextEngineStatus
import org.bindx.client.ui.sample.rememberBindXConnection
import org.bindx.core.AudioChunk
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.common.audio.AudioDecoder
import org.bindx.runtime.common.audio.MicAudioRecorder
import org.bindx.runtime.common.ui.audio.AudioWaveformVisualizer
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

private enum class SttInputMode(val label: String, val icon: ImageVector) {
    BATCH("Batch", Icons.Default.Mic),
    FILE("File", Icons.Default.AudioFile),
    STREAM("Stream", Icons.Default.GraphicEq),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            SampleTheme {
                SampleSttScreen()
            }
        }
    }
}

@Composable
private fun SampleSttScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 1. Connect to BindX daemon requesting only the STT modality.
    val connection = rememberBindXConnection(requestedModalities = setOf(Modality.STT))
    val selectedModel = connection.selectedModel

    var inputMode by remember { mutableStateOf(SttInputMode.BATCH) }
    var isRecording by remember { mutableStateOf(false) }
    var isTranscribing by remember { mutableStateOf(false) }
    var liveRms by remember { mutableFloatStateOf(0f) }
    var statusHint by remember { mutableStateOf("Ready") }
    var engineStatus by remember { mutableStateOf<String?>(null) }
    var transcript by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var activeJob by remember { mutableStateOf<Job?>(null) }
    var audioFile by remember { mutableStateOf<File?>(null) }
    var decodedWav by remember { mutableStateOf<DecodedWav?>(null) }
    var replayKey by remember { mutableIntStateOf(0) }

    val micRecorder = remember { MicAudioRecorder() }
    var audioChunksFlow by remember { mutableStateOf(MutableSharedFlow<AudioChunk>(extraBufferCapacity = 64)) }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        if (!granted) {
            Toast.makeText(context, "Microphone permission is required.", Toast.LENGTH_SHORT).show()
        }
    }

    fun stopAll() {
        if (isRecording) {
            micRecorder.stopRecording()
            isRecording = false
        }
        activeJob?.cancel()
        activeJob = null
        isTranscribing = false
        engineStatus = null
        liveRms = 0f
    }

    DisposableEffect(Unit) {
        onDispose { stopAll() }
    }

    /**
     * Transcribes a single 16 kHz mono WAV buffer using BindXClient.streamEvents().
     * Large data URIs (>64 KB) are transparently sent via an ashmem pipe using TextPipeHelper.
     */
    fun transcribeWavBytes(wavBytes: ByteArray) {
        val client = connection.client ?: return
        val model = selectedModel ?: return
        if (wavBytes.isEmpty()) return

        activeJob?.cancel()
        errorMessage = null
        isTranscribing = true
        statusHint = "Transcribing…"

        activeJob = scope.launch(Dispatchers.IO) {
            val dataUri = AudioDecoder.encodeWavToDataUri(wavBytes)
            var request = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = dataUri,
                modality = Modality.STT,
                preferredModelId = model.id,
                executionMode = ExecutionMode.INTERACTIVE,
                textParams = TextGenerationParams(maxTokens = 1024),
            )
            if (dataUri.length > 64 * 1024) {
                request = TextPipeHelper.createPipedRequest(request)
            }

            val out = StringBuilder()
            client.streamEvents(request)
                .catch { e ->
                    withContext(Dispatchers.Main) {
                        errorMessage = "STT error: ${e.message}"
                        isTranscribing = false
                        engineStatus = null
                        statusHint = "Failed"
                    }
                }
                .collect { event ->
                    when (event) {
                        // Surface daemon lifecycle phases (loading weights, shaders, warmup, generating).
                        is InferenceEvent.StatusUpdate -> {
                            withContext(Dispatchers.Main) {
                                engineStatus = nextEngineStatus(
                                    engineStatus,
                                    event.statusCode,
                                    event.detailMessage,
                                    event.elapsedMillis,
                                )
                            }
                        }
                        is InferenceEvent.Token -> {
                            out.append(event.text)
                            withContext(Dispatchers.Main) { transcript = out.toString() }
                        }
                        is InferenceEvent.Complete -> {
                            withContext(Dispatchers.Main) {
                                isTranscribing = false
                                engineStatus = null
                                statusHint = "Complete"
                            }
                        }
                        is InferenceEvent.Error -> {
                            withContext(Dispatchers.Main) {
                                errorMessage = "STT error [${event.code}]: ${event.message}"
                                isTranscribing = false
                                engineStatus = null
                                statusHint = "Error"
                            }
                        }
                        else -> Unit
                    }
                }
            withContext(Dispatchers.Main) {
                isTranscribing = false
                engineStatus = null
            }
        }
    }

    /**
     * Decodes a picked audio file via AudioDecoder (in 30s chunks if long) and transcribes it.
     */
    fun transcribePickedFile(uri: Uri) {
        val client = connection.client ?: return
        val model = selectedModel ?: return

        stopAll()
        errorMessage = null
        transcript = ""
        isTranscribing = true
        statusHint = "Decoding audio file…"

        activeJob = scope.launch(Dispatchers.IO) {
            val meta = AudioDecoder.extractMetadata(context, uri)
            if (meta == null || meta.chunkCount <= 1) {
                val decoded = AudioDecoder.decodeAudioUri(context, uri, maxDurationMs = 30_000L)
                if (decoded == null || decoded.wavBytes.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        errorMessage = "Could not decode audio file."
                        isTranscribing = false
                        statusHint = "Failed"
                    }
                    return@launch
                }
                val cached = File(context.cacheDir, "sample_stt_file_${System.currentTimeMillis()}.wav")
                cached.writeBytes(decoded.wavBytes)
                withContext(Dispatchers.Main) {
                    audioFile = cached
                    decodedWav = TtsAudioHelper.decodeWav(decoded.wavBytes)
                    replayKey++
                }
                transcribeWavBytes(decoded.wavBytes)
                return@launch
            }

            // Long audio file: transcribe in 30-second chunks sequentially.
            val aggregated = StringBuilder()
            for (idx in 0 until meta.chunkCount) {
                withContext(Dispatchers.Main) {
                    statusHint = "Transcribing chunk ${idx + 1}/${meta.chunkCount}…"
                }
                val chunk = AudioDecoder.decodeAudioChunk(context, uri, idx * 30_000L, 30_000L)
                    ?: continue
                val dataUri = AudioDecoder.encodeWavToDataUri(chunk.wavBytes)
                var request = InferenceRequest(
                    requestId = UUID.randomUUID().toString(),
                    prompt = dataUri,
                    modality = Modality.STT,
                    preferredModelId = model.id,
                    executionMode = ExecutionMode.INTERACTIVE,
                    textParams = TextGenerationParams(maxTokens = 1024),
                )
                if (dataUri.length > 64 * 1024) {
                    request = TextPipeHelper.createPipedRequest(request)
                }
                val chunkText = StringBuilder()
                client.streamEvents(request)
                    .catch { e -> withContext(Dispatchers.Main) { errorMessage = e.message } }
                    .collect { ev ->
                        when (ev) {
                            is InferenceEvent.StatusUpdate -> {
                                withContext(Dispatchers.Main) {
                                    engineStatus = nextEngineStatus(
                                        engineStatus,
                                        ev.statusCode,
                                        ev.detailMessage,
                                        ev.elapsedMillis,
                                    )
                                }
                            }
                            is InferenceEvent.Token -> chunkText.append(ev.text)
                            else -> Unit
                        }
                    }
                val trimmed = chunkText.toString().trim()
                if (trimmed.isNotEmpty()) {
                    if (aggregated.isNotEmpty()) aggregated.append("\n\n")
                    aggregated.append(trimmed)
                    withContext(Dispatchers.Main) { transcript = aggregated.toString() }
                }
            }
            withContext(Dispatchers.Main) {
                isTranscribing = false
                engineStatus = null
                statusHint = "Complete (${meta.chunkCount} chunks)"
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) transcribePickedFile(uri)
    }

    fun startBatchRecording() {
        if (!hasMicPermission) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        stopAll()
        errorMessage = null
        transcript = ""
        isRecording = true
        statusHint = "Recording snippet…"

        val started = micRecorder.startRecording(
            scope = scope,
            onRms = { liveRms = it },
            onAutoStop = {
                scope.launch(Dispatchers.Main) {
                    if (isRecording) {
                        val wav = micRecorder.stopRecording()
                        isRecording = false
                        liveRms = 0f
                        val cached = File(context.cacheDir, "sample_stt_batch_${System.currentTimeMillis()}.wav")
                        cached.writeBytes(wav)
                        audioFile = cached
                        decodedWav = TtsAudioHelper.decodeWav(wav)
                        replayKey++
                        transcribeWavBytes(wav)
                    }
                }
            },
        )
        if (!started) {
            isRecording = false
            errorMessage = "Failed to initialize microphone."
        }
    }

    fun stopBatchAndTranscribe() {
        if (!isRecording) return
        val wav = micRecorder.stopRecording()
        isRecording = false
        liveRms = 0f
        val cached = File(context.cacheDir, "sample_stt_batch_${System.currentTimeMillis()}.wav")
        cached.writeBytes(wav)
        audioFile = cached
        decodedWav = TtsAudioHelper.decodeWav(wav)
        replayKey++
        transcribeWavBytes(wav)
    }

    /**
     * Streams live 16 kHz mono PCM chunks from MicAudioRecorder into BindXClient.streamAudioEvents().
     */
    fun startLiveStream() {
        if (!hasMicPermission) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val client = connection.client ?: return
        val model = selectedModel ?: return

        stopAll()
        errorMessage = null
        transcript = ""
        isRecording = true
        isTranscribing = true
        statusHint = "Streaming microphone…"

        val flow = MutableSharedFlow<AudioChunk>(extraBufferCapacity = 64)
        audioChunksFlow = flow
        var seq = 0L

        micRecorder.startRecording(
            scope = scope,
            onRms = { liveRms = it },
            onChunk = { pcm ->
                flow.tryEmit(AudioChunk(pcmData = pcm, sequenceNumber = seq++, isLast = false))
            },
        )

        activeJob = scope.launch(Dispatchers.IO) {
            var committed = ""
            val request = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = "",
                modality = Modality.STT,
                preferredModelId = model.id,
                executionMode = ExecutionMode.INTERACTIVE,
            )
            // 2. Stream AudioChunks over the daemon's shared audio ring buffer and collect live tokens.
            client.streamAudioEvents(flow, request)
                .catch { e ->
                    withContext(Dispatchers.Main) {
                        errorMessage = "Stream error: ${e.message}"
                        stopAll()
                    }
                }
                .collect { event ->
                    when (event) {
                        is AudioStreamEvent.Ready -> {
                            withContext(Dispatchers.Main) {
                                engineStatus = null
                                statusHint = "Listening…"
                            }
                        }
                        // Surface daemon lifecycle phases during live audio streaming.
                        is AudioStreamEvent.StatusUpdate -> {
                            withContext(Dispatchers.Main) {
                                engineStatus = nextEngineStatus(
                                    engineStatus,
                                    event.statusCode,
                                    event.detailMessage,
                                    event.elapsedMillis,
                                )
                            }
                        }
                        is AudioStreamEvent.PartialToken -> {
                            val partial = event.text.trim()
                            val combined = if (committed.isBlank()) partial else "$committed $partial"
                            withContext(Dispatchers.Main) {
                                transcript = combined
                                statusHint = "Transcribing…"
                            }
                        }
                        is AudioStreamEvent.FinalTranscript -> {
                            val seg = event.text.trim()
                            if (seg.isNotBlank()) {
                                committed = if (committed.isBlank()) seg else "$committed $seg"
                            }
                            withContext(Dispatchers.Main) {
                                transcript = committed
                                statusHint = "Complete"
                                stopAll()
                            }
                        }
                        is AudioStreamEvent.Error -> {
                            withContext(Dispatchers.Main) {
                                errorMessage = "Stream error [${event.code}]: ${event.message}"
                                stopAll()
                            }
                        }
                        else -> Unit
                    }
                }
        }
    }

    fun stopLiveStream() {
        if (!isRecording) return
        micRecorder.stopRecording()
        isRecording = false
        liveRms = 0f
        // Emit terminal chunk so the daemon flushes the final transcript.
        audioChunksFlow.tryEmit(AudioChunk(pcmData = ByteArray(0), sequenceNumber = Long.MAX_VALUE, isLast = true))
        statusHint = "Finalizing…"
    }

    Scaffold(
        topBar = {
            Column {
                SampleTopBar(
                    title = "Sample STT",
                    connection = connection,
                    modelBadge = { m -> m.sttMode.takeIf { it.isNotBlank() } },
                )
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
            // STT Input Mode Picker: Batch / File / Stream
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SttInputMode.entries.forEach { mode ->
                        val selected = inputMode == mode
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    stopAll()
                                    inputMode = mode
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = mode.icon,
                                    contentDescription = null,
                                    tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = mode.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            if (inputMode != SttInputMode.FILE) {
                AudioWaveformVisualizer(
                    rmsLevel = liveRms,
                    isActive = isRecording,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                )
            }

            // Primary action button for the active mode
            val ready = connection.client != null && selectedModel != null
            when (inputMode) {
                SttInputMode.BATCH -> Button(
                    onClick = { if (isRecording) stopBatchAndTranscribe() else startBatchRecording() },
                    enabled = ready && !isTranscribing,
                    colors = if (isRecording) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(if (isRecording) Icons.Default.Stop else Icons.Default.Mic, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (isRecording) "Stop & Transcribe" else "Record Snippet")
                }

                SttInputMode.FILE -> Button(
                    onClick = { filePicker.launch("audio/*") },
                    enabled = ready && !isTranscribing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.AudioFile, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (isTranscribing) "Transcribing…" else "Pick Audio File")
                }

                SttInputMode.STREAM -> Button(
                    onClick = { if (isRecording) stopLiveStream() else startLiveStream() },
                    enabled = ready,
                    colors = if (isRecording) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(if (isRecording) Icons.Default.Stop else Icons.Default.GraphicEq, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (isRecording) "Stop Stream" else "Start Live Stream")
                }
            }

            Text(
                text = "Status: $statusHint",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            errorMessage?.let { Text(it, color = Color(0xFFFCA5A5), fontSize = 12.sp) }

            val saved = audioFile
            if (saved != null && saved.exists()) {
                androidx.compose.runtime.key(replayKey) {
                    PlaygroundAudioPlayerCard(
                        audioFile = saved,
                        decodedWav = decodedWav,
                        caption = "Recorded / Picked Audio",
                    )
                }
            }

            // Transcript card
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Transcript",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Transcript", transcript))
                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                            },
                            enabled = transcript.isNotBlank(),
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(16.dp))
                        }
                        IconButton(
                            onClick = { transcript = "" },
                            enabled = transcript.isNotBlank(),
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = transcript.ifBlank { "Transcript will appear here…" },
                        fontSize = 14.sp,
                        color = if (transcript.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
