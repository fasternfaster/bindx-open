package org.bindx.client

import org.json.JSONArray
import org.json.JSONObject

data class PlatformToolOption(
    val key: String,
    val label: String,
    val type: String,
    val choices: List<String> = emptyList(),
    val defaultValue: String = "",
    val min: Int? = null,
    val max: Int? = null,
)

data class PlatformToolDescriptor(
    val toolName: String,
    val providerId: String,
    val providerLabel: String,
    val source: String,
    val capability: String,
    val title: String,
    val description: String,
    val leavesPhone: Boolean,
    val parametersSchemaJson: String,
    val options: List<PlatformToolOption> = emptyList(),
)

data class PlatformToolResult(
    val ok: Boolean,
    val content: String = "",
    val error: String? = null,
    val provider: String = "",
    val latencyMs: Long = 0L,
)

fun parsePlatformToolsJson(json: String): List<PlatformToolDescriptor> {
    if (json.isBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(json)
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val toolName = obj.optString("toolName", "").trim()
                if (toolName.isEmpty()) continue
                val schemaValue = obj.opt("parametersSchema")
                val schemaJson = when (schemaValue) {
                    is JSONObject -> schemaValue.toString()
                    is String -> schemaValue.ifBlank { """{"type":"object","properties":{}}""" }
                    else -> """{"type":"object","properties":{}}"""
                }
                val optionsArr = obj.optJSONArray("options")
                val options = if (optionsArr == null) {
                    emptyList()
                } else {
                    buildList(optionsArr.length()) {
                        for (j in 0 until optionsArr.length()) {
                            val optObj = optionsArr.optJSONObject(j) ?: continue
                            val key = optObj.optString("key", "").trim()
                            if (key.isEmpty()) continue
                            val choicesArr = optObj.optJSONArray("choices")
                            val choices = if (choicesArr == null) {
                                emptyList()
                            } else {
                                buildList(choicesArr.length()) {
                                    for (k in 0 until choicesArr.length()) {
                                        val choice = choicesArr.optString(k, "")
                                        if (choice.isNotEmpty()) add(choice)
                                    }
                                }
                            }
                            add(
                                PlatformToolOption(
                                    key = key,
                                    label = optObj.optString("label", key),
                                    type = optObj.optString("type", "enum"),
                                    choices = choices,
                                    defaultValue = optObj.optString("default", optObj.optString("defaultValue", "")),
                                    min = if (optObj.has("min") && !optObj.isNull("min")) optObj.optInt("min") else null,
                                    max = if (optObj.has("max") && !optObj.isNull("max")) optObj.optInt("max") else null,
                                ),
                            )
                        }
                    }
                }
                add(
                    PlatformToolDescriptor(
                        toolName = toolName,
                        providerId = obj.optString("providerId", ""),
                        providerLabel = obj.optString("providerLabel", ""),
                        source = obj.optString("source", ""),
                        capability = obj.optString("capability", ""),
                        title = obj.optString("title", toolName),
                        description = obj.optString("description", ""),
                        leavesPhone = obj.optBoolean("leavesPhone", true),
                        parametersSchemaJson = schemaJson,
                        options = options,
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())
}

fun parsePlatformToolResultJson(json: String): PlatformToolResult {
    if (json.isBlank()) {
        return PlatformToolResult(ok = false, error = "Empty platform tool response.")
    }
    return runCatching {
        val obj = JSONObject(json)
        val ok = obj.optBoolean("ok", false)
        val error = if (obj.isNull("error")) null else obj.optString("error", "").ifBlank { null }
        PlatformToolResult(
            ok = ok,
            content = obj.optString("content", ""),
            error = error,
            provider = obj.optString("provider", ""),
            latencyMs = obj.optLong("latencyMs", 0L),
        )
    }.getOrElse { e ->
        PlatformToolResult(ok = false, error = e.message ?: "Malformed platform tool response.")
    }
}
