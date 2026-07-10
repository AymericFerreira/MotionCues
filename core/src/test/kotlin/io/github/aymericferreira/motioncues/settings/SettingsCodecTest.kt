package io.github.aymericferreira.motioncues.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.StringReader

class SettingsCodecTest {

    @Test fun `round-trip preserves all in-range fields`() {
        val original = Settings(
            dotColor = 0xFFFF8800.toInt(),
            dotCount = 12,
            dotSizeDp = 10f,
            dotOpacity = 0.6f,
            sensitivity = 0.7f,
            backgroundDim = 0.3f,
            patternStyle = PatternStyle.DYNAMIC,
            autoDetect = true,
        )
        assertEquals(original, SettingsCodec.decode(SettingsCodec.encode(original)))
    }

    @Test fun `decode coerces out-of-range values into their ranges`() {
        val text = """
            dotCount=999
            dotSizeDp=100.0
            dotOpacity=5.0
            backgroundDim=-1.0
        """.trimIndent()
        val s = SettingsCodec.decode(text)
        assertNotNull(s); s!!
        assertEquals(Settings.DOT_COUNT_RANGE.last, s.dotCount)
        assertEquals(Settings.DOT_SIZE_DP_RANGE.endInclusive, s.dotSizeDp, 1e-6f)
        assertEquals(Settings.DOT_OPACITY_RANGE.endInclusive, s.dotOpacity, 1e-6f)
        assertEquals(Settings.BACKGROUND_DIM_RANGE.start, s.backgroundDim, 1e-6f)
    }

    @Test fun `decode replaces non-finite values with defaults`() {
        val s = SettingsCodec.decode(
            "dotSizeDp=NaN\ndotOpacity=Infinity\nsensitivity=-Infinity\nbackgroundDim=NaN"
        )
        assertNotNull(s)
        assertEquals(Settings.DEFAULT_DOT_SIZE_DP, s!!.dotSizeDp, 0f)
        assertEquals(Settings.DEFAULT_DOT_OPACITY, s.dotOpacity, 0f)
        assertEquals(Settings.DEFAULT_SENSITIVITY, s.sensitivity, 0f)
        assertEquals(Settings.DEFAULT_BACKGROUND_DIM, s.backgroundDim, 0f)
    }

    @Test fun `decode tolerates comments, blanks, junk and missing keys`() {
        val text = "# a preset\n\nnonsense line\ndotCount=5\npatternStyle=STATIC\n"
        val s = SettingsCodec.decode(text)
        val d = Settings()
        assertNotNull(s); s!!
        assertEquals(5, s.dotCount)
        assertEquals(PatternStyle.STATIC, s.patternStyle)
        // Untouched keys fall back to defaults.
        assertEquals(d.dotColor, s.dotColor)
        assertEquals(d.sensitivity, s.sensitivity, 1e-6f)
    }

    @Test fun `decode of an unknown pattern name falls back to the default`() {
        val s = SettingsCodec.decode("patternStyle=WOBBLE\nversion=1")
        assertNotNull(s)
        assertEquals(Settings().patternStyle, s!!.patternStyle)
    }

    @Test fun `decode rejects text with no recognized keys`() {
        assertNull(SettingsCodec.decode("this is not a settings file"))
        assertNull(SettingsCodec.decode(""))
        assertNull(SettingsCodec.decode("foo=bar\nbaz=1\n# comment"))
        assertNull(SettingsCodec.decode("version=1"))
    }

    @Test(expected = IllegalStateException::class)
    fun `stream decode rejects oversized files`() {
        SettingsCodec.decode(StringReader("x".repeat(SettingsCodec.MAX_TEXT_LENGTH + 1)))
    }
}
