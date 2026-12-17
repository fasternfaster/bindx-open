package org.bindx.core

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Control-lane detail for [InferenceStatus].
 *
 * `v=1;modality=;modelId=;swapFrom=;swapTo=`
 * Values are percent-encoded (`UTF-8`). A swap is both swap fields set and different.
 * The same modality on both sides is a load, not a corridor: both swap fields are empty.
 */
data class InferenceStatusDetail(
    val modality: String,
    val modelId: String,
    val swapFrom: String,
    val swapTo: String,
    /**
     * Prompt-read progress from a server that reports it, as `processed/total`.
     * Empty when this update is not a prompt read. Omitted from the wire form when empty,
     * so a detail written before this field still decodes.
     */
    val read: String = "",
    /**
     * Name of the tool currently streaming arguments (e.g. `canvas_write`), or empty.
     * Omitted from the wire form when empty for full backward compatibility.
     */
    val toolName: String = "",
    /**
     * Latest streamed arguments preview for [toolName] (capped for Binder parcel safety), or empty.
     */
    val toolPreview: String = "",
) {
    val isCrossModalitySwap: Boolean
        get() = swapFrom.isNotBlank() && swapTo.isNotBlank() && !swapFrom.equals(swapTo, ignoreCase = true)

    companion object {
        private val REQUIRED = listOf("v", "modality", "modelId", "swapFrom", "swapTo")
        private val OPTIONAL = setOf("read", "toolName", "toolPreview")

        fun encode(
            modality: String,
            modelId: String,
            swapFrom: String = "",
            swapTo: String = "",
            read: String = "",
            toolName: String = "",
            toolPreview: String = "",
        ): String {
            val (from, to) = normalizedSwap(swapFrom, swapTo)
            return buildString {
                append("v=1")
                append(";modality=").append(enc(modality))
                append(";modelId=").append(enc(modelId))
                append(";swapFrom=").append(enc(from))
                append(";swapTo=").append(enc(to))
                if (read.isNotBlank()) append(";read=").append(enc(read.trim()))
                if (toolName.isNotBlank()) append(";toolName=").append(enc(toolName.trim()))
                if (toolPreview.isNotEmpty()) append(";toolPreview=").append(enc(toolPreview))
            }
        }

        fun decode(raw: String): InferenceStatusDetail? {
            if (raw.isEmpty()) return null
            val fields = LinkedHashMap<String, String>()
            for (part in raw.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) return null
                val key = part.substring(0, eq)
                if ((key !in REQUIRED && key !in OPTIONAL) || key in fields) return null
                fields[key] = part.substring(eq + 1)
            }
            if (fields["v"] != "1") return null
            if (REQUIRED.any { it !in fields }) return null
            return try {
                val fromRaw = dec(fields.getValue("swapFrom"))
                val toRaw = dec(fields.getValue("swapTo"))
                val (from, to) = normalizedSwap(fromRaw, toRaw)
                InferenceStatusDetail(
                    modality = dec(fields.getValue("modality")),
                    modelId = dec(fields.getValue("modelId")),
                    swapFrom = from,
                    swapTo = to,
                    read = fields["read"]?.let { dec(it) }.orEmpty(),
                    toolName = fields["toolName"]?.let { dec(it) }.orEmpty(),
                    toolPreview = fields["toolPreview"]?.let { dec(it) }.orEmpty(),
                )
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /** Same modality, or only one side filled, is not a corridor. */
        fun normalizedSwap(swapFrom: String, swapTo: String): Pair<String, String> {
            val from = swapFrom.trim()
            val to = swapTo.trim()
            if (from.isEmpty() || to.isEmpty()) return "" to ""
            if (from.equals(to, ignoreCase = true)) return "" to ""
            return from to to
        }

        private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

        private fun dec(value: String): String = URLDecoder.decode(value, "UTF-8")
    }
}
