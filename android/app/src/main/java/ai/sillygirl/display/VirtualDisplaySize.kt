package ai.sillygirl.display

import kotlin.math.roundToInt

/**
 * Resolves the requested virtual-display resolution.
 *
 * Density is scaled by the physical screen width in the requested orientation
 * so the virtual display keeps the same logical width (`screenWidthDp`) as the
 * phone. The previous diagonal-based scaling shrank the logical width whenever
 * the requested aspect ratio was taller than the physical screen — e.g. a
 * 720x720 square phone with a 1080x1920 VD ended up ~270dp wide, pushing apps
 * into clipped narrow-screen layouts.
 */
object VirtualDisplaySize {

    data class Spec(val width: Int, val height: Int, val dpi: Int)

    const val MODE_DEVICE = "device"
    const val MODE_CUSTOM = "custom"

    const val MIN_DIMENSION = 320
    const val MAX_DIMENSION = 2560
    const val MAX_PIXELS = 4_200_000L

    private const val MIN_DPI = 72
    private const val MAX_DPI = 640

    fun resolve(
        mode: String,
        customWidth: Int,
        customHeight: Int,
        physicalWidth: Int,
        physicalHeight: Int,
        physicalDpi: Int,
    ): Spec {
        if (mode == MODE_DEVICE) {
            return Spec(physicalWidth, physicalHeight, physicalDpi)
        }

        val dimensions = if (mode == MODE_CUSTOM) {
            sanitize(customWidth, customHeight)
        } else {
            parsePreset(mode)
        } ?: return Spec(physicalWidth, physicalHeight, physicalDpi)

        val (width, height) = dimensions
        // Match the phone's logical width in the requested orientation.
        // Using the current rotation's raw width would change the density
        // whenever the user rotates the phone, so reference the physical
        // short side for portrait targets and the long side for landscape.
        val referenceWidth = if (height >= width) {
            minOf(physicalWidth, physicalHeight)
        } else {
            maxOf(physicalWidth, physicalHeight)
        }
        // Keep logical width (px / (dpi / 160)) equal to the physical screen's:
        // dpi = physicalDpi * targetWidth / physicalReferenceWidth.
        val dpi = if (referenceWidth <= 0 || width <= 0 || physicalDpi <= 0) {
            physicalDpi
        } else {
            (physicalDpi.toDouble() * width / referenceWidth)
                .roundToInt()
                .coerceIn(MIN_DPI, MAX_DPI)
        }
        return Spec(width, height, dpi)
    }

    /** Parses a `WIDTHxHEIGHT` preset value, or null when malformed/out of range. */
    fun parsePreset(value: String): Pair<Int, Int>? {
        val parts = value.lowercase().split('x')
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        return sanitize(width, height)
    }

    /** Returns null when the dimensions are outside the supported memory budget. */
    fun sanitize(width: Int, height: Int): Pair<Int, Int>? {
        if (width < MIN_DIMENSION || height < MIN_DIMENSION) return null
        if (width > MAX_DIMENSION || height > MAX_DIMENSION) return null
        if (width.toLong() * height.toLong() > MAX_PIXELS) return null
        return width to height
    }
}
