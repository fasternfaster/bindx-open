package org.bindx.core

import android.os.Parcelable
import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import org.json.JSONArray
import org.json.JSONObject

/**
 * One capability prerequisite group inside a batched [AiRecipe] (AST-04.1).
 *
 * [testedModelIds] is an optional priority-ordered list of models the app developer tested.
 */
@Parcelize
data class AiRecipeGroup(
    val groupId: String,
    val requiredModality: String = Modality.TEXT_LLM,
    val minTier: String = ModelTier.NANO,
    val minContext: Int = 0,
    val maxSizeBytes: Long = 0L,
    val family: String? = null,
    val testedModelIds: List<String> = emptyList(),
    val purpose: String = "",
) : Parcelable {
    fun toModelConstraint(allowFallback: Boolean = true): ModelConstraint = ModelConstraint(
        modality = requiredModality,
        family = family,
        minContext = minContext,
        maxSizeBytes = maxSizeBytes,
        minTier = minTier,
        testedModelIds = testedModelIds,
        allowFallback = allowFallback,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("groupId", groupId)
        put("requiredModality", requiredModality)
        put("minTier", minTier)
        put("minContext", minContext)
        put("maxSizeBytes", maxSizeBytes)
        if (!family.isNullOrBlank()) put("family", family)
        put("testedModelIds", JSONArray(testedModelIds))
        put("purpose", purpose)
    }

    companion object {
        fun fromJson(obj: JSONObject): AiRecipeGroup {
            val tested = mutableListOf<String>()
            val arr = obj.optJSONArray("testedModelIds")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { tested.add(it) }
                }
            }
            return AiRecipeGroup(
                groupId = obj.optString("groupId", "default"),
                requiredModality = obj.optString("requiredModality", Modality.TEXT_LLM),
                minTier = obj.optString("minTier", ModelTier.NANO),
                minContext = obj.optInt("minContext", 0),
                maxSizeBytes = obj.optLong("maxSizeBytes", 0L),
                family = obj.optString("family", "").takeIf { it.isNotBlank() },
                testedModelIds = tested,
                purpose = obj.optString("purpose", ""),
            )
        }
    }
}

/**
 * Batched capability prerequisite declaration sent once from a Spoke app to BindX Service (AST-04.1).
 */
@Parcelize
data class AiRecipe(
    val callingAppName: String,
    val groups: List<AiRecipeGroup>,
) : Parcelable {

    fun toJsonString(): String = JSONObject().apply {
        put("callingAppName", callingAppName)
        put("groups", JSONArray().apply { groups.forEach { put(it.toJson()) } })
    }.toString()

    /**
     * Encodes a compact, validated Play Store `referrer` query string for `org.bindx.runtime` (AST-04.3).
     * Format: `app=<name>&g=<mod>|<tier>|<model1>,<model2>|<purpose>;...`
     */
    fun toReferrerQuery(): String {
        val encodedApp = URLEncoder.encode(callingAppName.take(64), "UTF-8")
        val groupTokens = groups.mapNotNull { g ->
            val mod = g.requiredModality.trim().uppercase()
            if (!isAllowedModality(mod)) return@mapNotNull null
            val tier = g.minTier.trim().uppercase().takeIf { it in ModelTier.ALL } ?: ModelTier.NANO
            val models = g.testedModelIds.mapNotNull { sanitizeToken(it) }.take(5).joinToString(",")
            val purpose = sanitizePurpose(g.purpose).take(80)
            "$mod|$tier|$models|$purpose"
        }
        val joined = groupTokens.joinToString(";")
        val encodedGroups = URLEncoder.encode(joined, "UTF-8")
        return "app=$encodedApp&g=$encodedGroups".take(MAX_REFERRER_LENGTH)
    }

    companion object {
        const val MAX_REFERRER_LENGTH = 512
        private val SAFE_ID_REGEX = Regex("""^[A-Za-z0-9._:/-]{1,128}$""")
        private val ALLOWED_MODALITIES = setOf(
            Modality.TEXT_LLM,
            Modality.VISION,
            Modality.TEXT_TO_IMAGE,
            Modality.IMAGE_EDIT,
            Modality.STT,
            Modality.TTS,
        )

        fun isAllowedModality(modality: String): Boolean = modality.trim().uppercase() in ALLOWED_MODALITIES

        private fun sanitizeToken(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.contains("://") || !SAFE_ID_REGEX.matches(trimmed)) return null
            return trimmed
        }

        private fun sanitizePurpose(raw: String): String =
            raw.replace('|', ' ').replace(';', ' ').replace('&', ' ').trim()

        fun fromJsonString(raw: String): AiRecipe? = runCatching {
            val obj = JSONObject(raw)
            val app = obj.optString("callingAppName", "")
            val arr = obj.optJSONArray("groups") ?: JSONArray()
            val groups = buildList {
                for (i in 0 until arr.length()) {
                    add(AiRecipeGroup.fromJson(arr.getJSONObject(i)))
                }
            }
            AiRecipe(callingAppName = app, groups = groups)
        }.getOrNull()

        /**
         * Parses and strictly validates a Play Store `referrer` query string (AST-04.3).
         * Rejects arbitrary URLs and unknown modalities.
         */
        fun fromReferrerQuery(raw: String): AiRecipe? {
            if (raw.isBlank() || raw.length > 2048) return null
            val params = mutableMapOf<String, String>()
            for (pair in raw.split('&')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                val key = pair.substring(0, idx)
                val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrNull() ?: continue
                params[key] = value
            }
            val appName = params["app"]?.trim()?.takeIf { it.isNotEmpty() } ?: "Spoke App"
            val groupsRaw = params["g"]?.trim().orEmpty()
            if (groupsRaw.isEmpty()) return null

            val parsedGroups = mutableListOf<AiRecipeGroup>()
            groupsRaw.split(';').forEachIndexed { idx, token ->
                val parts = token.split('|', limit = 4)
                val mod = parts.getOrNull(0)?.trim()?.uppercase().orEmpty()
                if (!isAllowedModality(mod)) return@forEachIndexed
                val tier = parts.getOrNull(1)?.trim()?.uppercase()?.takeIf { it in ModelTier.ALL } ?: ModelTier.NANO
                val models = parts.getOrNull(2).orEmpty()
                    .split(',')
                    .mapNotNull { sanitizeToken(it) }
                val purpose = parts.getOrNull(3).orEmpty().trim()
                parsedGroups.add(
                    AiRecipeGroup(
                        groupId = "ref_$idx",
                        requiredModality = mod,
                        minTier = tier,
                        testedModelIds = models,
                        purpose = purpose,
                    ),
                )
            }
            if (parsedGroups.isEmpty()) return null
            return AiRecipe(callingAppName = appName, groups = parsedGroups)
        }
    }
}

@Parcelize
data class RecipeGroupResolution(
    val groupId: String,
    val requiredModality: String,
    val satisfied: Boolean,
    val assigned: @WriteWith<NullableModelAssignedParceler> ModelAssigned? = null,
) : Parcelable

@Parcelize
data class RecipeResolution(
    val groups: List<RecipeGroupResolution>,
) : Parcelable {
    val allSatisfied: Boolean
        get() = groups.all { it.satisfied }
}
