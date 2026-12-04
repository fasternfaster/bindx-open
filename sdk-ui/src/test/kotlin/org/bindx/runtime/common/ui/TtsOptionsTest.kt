package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsOptionsTest {

    @Test
    fun casualPreset_setsStandardDefaults() {
        val options = TtsRuleOptions.fromPreset("Casual", "default-voice")
        assertEquals("Casual", options.preset)
        assertEquals("default-voice", options.voicePrompt)
        assertFalse(options.codeBlocks)
        assertFalse(options.acronyms)
        assertFalse(options.mathSymbols)
        assertTrue(options.currencies)
        assertTrue(options.units)
        assertFalse(options.numbersDates)
        assertTrue(options.emojiVerbalization)
        assertFalse(options.urlsPaths)
        assertTrue(options.homographs)
    }

    @Test
    fun developerPreset_enablesCodeAcronymsAndMath() {
        val options = TtsRuleOptions.fromPreset("Developer", "aria")
        assertEquals("Developer", options.preset)
        assertEquals("aria", options.voicePrompt)
        assertTrue(options.codeBlocks)
        assertTrue(options.acronyms)
        assertTrue(options.mathSymbols)
        assertTrue(options.currencies)
        assertTrue(options.units)
        assertFalse(options.numbersDates)
        assertFalse(options.emojiVerbalization)
        assertTrue(options.urlsPaths)
        assertTrue(options.homographs)
    }

    @Test
    fun accessibilityPreset_enablesClarityAndFormatting() {
        val options = TtsRuleOptions.fromPreset("Accessibility", "herald")
        assertEquals("Accessibility", options.preset)
        assertEquals("herald", options.voicePrompt)
        assertFalse(options.codeBlocks)
        assertTrue(options.acronyms)
        assertTrue(options.mathSymbols)
        assertTrue(options.currencies)
        assertTrue(options.units)
        assertFalse(options.numbersDates)
        assertTrue(options.emojiVerbalization)
        assertTrue(options.urlsPaths)
        assertTrue(options.homographs)
    }

    @Test
    fun autoSpeakDefaultsToOffAndCanBeSet() {
        val defaultOptions = TtsRuleOptions.fromPreset("Casual")
        assertEquals(TtsRuleOptions.AUTO_SPEAK_OFF, defaultOptions.autoSpeak)

        val answerOnly = TtsRuleOptions.fromPreset("Developer", autoSpeak = TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY)
        assertEquals(TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY, answerOnly.autoSpeak)

        val thinkingAnswer = TtsRuleOptions.fromPreset("Custom", autoSpeak = TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER)
        assertEquals(TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER, thinkingAnswer.autoSpeak)
    }

    @Test
    fun speedDefaultsClampsFormatsAndSurvivesPresetSwitch() {
        val defaultOptions = TtsRuleOptions.fromPreset("Casual")
        assertEquals(1.0f, defaultOptions.speed, 0.0001f)
        assertEquals("1x", TtsRuleOptions.formatSpeedLabel(1.0f))
        assertEquals("0.5x", TtsRuleOptions.formatSpeedLabel(0.5f))
        assertEquals("1.25x", TtsRuleOptions.formatSpeedLabel(1.25f))
        assertEquals("1.5x", TtsRuleOptions.formatSpeedLabel(1.5f))
        assertEquals("2x", TtsRuleOptions.formatSpeedLabel(2.0f))

        assertEquals(0.5f, TtsRuleOptions.clampSpeed(0.1f), 0.0001f)
        assertEquals(2.0f, TtsRuleOptions.clampSpeed(3.0f), 0.0001f)
        assertEquals(1.0f, TtsRuleOptions.clampSpeed(Float.NaN), 0.0001f)

        val dev = TtsRuleOptions.fromPreset("Developer", speed = 1.5f)
        assertEquals(1.5f, dev.speed, 0.0001f)
    }

    @Test
    fun speedFractionAndLabelAlignmentMatchSliderTrack() {
        assertEquals(listOf(0.5f, 1.0f, 1.5f, 2.0f), PLAYBACK_SPEED_SCALE_STOPS)
        assertEquals(0f, TtsRuleOptions.speedFraction(0.5f), 0.0001f)
        assertEquals(0f, TtsRuleOptions.speedFraction(0.1f), 0.0001f)
        assertEquals(1f / 3f, TtsRuleOptions.speedFraction(1.0f), 0.0001f)
        assertEquals(2f / 3f, TtsRuleOptions.speedFraction(1.5f), 0.0001f)
        assertEquals(1f, TtsRuleOptions.speedFraction(2.0f), 0.0001f)
        assertEquals(1f, TtsRuleOptions.speedFraction(3.0f), 0.0001f)

        val totalWidth = 320
        val thumbInset = 10
        val labelWidth = 20
        val oneXCenter = thumbInset + (totalWidth - 2 * thumbInset) / 3
        val onePointFiveXCenter = thumbInset + (totalWidth - 2 * thumbInset) * 2 / 3
        assertEquals(
            oneXCenter - labelWidth / 2,
            playbackSpeedLabelX(totalWidth, thumbInset, labelWidth, TtsRuleOptions.speedFraction(1.0f)),
        )
        assertEquals(
            onePointFiveXCenter - labelWidth / 2,
            playbackSpeedLabelX(totalWidth, thumbInset, labelWidth, TtsRuleOptions.speedFraction(1.5f)),
        )
        assertEquals(0, playbackSpeedLabelX(totalWidth, thumbInset, 30, 0f))
        assertEquals(totalWidth - 24, playbackSpeedLabelX(totalWidth, thumbInset, 24, 1f))
    }
}
