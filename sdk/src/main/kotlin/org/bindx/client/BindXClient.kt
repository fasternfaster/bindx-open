package org.bindx.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import org.bindx.core.BindXError
import org.bindx.core.ExecutionMode
import org.bindx.core.IBindXService
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.ModelTier
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONArray
import java.util.UUID

/**
 * Discovered model metadata returned by BindX Model Binder daemon.
 */
data class DiscoveredModel(
    val id: String,
    val displayName: String,
    val modality: String,
    val tier: String,
    val sizeBytes: Long,
    val isResident: Boolean
)

/**
 * High-level Kotlin Flow client for the BindX Model Binder on-device daemon.
 *
 * Provides lifecycle management, automatic cancellation handling on flow collection stop,
 * frictionless consent redirection, and Play Store installation discovery.
 */
class BindXClient private constructor(
    private val context: Context,
    private val service: IBindXService
) {

    val serviceVersion: Int
        get() = try {
            service.serviceVersion
        } catch (e: Exception) {
            -1
        }

    fun hasCapability(modality: String, minTier: String = ModelTier.NANO): Boolean {
        return try {
            service.hasCapability(modality, minTier)
        } catch (e: Exception) {
            false
        }
    }

    fun getAvailableModelsJson(modality: String = Modality.TEXT_LLM): String {
        return try {
            service.getAvailableModelsJson(modality)
        } catch (e: Exception) {
            "[]"
        }
    }

    /**
     * Primary API: Stream token strings directly using Kotlin Coroutines Flow.
     */
    fun prompt(
        text: String,
        systemPrompt: String? = null,
        modality: String = Modality.TEXT_LLM,
        minTier: String = ModelTier.NANO,
        allowCloudFallback: Boolean = false,
        temperature: Float = 0.7f,
        maxTokens: Int = 1024,
        preferredModelId: String? = null,
        sessionId: String? = null
    ): Flow<String> = callbackFlow {
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            prompt = text,
            systemPrompt = systemPrompt,
            modality = modality,
            minTier = minTier,
            preferredModelId = preferredModelId,
            executionMode = ExecutionMode.INTERACTIVE,
            temperature = temperature,
            maxTokens = maxTokens,
            allowCloudFallback = allowCloudFallback
        )

        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String) {}

            override fun onToken(token: String) {
                trySend(token)
            }

            override fun onComplete(finishReason: String, promptTokens: Int, completionTokens: Int) {
                close()
            }

            override fun onError(errorCode: Int, errorMessage: String) {
                close(BindXException(errorCode, errorMessage))
            }

            override fun onConsentRequired(consentIntent: Intent) {
                consentIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(consentIntent)
            }
        }

        try {
            service.streamInference(request, callback)
        } catch (e: Exception) {
            close(e)
        }

        awaitClose {
            try {
                service.cancelInference(request.requestId)
            } catch (_: Exception) {}
        }
    }

    /**
     * Persist a client-side audit row on BindX (does not run inference).
     */
    fun recordSpokeAudit(
        prompt: String,
        responseText: String,
        modality: String = Modality.STT,
        sessionId: String? = null,
        routeUsed: String = "Platform SpeechRecognizer",
        durationMs: Long = 0L,
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        timestampMs: Long = 0L,
        systemPrompt: String? = null
    ) {
        val request = InferenceRequest(
            requestId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            prompt = prompt,
            systemPrompt = systemPrompt,
            modality = modality
        )
        try {
            service.recordSpokeAudit(
                request,
                responseText,
                routeUsed,
                durationMs,
                promptTokens,
                completionTokens,
                timestampMs
            )
        } catch (e: Exception) {
            if (prompt.startsWith("data:audio", ignoreCase = true)) {
                try {
                    val slim = request.copy(prompt = "")
                    service.recordSpokeAudit(
                        slim,
                        responseText,
                        routeUsed,
                        durationMs,
                        promptTokens,
                        completionTokens,
                        timestampMs
                    )
                } catch (retry: Exception) {
                    android.util.Log.w("BindXClient", "recordSpokeAudit failed: ")
                }
            } else {
                android.util.Log.w("BindXClient", "recordSpokeAudit failed: ")
            }
        }
    }

    /**
     * Advanced API: Stream full lifecycle events including routing, consent intents, tokens, and metrics.
     */
    fun streamEvents(request: InferenceRequest): Flow<InferenceEvent> = callbackFlow {
        val callback = object : IInferenceCallback.Stub() {
            override fun onRoutingDecided(route: String) {
                trySend(InferenceEvent.Routing(route))
            }

            override fun onToken(token: String) {
                trySend(InferenceEvent.Token(token))
            }

            override fun onComplete(finishReason: String, promptTokens: Int, completionTokens: Int) {
                trySend(InferenceEvent.Complete(finishReason, promptTokens, completionTokens))
                close()
            }

            override fun onError(errorCode: Int, errorMessage: String) {
                trySend(InferenceEvent.Error(errorCode, errorMessage))
                close(BindXException(errorCode, errorMessage))
            }

            override fun onConsentRequired(consentIntent: Intent) {
                try {
                    consentIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(consentIntent)
                } catch (_: Exception) {}
                trySend(InferenceEvent.ConsentRequired(consentIntent))
            }
        }

        try {
            service.streamInference(request, callback)
        } catch (e: Exception) {
            close(e)
        }

        awaitClose {
            try {
                service.cancelInference(request.requestId)
            } catch (_: Exception) {}
        }
    }

    fun getAvailableModels(modality: String = Modality.TEXT_LLM): List<DiscoveredModel> {
        val jsonStr = try {
            service.getAvailableModelsJson(modality)
        } catch (_: Exception) {
            "[]"
        }
        val result = mutableListOf<DiscoveredModel>()
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                result.add(
                    DiscoveredModel(
                        id = obj.getString("id"),
                        displayName = obj.getString("displayName"),
                        modality = obj.getString("modality"),
                        tier = obj.getString("tier"),
                        sizeBytes = obj.optLong("sizeBytes", 0L),
                        isResident = obj.optBoolean("isResident", false)
                    )
                )
            }
        } catch (_: Exception) {}
        return result
    }

    companion object {
        const val BINDX_RUNTIME_PACKAGE = "org.bindx.runtime"
        const val BINDX_ACTION = "org.bindx.runtime.service.BIND"

        // Legacy compatibility identifiers
        const val LEGACY_AI_HUB_PACKAGE = "com.aihub.daemon"
        const val LEGACY_AI_HUB_ACTION = "com.aihub.daemon.action.BIND_SERVICE"

        fun isInstalled(context: Context): Boolean {
            return isPackageInstalled(context, BINDX_RUNTIME_PACKAGE) ||
                   isPackageInstalled(context, LEGACY_AI_HUB_PACKAGE)
        }

        private fun isPackageInstalled(context: Context, packageName: String): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(packageName, 0)
                }
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        fun openInstallPage(context: Context) {
            val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(marketIntent)
            } catch (_: Exception) {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(webIntent)
                } catch (_: Exception) {
                    android.widget.Toast.makeText(
                        context,
                        "BindX runtime daemon is required. Please install BindX APK.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        fun openBindX(context: Context) {
            val targetPkg = if (isPackageInstalled(context, BINDX_RUNTIME_PACKAGE)) {
                BINDX_RUNTIME_PACKAGE
            } else {
                LEGACY_AI_HUB_PACKAGE
            }
            val launchIntent = context.packageManager.getLaunchIntentForPackage(targetPkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
            } else {
                openInstallPage(context)
            }
        }

        /**
         * Connects to the local BindX Model Binder daemon (with fallback to legacy AI Hub daemon if present).
         */
        fun connect(
            context: Context,
            onReady: (BindXClient) -> Unit,
            onError: ((Throwable) -> Unit)? = null
        ): ServiceConnection? {
            val intent = Intent(BINDX_ACTION).apply {
                setPackage(BINDX_RUNTIME_PACKAGE)
            }

            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    if (binder == null) {
                        onError?.invoke(IllegalStateException("Received null IBinder from BindX daemon"))
                        return
                    }
                    val aidlService = IBindXService.Stub.asInterface(binder)
                    try {
                        aidlService.serviceVersion
                    } catch (_: Exception) {}
                    onReady(BindXClient(context.applicationContext, aidlService))
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    onError?.invoke(IllegalStateException("BindX service disconnected"))
                }

                override fun onBindingDied(name: ComponentName?) {
                    onError?.invoke(IllegalStateException("BindX binding died"))
                }
            }

            var flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                flags = flags or Context.BIND_INCLUDE_CAPABILITIES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                flags = flags or Context.BIND_ALLOW_ACTIVITY_STARTS
            }

            try {
                var bound = context.bindService(intent, connection, flags)
                if (!bound && isPackageInstalled(context, LEGACY_AI_HUB_PACKAGE)) {
                    val fallbackIntent = Intent(LEGACY_AI_HUB_ACTION).apply {
                        setPackage(LEGACY_AI_HUB_PACKAGE)
                    }
                    bound = context.bindService(fallbackIntent, connection, flags)
                }

                if (!bound) {
                    onError?.invoke(
                        IllegalStateException("Failed to bind to BindX daemon. Ensure BindX is installed and running.")
                    )
                    return null
                }
            } catch (e: Exception) {
                onError?.invoke(e)
                return null
            }
            return connection
        }
    }
}

class BindXException(val errorCode: Int, message: String) :
    RuntimeException("BindX error []: ")
