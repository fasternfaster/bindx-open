package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiRecipeTest {

    @Test
    fun `AiRecipe Parcelable fields and toModelConstraint preserve values`() {
        val group = AiRecipeGroup(
            groupId = "summary",
            requiredModality = Modality.TEXT_LLM,
            minTier = ModelTier.MEDIUM,
            minContext = 4096,
            testedModelIds = listOf("gemma-4-E2B-it", "qwen3.5-2b"),
            purpose = "Offline meeting summaries",
        )
        val constraint = group.toModelConstraint()
        assertEquals(Modality.TEXT_LLM, constraint.modality)
        assertEquals(ModelTier.MEDIUM, constraint.minTier)
        assertEquals(4096, constraint.minContext)
        assertEquals(listOf("gemma-4-E2B-it", "qwen3.5-2b"), constraint.testedModelIds)
        assertTrue(constraint.allowFallback)
    }

    @Test
    fun `toReferrerQuery and fromReferrerQuery round-trip and sanitize`() {
        val recipe = AiRecipe(
            callingAppName = "Offline Notes",
            groups = listOf(
                AiRecipeGroup(
                    groupId = "g0",
                    requiredModality = Modality.TEXT_LLM,
                    minTier = ModelTier.MEDIUM,
                    testedModelIds = listOf("gemma-4-E2B-it", "https://evil.example/model"),
                    purpose = "Summarize notes",
                ),
                AiRecipeGroup(
                    groupId = "g1",
                    requiredModality = Modality.STT,
                    testedModelIds = listOf("sherpa-en"),
                    purpose = "Transcribe",
                ),
            ),
        )

        val query = recipe.toReferrerQuery()
        assertTrue(query.length <= AiRecipe.MAX_REFERRER_LENGTH)

        val parsed = AiRecipe.fromReferrerQuery(query)
        assertNotNull(parsed)
        assertEquals("Offline Notes", parsed!!.callingAppName)
        assertEquals(2, parsed.groups.size)
        assertEquals(listOf("gemma-4-E2B-it"), parsed.groups[0].testedModelIds)
        assertEquals(Modality.STT, parsed.groups[1].requiredModality)
    }

    @Test
    fun `fromReferrerQuery rejects unknown modality`() {
        assertNull(AiRecipe.fromReferrerQuery("app=Bad&g=UNKNOWN_MOD|NANO|foo|bar"))
    }
}
