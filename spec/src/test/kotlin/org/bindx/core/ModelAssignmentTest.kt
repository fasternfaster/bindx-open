package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelAssignmentTest {

    @Test
    fun `ModelConstraint defaults to allowFallback true and NANO tier`() {
        val constraint = ModelConstraint()
        assertEquals(Modality.TEXT_LLM, constraint.modality)
        assertNull(constraint.family)
        assertEquals(0, constraint.minContext)
        assertEquals(0L, constraint.maxSizeBytes)
        assertEquals(ModelTier.NANO, constraint.minTier)
        assertTrue(constraint.testedModelIds.isEmpty())
        assertTrue(constraint.allowFallback)
    }

    @Test
    fun `ModelMatch constants cover EXACT FILTER FALLBACK`() {
        assertEquals(listOf("EXACT", "FILTER", "FALLBACK"), ModelMatch.ALL)
    }

    @Test
    fun `ModelAssigned carries descriptor fields`() {
        val assigned = ModelAssigned(
            match = ModelMatch.FILTER,
            modelId = "gemma-4-E2B-it",
            displayName = "Gemma 4 E2B",
            family = "gemma4",
            tier = ModelTier.MEDIUM,
            contextWindow = 8192,
        )
        assertEquals(ModelMatch.FILTER, assigned.match)
        assertEquals("gemma-4-E2B-it", assigned.modelId)
        assertEquals("gemma4", assigned.family)
        assertEquals(ModelTier.MEDIUM, assigned.tier)
        assertEquals(8192, assigned.contextWindow)
    }

    @Test
    fun `readOptionalModelConstraint returns null when parcel stops early`() {
        val result = readOptionalModelConstraint(dataAvail = 0, readInt = { 1 }) {
            error("Should not read constraint when dataAvail < 4")
        }
        assertNull(result)
    }

    @Test
    fun `readOptionalModelConstraint returns null when presence int is zero`() {
        val result = readOptionalModelConstraint(dataAvail = 4, readInt = { 0 }) {
            error("Should not read constraint when presence int is 0")
        }
        assertNull(result)
    }

    @Test
    fun `readOptionalModelConstraint reads constraint when presence int is one`() {
        val expected = ModelConstraint(
            modality = Modality.TEXT_LLM,
            minTier = ModelTier.MEDIUM,
            testedModelIds = listOf("gemma-4-E2B-it"),
        )
        val result = readOptionalModelConstraint(dataAvail = 8, readInt = { 1 }) { expected }
        assertEquals(expected, result)
    }
}
