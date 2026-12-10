package ai.sillygirl.terminal.emulator

/** Terminal color representation. Colors are Android ARGB ints. */
sealed class TerminalColor {
    object Default : TerminalColor()
    data class Indexed(val index: Int) : TerminalColor()
    data class Rgb(val r: Int, val g: Int, val b: Int) : TerminalColor()
}

/** xterm-256 palette and default fg/bg, matching the OpenMinis/iOS palette. */
object TerminalPalette {
    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private val palette: IntArray = buildPalette()

    private fun buildPalette(): IntArray {
        val p = IntArray(256) { rgb(0, 0, 0) }
        p[0] = rgb(0, 0, 0)
        p[1] = rgb(205, 0, 0)
        p[2] = rgb(0, 205, 0)
        p[3] = rgb(205, 205, 0)
        p[4] = rgb(0, 0, 238)
        p[5] = rgb(205, 0, 205)
        p[6] = rgb(0, 205, 205)
        p[7] = rgb(229, 229, 229)
        p[8] = rgb(127, 127, 127)
        p[9] = rgb(255, 0, 0)
        p[10] = rgb(0, 255, 0)
        p[11] = rgb(255, 255, 0)
        p[12] = rgb(92, 92, 255)
        p[13] = rgb(255, 0, 255)
        p[14] = rgb(0, 255, 255)
        p[15] = rgb(255, 255, 255)
        var idx = 16
        for (r in 0 until 6) for (g in 0 until 6) for (b in 0 until 6) {
            val rv = if (r == 0) 0 else 55 + 40 * r
            val gv = if (g == 0) 0 else 55 + 40 * g
            val bv = if (b == 0) 0 else 55 + 40 * b
            p[idx++] = rgb(rv, gv, bv)
        }
        for (i in 0 until 24) {
            val v = 8 + 10 * i
            p[idx++] = rgb(v, v, v)
        }
        return p
    }

    val defaultForeground: Int = rgb(204, 204, 204)
    val defaultBackground: Int = rgb(0, 0, 0)

    fun resolve(color: TerminalColor, isForeground: Boolean, bold: Boolean = false): Int = when (color) {
        is TerminalColor.Default -> if (isForeground) defaultForeground else defaultBackground
        is TerminalColor.Indexed -> {
            if (bold && isForeground && color.index < 8) palette[color.index + 8]
            else palette[color.index.coerceIn(0, 255)]
        }
        is TerminalColor.Rgb -> rgb(color.r, color.g, color.b)
    }
}

/** Text attributes — bitfield. */
@JvmInline
value class TextAttributes(val bits: Int = 0) {
    fun has(flag: Int) = bits and flag != 0
    fun with(flag: Int) = TextAttributes(bits or flag)
    fun without(flag: Int) = TextAttributes(bits and flag.inv())

    companion object {
        const val BOLD = 1 shl 0
        const val DIM = 1 shl 1
        const val ITALIC = 1 shl 2
        const val UNDERLINE = 1 shl 3
        const val BLINK = 1 shl 4
        const val INVERSE = 1 shl 5
        const val HIDDEN = 1 shl 6
        const val STRIKETHROUGH = 1 shl 7
    }
}

/** A single character cell in the grid. */
data class TerminalCell(
    val char: Int = ' '.code,
    val foreground: TerminalColor = TerminalColor.Default,
    val background: TerminalColor = TerminalColor.Default,
    val attributes: TextAttributes = TextAttributes(),
    val width: Int = 1,
    val isWideTrailer: Boolean = false,
) {
    companion object {
        val BLANK = TerminalCell()
    }
}

/** SGR state applied to new characters. */
data class CursorStyle(
    var foreground: TerminalColor = TerminalColor.Default,
    var background: TerminalColor = TerminalColor.Default,
    var attributes: TextAttributes = TextAttributes(),
) {
    fun makeCell(char: Int, width: Int = 1): TerminalCell =
        TerminalCell(char, foreground, background, attributes, width)

    fun copyFrom(other: CursorStyle) {
        foreground = other.foreground
        background = other.background
        attributes = other.attributes
    }
}

enum class CursorShape { BLOCK, UNDERLINE, BAR }
