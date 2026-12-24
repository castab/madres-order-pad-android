package com.madrestacoshop.orderpad.printing

import java.text.Normalizer

/**
 * Turns staff-entered text into printer text: one code point is one column is one
 * WPC1252 byte. No control byte can survive, so names can't inject commands.
 */
object PrinterText {
    private val punctuation = mapOf(
        0x2018 to "'", 0x2019 to "'", 0x201C to "\"", 0x201D to "\"",
        0x2013 to "-", 0x2014 to "-", 0x2026 to "...", 0x00A0 to " ", 0x2022 to "·",
    )

    /** The WPC1252 characters that live in 0x80–0x9F. */
    private val highRange: Map<Int, Int> = mapOf(
        0x20AC to 0x80, 0x201A to 0x82, 0x0192 to 0x83, 0x201E to 0x84, 0x2020 to 0x86,
        0x2021 to 0x87, 0x02C6 to 0x88, 0x2030 to 0x89, 0x0160 to 0x8A, 0x2039 to 0x8B,
        0x0152 to 0x8C, 0x017D to 0x8E, 0x02DC to 0x98, 0x2122 to 0x99, 0x0161 to 0x9A,
        0x203A to 0x9B, 0x0153 to 0x9C, 0x017E to 0x9E, 0x0178 to 0x9F,
    )

    private fun byteFor(codePoint: Int): Int? = when (codePoint) {
        in 0x20..0x7E, in 0xA0..0xFF -> codePoint
        else -> highRange[codePoint]
    }

    /**
     * Printable form of [value]. Characters the printer can't draw lose their
     * accents when that gives a printable letter, and otherwise print as "?".
     * Control and invisible format characters are dropped.
     */
    fun sanitize(value: String): String {
        val out = StringBuilder()
        Normalizer.normalize(value, Normalizer.Form.NFC).codePoints().forEach { codePoint ->
            val type = Character.getType(codePoint)
            when {
                codePoint == 0x2028 || codePoint == 0x2029 -> Unit
                type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() -> Unit
                punctuation.containsKey(codePoint) -> out.append(punctuation.getValue(codePoint))
                byteFor(codePoint) != null -> out.appendCodePoint(codePoint)
                else -> out.append(unaccented(codePoint))
            }
        }
        return out.toString()
    }

    private fun unaccented(codePoint: Int): String {
        val type = Character.getType(codePoint)
        // A stray combining mark has nothing to sit on.
        if (type == Character.NON_SPACING_MARK.toInt()) return ""
        val decomposed = Normalizer.normalize(String(Character.toChars(codePoint)), Normalizer.Form.NFD)
        val base = decomposed.codePointAt(0)
        return if (base != codePoint && byteFor(base) != null) String(Character.toChars(base)) else "?"
    }

    /** Bytes for already sanitized text; anything else becomes "?". */
    fun encode(sanitized: String): ByteArray {
        val bytes = ArrayList<Byte>(sanitized.length)
        sanitized.codePoints().forEach { bytes.add((byteFor(it) ?: '?'.code).toByte()) }
        return bytes.toByteArray()
    }

    /** Wraps at spaces, and inside uninterrupted words, without splitting a code point. */
    fun wrap(value: String, columns: Int): List<String> {
        require(columns >= 1) { "Invalid line width." }
        val lines = mutableListOf<String>()
        var line = StringBuilder()
        var length = 0
        for (word in value.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            var points = word.codePoints().toArray()
            if (length > 0 && length + points.size + 1 > columns) {
                lines.add(line.toString())
                line = StringBuilder()
                length = 0
            }
            while (points.size > columns) {
                lines.add(String(points, 0, columns))
                points = points.copyOfRange(columns, points.size)
            }
            if (points.isNotEmpty()) {
                if (length > 0) {
                    line.append(' ')
                    length++
                }
                line.append(String(points, 0, points.size))
                length += points.size
            }
        }
        if (length > 0) lines.add(line.toString())
        return lines
    }
}
