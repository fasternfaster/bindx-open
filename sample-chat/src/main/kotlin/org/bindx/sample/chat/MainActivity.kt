package org.bindx.sample.chat

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.client.ui.sample.SampleEngineStatusBar
import org.bindx.client.ui.sample.SampleTheme
import org.bindx.client.ui.sample.SampleTopBar
import org.bindx.client.ui.sample.nextEngineStatus
import org.bindx.client.ui.sample.rememberBindXConnection
import org.bindx.core.ExecutionMode
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.runtime.common.frame.ImageFrameLoader
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator

private data class ChatTurn(
    val role: String,
    val text: String,
    val imageCount: Int = 0,
    val isSummary: Boolean = false,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            SampleTheme {
                SampleChatScreen()
            }
        }
    }
}

@Composable
private fun SampleChatScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 1. Connect to BindX daemon declaring TEXT_LLM and VISION modalities upfront (SEC-03).
    //    Discover both TEXT_LLM and VISION models so multimodal models appear in the picker.
    val connection = rememberBindXConnection(
        requestedModalities = setOf(Modality.TEXT_LLM, Modality.VISION),
        discoveryModalities = listOf(Modality.TEXT_LLM, Modality.VISION),
    )

    // In-memory-only conversation state (no database or persisted history).
    val messages = remember { mutableStateListOf<ChatTurn>() }
    val attachedUris = remember { mutableStateListOf<Uri>() }
    var inputText by remember { mutableStateOf("") }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var isRunning by remember { mutableStateOf(false) }
    var isCompacting by remember { mutableStateOf(false) }
    var engineStatus by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // 2. Mint a client session ID so the daemon can reuse the KV cache across turns.
    //    Resetting this ID starts a fresh KV session (used on Clear and after Compact).
    var sessionId by remember { mutableStateOf(BindXClient.newSessionId()) }

    // Context gauge state: updated live from InferenceEvent.ContextTokens.
    var usedContextTokens by remember { mutableIntStateOf(0) }
    val selectedModel = connection.selectedModel
    val maxContextTokens = (selectedModel?.loadedContextWindow?.takeIf { it > 0 }
        ?: selectedModel?.contextWindow
        ?: 0)

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    // System photo picker for attaching up to FrameMemoryHelper.MAX_FRAMES images per turn.
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents(),
    ) { uris ->
        for (uri in uris) {
            if (attachedUris.size < FrameMemoryHelper.MAX_FRAMES && uri !in attachedUris) {
                attachedUris.add(uri)
            }
        }
    }

    fun clearChat() {
        activeJob?.cancel()
        activeJob = null
        isRunning = false
        isCompacting = false
        engineStatus = null
        messages.clear()
        attachedUris.clear()
        usedContextTokens = 0
        errorMessage = null
        // Mint a fresh session ID so the daemon drops the previous KV cache.
        sessionId = BindXClient.newSessionId()
    }

    fun sendTurn() {
        val client = connection.client ?: return
        val model = selectedModel ?: return
        val prompt = inputText.trim()
        val uris = attachedUris.toList()
        if ((prompt.isEmpty() && uris.isEmpty()) || isRunning) return

        errorMessage = null
        inputText = ""
        attachedUris.clear()
        isRunning = true

        val effectivePrompt = prompt.ifEmpty { "Describe the attached image(s)." }
        messages.add(ChatTurn(role = "User", text = effectivePrompt, imageCount = uris.size))
        val assistantIdx = messages.size
        messages.add(ChatTurn(role = "Assistant", text = ""))

        activeJob = scope.launch {
            try {
                // 3. Build the base InferenceRequest. Use Modality.VISION when images are attached.
                val baseRequest = InferenceRequest(
                    requestId = UUID.randomUUID().toString(),
                    sessionId = sessionId,
                    prompt = effectivePrompt,
                    modality = if (uris.isNotEmpty()) Modality.VISION else Modality.TEXT_LLM,
                    preferredModelId = model.id,
                    executionMode = ExecutionMode.INTERACTIVE,
                    textParams = TextGenerationParams(maxTokens = 1024),
                )

                // 4. If images are attached, decode & downscale them on IO and attach them via
                //    FrameMemoryHelper.attachFrames() (shared ashmem). BindXClient.streamEvents() closes them.
                val request = if (uris.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        val maxEdge = model.maxImageEdge.takeIf { it > 0 } ?: 1024
                        val frames = uris.map { uri ->
                            ImageFrameLoader.load(context, uri, maxEdge = maxEdge).toFrameInput()
                        }
                        FrameMemoryHelper.attachFrames(baseRequest, frames)
                    }
                } else {
                    baseRequest
                }

                // 5. Stream tokens and context-gauge updates via BindXClient.streamEvents().
                //    Cancelling this coroutine cancels the Flow and calls service.cancelInference().
                val reply = StringBuilder()
                client.streamEvents(request)
                    .catch { e -> errorMessage = e.message ?: "Inference failed" }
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
                                reply.append(event.text)
                                messages[assistantIdx] = ChatTurn(role = "Assistant", text = reply.toString())
                            }
                            is InferenceEvent.ContextTokens -> {
                                usedContextTokens = event.contextTokens
                            }
                            is InferenceEvent.Complete -> {
                                if (usedContextTokens == 0) {
                                    usedContextTokens = event.promptTokens + event.completionTokens
                                }
                            }
                            is InferenceEvent.Error -> {
                                errorMessage = "Error [${event.code}]: ${event.message}"
                            }
                            else -> Unit
                        }
                    }
            } finally {
                if (activeJob == coroutineContext[Job]) {
                    activeJob = null
                    isRunning = false
                    engineStatus = null
                }
            }
        }
    }

    fun compactContext() {
        val client = connection.client ?: return
        val model = selectedModel ?: return
        if (messages.isEmpty() || isRunning) return

        isRunning = true
        isCompacting = true
        errorMessage = null

        // Build a single summarization prompt from the current in-memory transcript.
        val transcript = messages.joinToString("\n\n") { "${it.role}: ${it.text}" }
        val summarizePrompt =
            "Summarize the conversation below into a concise memory anchor so we can continue " +
                "with a fresh context window. Preserve key facts, decisions, and open questions.\n\n$transcript"

        activeJob = scope.launch {
            try {
                val summary = StringBuilder()
                // Run summarization on a separate one-shot session ID so it doesn't pollute the old KV state.
                val request = InferenceRequest(
                    requestId = UUID.randomUUID().toString(),
                    sessionId = BindXClient.newSessionId(),
                    prompt = summarizePrompt,
                    modality = Modality.TEXT_LLM,
                    preferredModelId = model.id,
                    executionMode = ExecutionMode.INTERACTIVE,
                    textParams = TextGenerationParams(maxTokens = 512),
                )
                client.streamEvents(request)
                    .catch { e ->
                        errorMessage = "Compaction failed: ${e.message}"
                        isCompacting = false
                    }
                    .collect { event ->
                        when (event) {
                            is InferenceEvent.StatusUpdate -> {
                                engineStatus = nextEngineStatus(
                                    engineStatus,
                                    event.statusCode,
                                    event.detailMessage,
                                    event.elapsedMillis,
                                )
                            }
                            is InferenceEvent.Token -> summary.append(event.text)
                            is InferenceEvent.Complete -> {
                                // Replace the transcript with the single compacted anchor and reset sessionId.
                                messages.clear()
                                messages.add(
                                    ChatTurn(
                                        role = "Context Summary",
                                        text = summary.toString().trim(),
                                        isSummary = true,
                                    ),
                                )
                                sessionId = BindXClient.newSessionId()
                                usedContextTokens = event.completionTokens
                                isCompacting = false
                            }
                            is InferenceEvent.Error -> {
                                errorMessage = "Compaction error: ${event.message}"
                                isCompacting = false
                            }
                            else -> Unit
                        }
                    }
            } finally {
                isCompacting = false
                if (activeJob == coroutineContext[Job]) {
                    activeJob = null
                    isRunning = false
                    engineStatus = null
                }
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                SampleTopBar(
                    title = "Sample Chat",
                    connection = connection,
                    modelBadge = { m ->
                        val isVision = m.modality.equals(Modality.VISION, true) ||
                            m.modalitiesCsv.contains(Modality.VISION, ignoreCase = true)
                        if (isVision) "Vision" else null
                    },
                    trailingActions = {
                        IconButton(onClick = ::clearChat, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Clear chat", modifier = Modifier.size(18.dp))
                        }
                    },
                )
                // Simple Context Gauge + Compact button
                Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val ratio = if (maxContextTokens > 0) {
                                (usedContextTokens.toFloat() / maxContextTokens).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                            LinearProgressIndicator(
                                progress = { ratio },
                                modifier = Modifier.fillMaxWidth().height(6.dp),
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (maxContextTokens > 0) {
                                    "Context: $usedContextTokens / $maxContextTokens tok"
                                } else {
                                    "Context: $usedContextTokens tok"
                                },
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = ::compactContext,
                            enabled = !isRunning && messages.isNotEmpty() && selectedModel != null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (isCompacting) "Compacting…" else "Compact", fontSize = 12.sp)
                        }
                    }
                }
                SampleEngineStatusBar(engineStatus)
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(8.dp),
                ) {
                    if (attachedUris.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(bottom = 6.dp),
                        ) {
                            items(attachedUris.indices.toList()) { idx ->
                                AssistChip(
                                    onClick = { attachedUris.removeAt(idx) },
                                    label = { Text("Image ${idx + 1}", fontSize = 11.sp) },
                                    trailingIcon = {
                                        Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(14.dp))
                                    },
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { imagePicker.launch("image/*") },
                            enabled = !isRunning && attachedUris.size < FrameMemoryHelper.MAX_FRAMES,
                        ) {
                            Icon(Icons.Default.AttachFile, contentDescription = "Attach image")
                        }
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            placeholder = { Text("Message…", fontSize = 14.sp) },
                            maxLines = 4,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        IconButton(
                            onClick = {
                                if (isRunning) {
                                    activeJob?.cancel()
                                    activeJob = null
                                    isRunning = false
                                    engineStatus = null
                                } else {
                                    sendTurn()
                                }
                            },
                            enabled = isRunning || (connection.client != null && selectedModel != null &&
                                (inputText.isNotBlank() || attachedUris.isNotEmpty())),
                        ) {
                            Icon(
                                imageVector = if (isRunning) Icons.Default.Stop else Icons.AutoMirrored.Filled.Send,
                                contentDescription = if (isRunning) "Stop" else "Send",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            errorMessage?.let { err ->
                Text(
                    text = err,
                    color = Color(0xFFFCA5A5),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().lazyScrollPositionIndicator(listState),
            ) {
                items(messages) { turn ->
                    val bg = when {
                        turn.isSummary -> Color(0xFF1E293B)
                        turn.role == "User" -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = bg,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = if (turn.imageCount > 0) "${turn.role} (${turn.imageCount} img)" else turn.role,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(text = turn.text.ifEmpty { "…" }, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
}
