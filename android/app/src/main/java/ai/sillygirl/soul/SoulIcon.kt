package ai.sillygirl.soul

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * The Soul identity icon: an emoji, or a square-cropped, rounded-on-render
 * PNG stored via a `data:image/png;base64,...` URI in memory (and persisted
 * as a `SOUL.icon.png` sidecar on disk).
 */
object SoulIcon {

    const val DATA_URI_PREFIX = "data:image/png;base64,"
    const val STORED_PIXELS = 96
    const val MAX_DATA_URI_CHARS = 64 * 1024
    const val SIDECAR_NAME = "SOUL.icon.png"

    fun isDataUri(value: String): Boolean = value.startsWith(DATA_URI_PREFIX)

    fun isSidecarRef(value: String): Boolean = value.trim() == SIDECAR_NAME

    fun pngBytes(dataUri: String): ByteArray? {
        if (!isDataUri(dataUri)) return null
        return decodeBase64(dataUri.removePrefix(DATA_URI_PREFIX))
    }

    fun dataUri(png: ByteArray): String =
        DATA_URI_PREFIX + Base64.encodeToString(png, Base64.NO_WRAP)

    enum class Rejection { UNREADABLE, TOO_LARGE }

    sealed class EncodeResult {
        data class Success(val dataUri: String) : EncodeResult()
        data class Failure(val reason: Rejection) : EncodeResult()
    }

    /**
     * Normalize a picked bitmap into the stored form: centre-cropped to 1:1,
     * downscaled to at most [STORED_PIXELS], PNG, base64 data URI.
     */
    fun encode(source: Bitmap): EncodeResult {
        if (source.width <= 0 || source.height <= 0) {
            return EncodeResult.Failure(Rejection.UNREADABLE)
        }

        val square = squareCropped(source)
        val side = minOf(STORED_PIXELS, square.width, square.height)
        val scaled = if (square.width == side && square.height == side) {
            square
        } else {
            Bitmap.createScaledBitmap(square, side, side, true)
        }

        val png = ByteArrayOutputStream().use { out ->
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                return EncodeResult.Failure(Rejection.UNREADABLE)
            }
            out.toByteArray()
        }

        val encoded = DATA_URI_PREFIX + Base64.encodeToString(png, Base64.NO_WRAP)
        if (encoded.length > MAX_DATA_URI_CHARS) {
            return EncodeResult.Failure(Rejection.TOO_LARGE)
        }
        return EncodeResult.Success(encoded)
    }

    fun decode(value: String): Bitmap? {
        if (!isDataUri(value)) return null
        return runCatching {
            val bytes = Base64.decode(value.removePrefix(DATA_URI_PREFIX), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    internal fun squareCropped(source: Bitmap): Bitmap {
        val side = minOf(source.width, source.height)
        if (source.width == side && source.height == side) return source
        val x = (source.width - side) / 2
        val y = (source.height - side) / 2
        return Bitmap.createBitmap(source, x, y, side, side)
    }

    private fun decodeBase64(raw: String): ByteArray? =
        runCatching { Base64.decode(raw, Base64.DEFAULT) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
}
