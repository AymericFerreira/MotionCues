package io.github.aymericferreira.motioncues.settings

import java.io.Reader

/**
 * Serializes [Settings] to/from a small, human-readable `key=value` text format for backup, export,
 * and sharing presets. Pure Kotlin (no Android or JSON dependencies) so it is fully unit-testable.
 *
 * Decoding is tolerant: blank lines and `#` comments are ignored, unknown or missing keys fall back
 * to defaults, and every value is coerced into its valid range — so a hand-edited or older file can
 * never push the overlay into a bad state. It is however not *blind*: a file containing none of the
 * known keys is rejected (returns null) so importing an unrelated text file can't silently reset
 * every setting to defaults.
 */
object SettingsCodec {
    const val VERSION = 1
    const val MAX_TEXT_LENGTH = 64 * 1024

    fun encode(s: Settings): String = buildString {
        appendLine("# Motion Cues settings")
        appendLine("version=$VERSION")
        appendLine("dotColor=${s.dotColor}")
        appendLine("dotCount=${s.dotCount}")
        appendLine("dotSizeDp=${s.dotSizeDp}")
        appendLine("dotOpacity=${s.dotOpacity}")
        appendLine("sensitivity=${s.sensitivity}")
        appendLine("backgroundDim=${s.backgroundDim}")
        appendLine("patternStyle=${s.patternStyle.name}")
        appendLine("autoDetect=${s.autoDetect}")
    }

    private val SETTING_KEYS = setOf(
        "dotColor", "dotCount", "dotSizeDp", "dotOpacity",
        "sensitivity", "backgroundDim", "patternStyle", "autoDetect",
    )

    /** Decode a settings file, or null if the text contains none of the known keys. */
    fun decode(text: String): Settings? {
        val m = HashMap<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            m[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        if (m.keys.none { it in SETTING_KEYS }) return null
        val d = Settings()
        return Settings(
            dotColor = m["dotColor"]?.toIntOrNull() ?: d.dotColor,
            dotCount = (m["dotCount"]?.toIntOrNull() ?: d.dotCount).coerceIn(Settings.DOT_COUNT_RANGE),
            dotSizeDp = m["dotSizeDp"]?.toFloatOrNull() ?: d.dotSizeDp,
            dotOpacity = m["dotOpacity"]?.toFloatOrNull() ?: d.dotOpacity,
            sensitivity = m["sensitivity"]?.toFloatOrNull() ?: d.sensitivity,
            backgroundDim = m["backgroundDim"]?.toFloatOrNull() ?: d.backgroundDim,
            patternStyle = PatternStyle.fromName(m["patternStyle"]),
            autoDetect = m["autoDetect"]?.toBooleanStrictOrNull() ?: d.autoDetect,
        ).normalized()
    }

    /** Decode a settings stream while rejecting unexpectedly large files before loading them all. */
    fun decode(reader: Reader): Settings? = decode(reader.readLimited(MAX_TEXT_LENGTH))

    private fun Reader.readLimited(maxChars: Int): String {
        val result = StringBuilder()
        val buffer = CharArray(4096)
        while (true) {
            val count = read(buffer)
            if (count < 0) return result.toString()
            if (result.length + count > maxChars) error("settings file is too large")
            result.append(buffer, 0, count)
        }
    }
}
