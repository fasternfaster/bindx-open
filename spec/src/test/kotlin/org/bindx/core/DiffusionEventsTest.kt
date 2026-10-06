package org.bindx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typed TEXT_TO_IMAGE events (ENG-05.2.1, SPEC_IPC 2.3.1): value semantics (no Parcel required). */
class DiffusionEventsTest {

    @Test
    fun preview_equalityComparesBytesByContent() {
        val a = DiffusionPreview(step = 2, totalSteps = 10, width = 512, height = 512, bytes = byteArrayOf(1, 2, 3))
        val b = DiffusionPreview(step = 2, totalSteps = 10, width = 512, height = 512, bytes = byteArrayOf(1, 2, 3))
        val c = a.copy(bytes = byteArrayOf(1, 2, 4))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
        assertEquals(DiffusionPreview.MIME_JPEG, a.mimeType)
        assertTrue(a.toString().contains("3 bytes"))
    }

    @Test
    fun preview_capFitsTypicalJpegAndStaysUnderBinderAsyncBudget() {
        assertTrue(DiffusionPreview.MAX_BYTES >= 128 * 1024)
        assertTrue(DiffusionPreview.MAX_BYTES <= 512 * 1024)
    }

    @Test
    fun generatedImage_defaultsToPngWithoutDescriptor() {
        val img = GeneratedImage(filePath = "/x/img.png", width = 512, height = 512, byteSize = 10L)
        assertEquals(GeneratedImage.MIME_PNG, img.mimeType)
        assertNull(img.imageFd)
        assertNull(img.appliedParams)
    }

    @Test
    fun progress_holdsStepCounters() {
        val p = DiffusionProgress(step = 3, totalSteps = 4, percent = 75)
        assertEquals(3, p.step)
        assertEquals(4, p.totalSteps)
        assertEquals(75, p.percent)
        assertEquals(0L, p.elapsedMillis)
    }
}
