package org.bindx.sample.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.InferenceEvent
import org.bindx.client.ui.playground.ImagePlaygroundDefaults
import org.bindx.client.ui.sample.SampleEngineStatusBar
import org.bindx.client.ui.sample.SampleTheme
import org.bindx.client.ui.sample.SampleTopBar
import org.bindx.client.ui.sample.nextEngineStatus
import org.bindx.client.ui.sample.rememberBindXConnection
import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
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
                SampleImageScreen()
            }
        }
    }
}

@Composable
private fun SampleImageScreen() {
    val scope = rememberCoroutineScope()

    // 1. Connect to BindX daemon requesting only the TEXT_TO_IMAGE modality.
    val connection = rememberBindXConnection(requestedModalities = setOf(Modality.TEXT_TO_IMAGE))
    val selectedModel = connection.selectedModel

    var prompt by remember { mutableStateOf(ImagePlaygroundDefaults.SAMPLE_PROMPTS.first()) }
    var negativePrompt by remember { mutableStateOf(ImagePlaygroundDefaults.DEFAULT_NEGATIVE_PROMPT) }
    var steps by remember { mutableFloatStateOf(ImagePlaygroundDefaults.DEFAULT_STEPS.toFloat()) }
    var cfgScale by remember { mutableFloatStateOf(ImagePlaygroundDefaults.DEFAULT_CFG) }
    var seedText by remember { mutableStateOf("") }

    // Apply model-specific defaults (e.g., 1 step for SDXS/Turbo, 4 for LCM, 15 for SD1.5).
    LaunchedEffect(selectedModel?.id) {
        if (selectedModel != null) {
            steps = ImagePlaygroundDefaults.defaultStepsForModel(selectedModel.id, selectedModel.displayName).toFloat()
            cfgScale = ImagePlaygroundDefaults.defaultCfgForModel(selectedModel.id, selectedModel.displayName)
        }
    }

    var activeJob by remember { mutableStateOf<Job?>(null) }
    var isGenerating by remember { mutableStateOf(false) }
    var progressFraction by remember { mutableFloatStateOf(0f) }
    var statusHint by remember { mutableStateOf("Ready") }
    var engineStatus by remember { mutableStateOf<String?>(null) }
    var specsLine by remember { mutableStateOf<String?>(null) }
    var displayBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { activeJob?.cancel() }
    }

    fun generate() {
        val client = connection.client ?: return
        val model = selectedModel ?: return
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty() || isGenerating) return

        errorMessage = null
        specsLine = null
        progressFraction = 0f
        isGenerating = true
        statusHint = "Submitting request…"

        val seed = seedText.trim().toLongOrNull() ?: ImagePlaygroundDefaults.DEFAULT_SEED
        val params = ImagePlaygroundDefaults.buildRequestParams(
            steps = steps.roundToInt(),
            cfgScale = cfgScale,
            seed = seed,
            negativePrompt = negativePrompt,
        )

        activeJob = scope.launch {
            val t0 = System.currentTimeMillis()
            try {
                // 2. Call BindXClient.generateImage() convenience API.
                //    It streams StatusUpdate, DiffusionStep, PreviewFrame, ImageReady, and Complete.
                client.generateImage(
                    prompt = cleanPrompt,
                    preferredModelId = model.id,
                    imageParams = params,
                    allowWebApi = false,
                )
                    .catch { e ->
                        isGenerating = false
                        engineStatus = null
                        statusHint = "Failed"
                        errorMessage = "Image generation failed: ${e.message}"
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
                                statusHint = when (event.statusCode) {
                                    InferenceStatus.LOADING_WEIGHTS -> "Loading diffusion weights…"
                                    InferenceStatus.COMPILING_SHADERS -> "Compiling NPU/GPU graph…"
                                    InferenceStatus.WARMING_UP -> "Warming up…"
                                    InferenceStatus.GENERATING, InferenceStatus.WORKER_ALIVE -> "Denoising…"
                                    else -> "Processing…"
                                }
                            }
                            is InferenceEvent.DiffusionStep -> {
                                val p = event.progress
                                progressFraction = (p.percent / 100f).coerceIn(0f, 1f)
                                statusHint = "Step ${p.step}/${p.totalSteps} (${p.percent}%)"
                            }
                            is InferenceEvent.PreviewFrame -> {
                                // Decode intermediate denoising preview off the main thread.
                                val bmp = withContext(Dispatchers.Default) {
                                    BitmapFactory.decodeByteArray(event.preview.bytes, 0, event.preview.bytes.size)
                                }
                                if (bmp != null) displayBitmap = bmp
                            }
                            is InferenceEvent.ImageReady -> {
                                // 3. Import bytes and close the ParcelFileDescriptor via ImagePlaygroundDefaults.
                                val elapsedMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                                val bytes = withContext(Dispatchers.IO) {
                                    ImagePlaygroundDefaults.importGeneratedImageBytes(event.image)
                                }
                                if (bytes != null) {
                                    val bmp = withContext(Dispatchers.Default) {
                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                    }
                                    if (bmp != null) {
                                        displayBitmap = bmp
                                        specsLine = ImagePlaygroundDefaults.formatSpecsLine(
                                            width = event.image.width.takeIf { it > 0 } ?: bmp.width,
                                            height = event.image.height.takeIf { it > 0 } ?: bmp.height,
                                            byteSize = bytes.size.toLong(),
                                            durationMs = elapsedMs,
                                            mimeType = event.image.mimeType,
                                        )
                                    }
                                }
                            }
                            is InferenceEvent.Complete -> {
                                isGenerating = false
                                engineStatus = null
                                progressFraction = 1f
                                statusHint = "Complete"
                            }
                            is InferenceEvent.Error -> {
                                isGenerating = false
                                engineStatus = null
                                statusHint = "Error"
                                errorMessage = "Image error [${event.code}]: ${event.message}"
                            }
                            else -> Unit
                        }
                    }
            } finally {
                engineStatus = null
                isGenerating = false
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                SampleTopBar(title = "Sample Image Gen", connection = connection)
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
            // Sample prompt chips from ImagePlaygroundDefaults
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(ImagePlaygroundDefaults.SAMPLE_PROMPTS) { idx, sample ->
                    FilterChip(
                        selected = prompt == sample,
                        onClick = { prompt = sample },
                        label = { Text("Sample ${idx + 1}", fontSize = 11.sp) },
                    )
                }
            }

            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                label = { Text("Prompt") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = negativePrompt,
                onValueChange = { negativePrompt = it },
                label = { Text("Negative prompt") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Steps: ${steps.roundToInt()}", fontSize = 12.sp)
                    Slider(
                        value = steps,
                        onValueChange = { steps = it },
                        valueRange = 1f..50f,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("CFG: ${String.format(java.util.Locale.US, "%.1f", cfgScale)}", fontSize = 12.sp)
                    Slider(
                        value = cfgScale,
                        onValueChange = { cfgScale = it },
                        valueRange = 1f..15f,
                    )
                }
            }

            OutlinedTextField(
                value = seedText,
                onValueChange = { seedText = it.filter { ch -> ch.isDigit() || ch == '-' } },
                label = { Text("Seed (blank = random)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = {
                    if (isGenerating) {
                        activeJob?.cancel()
                        isGenerating = false
                        engineStatus = null
                        statusHint = "Cancelled"
                    } else {
                        generate()
                    }
                },
                enabled = isGenerating || (connection.client != null && selectedModel != null && prompt.isNotBlank()),
                colors = if (isGenerating) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(if (isGenerating) Icons.Default.Stop else Icons.Default.AutoAwesome, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(if (isGenerating) "Cancel" else "Generate Image")
            }

            if (isGenerating) {
                LinearProgressIndicator(
                    progress = { progressFraction },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                )
            }
            Text(
                text = specsLine ?: statusHint,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            errorMessage?.let { Text(it, color = Color(0xFFFCA5A5), fontSize = 12.sp) }

            val bmp = displayBitmap
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
            ) {
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Generated image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text("Generated image appears here", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
