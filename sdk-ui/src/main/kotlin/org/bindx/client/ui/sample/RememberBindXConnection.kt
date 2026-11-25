package org.bindx.client.ui.sample

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.client.DiscoveredModel

/**
 * Reactive connection & model-discovery state for a BindX sample spoke app.
 *
 * Holds the live [BindXClient] handle, the discovered [models] matching the app's modality,
 * the currently selected [selectedModel], and any connection [error] message.
 */
@Stable
class BindXConnectionState(
    val isRuntimeInstalled: Boolean,
    private val discoveryModalities: List<String>,
    private val scope: CoroutineScope,
) {
    var client by mutableStateOf<BindXClient?>(null)
        internal set

    var models by mutableStateOf<List<DiscoveredModel>>(emptyList())
        internal set

    var selectedModel by mutableStateOf<DiscoveredModel?>(null)

    var error by mutableStateOf<String?>(null)
        internal set

    var isConnecting by mutableStateOf(true)
        internal set

    /**
     * Queries the BindX daemon on [Dispatchers.IO] for all installed/accessible models across
     * [discoveryModalities], deduplicates by [DiscoveredModel.id], and preserves the current
     * selection when possible (or picks the user's favorite / first available model).
     */
    fun refreshModels() {
        val activeClient = client ?: return
        scope.launch {
            val discovered = withContext(Dispatchers.IO) {
                discoveryModalities
                    .flatMap { modality -> activeClient.getAvailableModels(modality) }
                    .distinctBy { it.id }
            }
            models = discovered
            val currentId = selectedModel?.id
            selectedModel = discovered.firstOrNull { it.id == currentId }
                ?: discovered.firstOrNull { it.favoriteModalities.isNotBlank() }
                ?: discovered.firstOrNull()
        }
    }
}

/**
 * Connects to the on-device BindX Model Binder daemon for the lifetime of this composable.
 *
 * SDK integration lifecycle:
 * 1. Declare upfront which modalities this app will use via [requestedModalities] (SEC-03).
 * 2. Call [BindXClient.connect] once; the SDK handles `bindService`, session registration, and
 *    automatic reconnection if the daemon restarts.
 * 3. Inside `onReady`, query [BindXClient.getAvailableModels] to populate the model picker.
 * 4. Call `connection.unbind()` in `onDispose` so the service binding never leaks.
 */
@Composable
fun rememberBindXConnection(
    requestedModalities: Set<String>,
    discoveryModalities: List<String> = requestedModalities.toList(),
): BindXConnectionState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember(requestedModalities, discoveryModalities) {
        BindXConnectionState(
            isRuntimeInstalled = BindXClient.isInstalled(context),
            discoveryModalities = discoveryModalities,
            scope = scope,
        )
    }

    DisposableEffect(context, requestedModalities) {
        if (!state.isRuntimeInstalled) {
            state.isConnecting = false
            state.error = "BindX Runtime is not installed."
            return@DisposableEffect onDispose {}
        }

        // Bind to the BindX daemon and register the modalities this spoke app needs.
        val connection = BindXClient.connect(
            context = context,
            requestedModalities = requestedModalities,
            onReady = { readyClient ->
                state.client = readyClient
                state.isConnecting = false
                state.error = null
                state.refreshModels()
            },
            onError = { err ->
                state.client = null
                state.isConnecting = false
                state.error = err.message ?: "Disconnected from BindX daemon."
            },
        )

        onDispose {
            // Always unbind when the UI leaves composition.
            (connection as? BindXClient.Companion.ReconnectingServiceConnection)?.unbind()
            state.client = null
        }
    }

    return state
}
