package ai.sillygirl.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * Bitmap manipulation utilities: resize, rotate, convert to JPEG base64.
 */
object ImageUtil {

    private const val MAX_WIDTH = 768
    private const val JPEG_QUALITY = 85

    /**
     * Resize bitmap so its width does not exceed [maxWidth], preserving aspect ratio.
     */
    fun resizeToMaxWidth(bitmap: Bitmap, maxWidth: Int = MAX_WIDTH): Bitmap {
        if (bitmap.width <= maxWidth) return bitmap
        val scale = maxWidth.toFloat() / bitmap.width
        val newHeight = (bitmap.height * scale).toInt()
        return Bitmap.createScaledBitmap(bitmap, maxWidth, newHeight, true)
    }

    /**
     * Rotate bitmap by [degrees].
     */
    fun rotate(bitmap: Bitmap, degrees: Float): Bitmap {
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    /**
     * Convert RGBA bitmap to RGB by drawing onto an RGB_565 canvas
     * without alpha, then encode as JPEG. Using RGB_565 halves memory
     * compared to ARGB_8888 since JPEG has no alpha channel.
     */
    fun convertToRgb(bitmap: Bitmap): Bitmap {
        if (bitmap.config == Bitmap.Config.RGB_565) return bitmap
        val rgbBitmap = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.RGB_565)
        val canvas = android.graphics.Canvas(rgbBitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return rgbBitmap
    }

    fun toJpegBytes(bitmap: Bitmap, quality: Int = JPEG_QUALITY): ByteArray {
        val stream = ByteArrayOutputStream(64 * 1024)
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
        return stream.toByteArray()
    }

    /**
     * Decode a downsampled [Bitmap] from encoded JPEG bytes so pixel-sampling
     * and perceptual-hash checks avoid allocating full-resolution bitmaps.
     */
    fun decodeSampledBitmap(bytes: ByteArray, maxDimension: Int = 256): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) {
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        var sampleSize = 1
        val maxSide = maxOf(w, h)
        while (maxSide / (sampleSize * 2) >= maxDimension) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    fun toJpegBase64(bitmap: Bitmap, quality: Int = JPEG_QUALITY): String {
        return Base64.encodeToString(toJpegBytes(bitmap, quality), Base64.NO_WRAP)
    }

    /**
     * Encode a screenshot as JPEG.
     *
     * [maxWidth] <= 0 keeps the bitmap's native resolution. Virtual-display
     * captures use that so the image pixel space matches the virtual-display
     * coordinate space the model is told about and the accessibility view
     * tree reports.
     */
    fun processScreenshotToBytes(bitmap: Bitmap, maxWidth: Int = MAX_WIDTH): ByteArray {
        val resized = if (maxWidth > 0) resizeToMaxWidth(bitmap, maxWidth) else bitmap
        val rgb = convertToRgb(resized)
        val bytes = toJpegBytes(rgb)
        if (rgb !== resized) rgb.recycle()
        if (resized !== bitmap) resized.recycle()
        return bytes
    }

    fun processScreenshot(bitmap: Bitmap): String {
        return Base64.encodeToString(processScreenshotToBytes(bitmap), Base64.NO_WRAP)
    }
}
