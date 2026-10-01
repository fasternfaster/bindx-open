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
) {
    val isCrossModalitySwap: Boolean
        get() = swapFrom.isNotBlank() && swapTo.isNotBlank() && !swapFrom.equals(swapTo, ignoreCase = true)

    companion object {
        private val KEYS = listOf("v", "modality", "modelId", "swapFrom", "swapTo")

        fun encode(
            modality: String,
            modelId: String,
            swapFrom: String = "",
            swapTo: String = "",
        ): String {
            val (from, to) = normalizedSwap(swapFrom, swapTo)
            return buildString {
                append("v=1")
                append(";modality=").append(enc(modality))
                append(";modelId=").append(enc(modelId))
                append(";swapFrom=").append(enc(from))
                append(";swapTo=").append(enc(to))
            }
        }

        fun decode(raw: String): InferenceStatusDetail? {
            if (raw.isEmpty()) return null
            val fields = LinkedHashMap<String, String>()
            for (part in raw.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) return null
                val key = part.substring(0, eq)
                if (key !in KEYS || key in fields) return null
                fields[key] = part.substring(eq + 1)
            }
            if (fields["v"] != "1") return null
            if (KEYS.any { it !in fields }) return null
            return try {
                val fromRaw = dec(fields.getValue("swapFrom"))
                val toRaw = dec(fields.getValue("swapTo"))
                val (from, to) = normalizedSwap(fromRaw, toRaw)
                InferenceStatusDetail(
                    modality = dec(fields.getValue("modality")),
                    modelId = dec(fields.getValue("modelId")),
                    swapFrom = from,
                    swapTo = to,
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
