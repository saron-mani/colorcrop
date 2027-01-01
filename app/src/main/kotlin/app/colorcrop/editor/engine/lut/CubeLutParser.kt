package app.colorcrop.editor.engine.lut

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Validation failure while parsing or importing a 3D `.cube` LUT file. */
class CubeLutException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/**
 * Parsed 3D `.cube` lookup table stored in canonical red-fastest order:
 * index of `(r, g, b)` is `((b * size + g) * size + r) * 3`.
 */
data class CubeLut(
    val title: String,
    val size: Int,
    val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    val data: FloatArray,
) {
    val entryCount: Int get() = size * size * size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CubeLut) return false
        return title == other.title &&
            size == other.size &&
            domainMin.contentEquals(other.domainMin) &&
            domainMax.contentEquals(other.domainMax) &&
            data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = title.hashCode()
        result = 31 * result + size
        result = 31 * result + domainMin.contentHashCode()
        result = 31 * result + domainMax.contentHashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}

/**
 * Pure-Kotlin streaming parser for standard 3D `.cube` LUT files.
 *
 * Supports `TITLE`, `LUT_3D_SIZE N` (`2..65`), `DOMAIN_MIN`, `DOMAIN_MAX`,
 * `#` comments, and RGB float triplets while enforcing a strict 12 MiB cap
 * and rejecting 1D, truncated, oversized, or malformed files safely.
 */
object CubeLutParser {
    const val MIN_SIZE = 2
    const val MAX_SIZE = 65
    const val MAX_FILE_BYTES: Long = 12L * 1024L * 1024L

    /** Parses a `.cube` LUT from [input] while enforcing [maxBytes]. */
    fun parse(
        input: InputStream,
        fallbackTitle: String = "Custom LUT",
        maxBytes: Long = MAX_FILE_BYTES,
    ): CubeLut {
        val bounded = LimitedInputStream(BufferedInputStream(input, 16 * 1024), maxBytes)
        val lineBuf = ByteArrayOutputStream(128)

        var title: String? = null
        var size = -1
        var domainMin = floatArrayOf(0f, 0f, 0f)
        var domainMax = floatArrayOf(1f, 1f, 1f)
        var data: FloatArray? = null
        var dataCount = 0
        var expectedCount = 0
        var firstLine = true

        while (true) {
            val rawLine = readLineUtf8(bounded, lineBuf) ?: break
            var line = rawLine
            if (firstLine) {
                firstLine = false
                if (line.startsWith("\uFEFF")) line = line.substring(1)
            }
            val commentIdx = line.indexOf('#')
            if (commentIdx >= 0) line = line.substring(0, commentIdx)
            line = line.trim()
            if (line.isEmpty()) continue

            val firstChar = line[0]
            val looksNumeric = firstChar.isDigit() || firstChar == '-' || firstChar == '+' || firstChar == '.'
            if (!looksNumeric) {
                val parts = splitWhitespace(line)
                val keyword = parts[0].uppercase()
                when (keyword) {
                    "TITLE" -> {
                        val rest = line.substring(parts[0].length).trim()
                        title = rest.removeSurrounding("\"").trim().ifEmpty { fallbackTitle }
                    }
                    "LUT_1D_SIZE", "LUT_1D_INPUT_RANGE" -> {
                        throw CubeLutException("1D LUTs are not supported; please import a 3D .cube LUT")
                    }
                    "LUT_3D_SIZE" -> {
                        if (parts.size != 2) {
                            throw CubeLutException("Invalid LUT_3D_SIZE directive")
                        }
                        val parsed = parts[1].toIntOrNull()
                            ?: throw CubeLutException("Invalid LUT_3D_SIZE value: '${parts[1]}'")
                        if (parsed !in MIN_SIZE..MAX_SIZE) {
                            throw CubeLutException("Unsupported LUT_3D_SIZE $parsed (expected $MIN_SIZE..$MAX_SIZE)")
                        }
                        if (size != -1 && size != parsed) {
                            throw CubeLutException("Duplicate conflicting LUT_3D_SIZE directive")
                        }
                        if (data == null) {
                            size = parsed
                            expectedCount = parsed * parsed * parsed
                            data = FloatArray(expectedCount * 3)
                        }
                    }
                    "DOMAIN_MIN" -> {
                        domainMin = parseVec3(parts, "DOMAIN_MIN")
                    }
                    "DOMAIN_MAX" -> {
                        domainMax = parseVec3(parts, "DOMAIN_MAX")
                    }
                    else -> {
                        throw CubeLutException("Unsupported .cube directive: '${parts[0]}'")
                    }
                }
                continue
            }

            val target = data
                ?: throw CubeLutException("Missing LUT_3D_SIZE before LUT data rows")
            val parts = splitWhitespace(line)
            if (parts.size != 3) {
                throw CubeLutException("Expected 3 RGB values per row, found ${parts.size}")
            }
            if (dataCount >= expectedCount) {
                throw CubeLutException("LUT contains more rows than expected ($expectedCount)")
            }
            val r = parts[0].toFloatOrNull()
            val g = parts[1].toFloatOrNull()
            val b = parts[2].toFloatOrNull()
            if (r == null || g == null || b == null || !r.isFinite() || !g.isFinite() || !b.isFinite()) {
                throw CubeLutException("Invalid numeric triplet at row ${dataCount + 1}")
            }
            val outIdx = dataCount * 3
            target[outIdx] = r
            target[outIdx + 1] = g
            target[outIdx + 2] = b
            dataCount++
        }

        if (size < MIN_SIZE || data == null) {
            throw CubeLutException("Missing LUT_3D_SIZE header (not a valid 3D .cube LUT)")
        }
        if (dataCount != expectedCount) {
            throw CubeLutException("Incomplete 3D LUT: expected $expectedCount rows, found $dataCount")
        }
        for (i in 0..2) {
            if (domainMax[i] <= domainMin[i]) {
                throw CubeLutException("Invalid DOMAIN bounds: DOMAIN_MAX must exceed DOMAIN_MIN")
            }
        }
        return CubeLut(
            title = title?.ifBlank { fallbackTitle } ?: fallbackTitle,
            size = size,
            domainMin = domainMin,
            domainMax = domainMax,
            data = data,
        )
    }

