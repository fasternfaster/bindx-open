package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NestedParcelersTest {
    @Test
    fun nullableTextGenerationParamsRoundTripsNullAndValue() {
        var captured: TextGenerationParams? = TextGenerationParams(temperature = 0.5f)
        writeNullableParcelable<TextGenerationParams>(null) { captured = it }
        assertNull(captured)
        assertNull(readNullableParcelable<TextGenerationParams> { captured })

        val value = TextGenerationParams(temperature = 0.7f, maxTokens = 256, thoughtTier = "low")
        writeNullableParcelable(value) { captured = it }
        assertEquals(value, readNullableParcelable { captured })
    }

    @Test
    fun nullableImageGenerationParamsRoundTripsNullAndValue() {
        var captured: ImageGenerationParams? = ImageGenerationParams(steps = 10)
        writeNullableParcelable<ImageGenerationParams>(null) { captured = it }
        assertNull(captured)
        assertNull(readNullableParcelable<ImageGenerationParams> { captured })

        val value = ImageGenerationParams(steps = 20, cfgScale = 7.5f, seed = 42L)
        writeNullableParcelable(value) { captured = it }
        assertEquals(value, readNullableParcelable { captured })
    }

    @Test
    fun nullableModelAssignedRoundTripsNullAndValue() {
        var captured: ModelAssigned? = null
        writeNullableParcelable<ModelAssigned>(null) { captured = it }
        assertNull(captured)
        assertNull(readNullableParcelable<ModelAssigned> { captured })

        val value = ModelAssigned(
            match = "EXACT",
            modelId = "lfm3-2b",
            displayName = "LFM3 2B",
            family = "lfm",
            tier = ModelTier.NANO,
            contextWindow = 4096,
        )
        writeNullableParcelable(value) { captured = it }
        assertEquals(value, readNullableParcelable { captured })
    }
}