    /** Convenience wrapper for parsing UTF-8 text (tests & presets). */
    fun parseString(text: String, fallbackTitle: String = "Custom LUT"): CubeLut =
        parse(text.byteInputStream(Charsets.UTF_8), fallbackTitle)

    /** Serializes a [CubeLut] to standard `.cube` text. */
    fun toCubeString(lut: CubeLut): String {
        val sb = StringBuilder(lut.entryCount * 28 + 128)
        sb.append("TITLE \"").append(lut.title.replace("\"", "")).append("\"\n")
        sb.append("LUT_3D_SIZE ").append(lut.size).append('\n')
        if (lut.domainMin[0] != 0f || lut.domainMin[1] != 0f || lut.domainMin[2] != 0f) {
            sb.append("DOMAIN_MIN ")
                .append(lut.domainMin[0]).append(' ')
                .append(lut.domainMin[1]).append(' ')
                .append(lut.domainMin[2]).append('\n')
        }
        if (lut.domainMax[0] != 1f || lut.domainMax[1] != 1f || lut.domainMax[2] != 1f) {
            sb.append("DOMAIN_MAX ")
                .append(lut.domainMax[0]).append(' ')
                .append(lut.domainMax[1]).append(' ')
                .append(lut.domainMax[2]).append('\n')
        }
        val d = lut.data
        var i = 0
        while (i < d.size) {
            sb.append(formatFloat(d[i])).append(' ')
                .append(formatFloat(d[i + 1])).append(' ')
                .append(formatFloat(d[i + 2])).append('\n')
            i += 3
        }
        return sb.toString()
    }

    private fun parseVec3(parts: List<String>, name: String): FloatArray {
        if (parts.size != 4) throw CubeLutException("Invalid $name directive (expected 3 floats)")
        val x = parts[1].toFloatOrNull()
        val y = parts[2].toFloatOrNull()
        val z = parts[3].toFloatOrNull()
        if (x == null || y == null || z == null || !x.isFinite() || !y.isFinite() || !z.isFinite()) {
            throw CubeLutException("Invalid float values in $name directive")
        }
        return floatArrayOf(x, y, z)
    }

    private fun splitWhitespace(line: String): List<String> {
        val out = ArrayList<String>(4)
        var i = 0
        val len = line.length
        while (i < len) {
            while (i < len && line[i].isWhitespace()) i++
            if (i >= len) break
            val start = i
            while (i < len && !line[i].isWhitespace()) i++
            out.add(line.substring(start, i))
        }
        return out
    }

    private fun formatFloat(v: Float): String {
        val clamped = if (v.isFinite()) v else 0f
        return String.format(java.util.Locale.US, "%.6f", clamped)
    }

    private fun readLineUtf8(input: InputStream, buf: ByteArrayOutputStream): String? {
        buf.reset()
        var sawAny = false
        while (true) {
            val ch = input.read()
            if (ch < 0) return if (sawAny) buf.toString("UTF-8") else null
            sawAny = true
            if (ch == '\n'.code) return buf.toString("UTF-8")
            if (ch != '\r'.code) {
                if (buf.size() >= 4096) {
                    throw CubeLutException("Line too long in .cube file")
                }
                buf.write(ch)
            }
        }
    }

    /** Wraps an [InputStream] and throws [CubeLutException] once [maxBytes] is exceeded. */
    private class LimitedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Long,
    ) : InputStream() {
        private var readBytes = 0L

        override fun read(): Int {
            val v = delegate.read()
            if (v >= 0) account(1)
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) account(n.toLong())
            return n
        }

        private fun account(delta: Long) {
            readBytes += delta
            if (readBytes > maxBytes) {
                throw CubeLutException("LUT file exceeds ${maxBytes / (1024 * 1024)} MiB size limit")
            }
        }
    }
}
