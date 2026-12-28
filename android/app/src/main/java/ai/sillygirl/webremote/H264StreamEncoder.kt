package ai.sillygirl.webremote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Encoded H.264 access unit emitted by [H264StreamEncoder].
 */
data class H264EncodedFrame(
    val isConfig: Boolean,
    val isKeyFrame: Boolean,
    val ptsUs: Long,
    val data: ByteArray,
)

/**
 * Hardware-accelerated low-latency H.264 (AVC Baseline, zero B-frames) encoder
 * backed by [MediaCodec] Surface input.
 *
 * Uses [Surface.lockHardwareCanvas] so scaling and RGBA->YUV conversion run on
 * the GPU/compositor instead of the CPU. Bitrate can be adjusted dynamically
 * without restarting the codec.
 */
class H264StreamEncoder(
    requestedWidth: Int,
    requestedHeight: Int,
    private val initialBitrateBps: Int = DEFAULT_BITRATE_BPS,
    private val targetFps: Int = 30,
    private val maxWidth: Int = DEFAULT_MAX_WIDTH,
    private val maxBitrateBps: Int = MAX_BITRATE_BPS,
    private val onFrame: (H264EncodedFrame) -> Unit,
) {
    companion object {
        private const val TAG = "H264StreamEncoder"
        private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
        const val DEFAULT_MAX_WIDTH = 1080
        const val DEFAULT_BITRATE_BPS = 5_000_000
        const val MIN_BITRATE_BPS = 1_500_000
        const val MAX_BITRATE_BPS = 12_000_000

        /**
         * Compute an encoder-safe resolution capped at [maxWidth] and aligned to 16px
         * (broadest hardware AVC encoder compatibility) while preserving aspect ratio.
         */
        fun resolveDimensions(
            srcWidth: Int,
            srcHeight: Int,
            maxWidth: Int = DEFAULT_MAX_WIDTH,
        ): Pair<Int, Int> {
            val cap = if (maxWidth > 0) maxWidth else DEFAULT_MAX_WIDTH
            val clampedW = if (srcWidth > cap) cap else srcWidth
            val scaledH = if (srcWidth > cap) {
                (srcHeight * (clampedW.toFloat() / srcWidth)).toInt()
            } else {
                srcHeight
            }
            val w = align16(clampedW)
            val h = align16(scaledH)
            return w to h
        }

        internal fun resolveLevel(width: Int, height: Int): Int {
            val macroblocks = (width / 16) * (height / 16)
            return when {
                macroblocks <= 3600 -> MediaCodecInfo.CodecProfileLevel.AVCLevel31
                macroblocks <= 8192 -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
                macroblocks <= 22080 -> MediaCodecInfo.CodecProfileLevel.AVCLevel5
                else -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
            }
        }

        private fun align16(value: Int): Int {
            val aligned = (value / 16) * 16
            return aligned.coerceAtLeast(16)
        }
    }

    val width: Int
    val height: Int

    private val running = AtomicBoolean(false)
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var drainThread: Thread? = null
    private val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dstRect: Rect

    @Volatile
    var latestConfig: ByteArray? = null
        private set

    @Volatile
    private var bitrateBps: Int = initialBitrateBps

    /** Current encoder target bitrate in bits per second. */
    val currentBitrateBps: Int
        get() = bitrateBps

    init {
        val (w, h) = resolveDimensions(requestedWidth, requestedHeight, maxWidth)
        width = w
        height = h
        dstRect = Rect(0, 0, w, h)
    }

    fun start(): Boolean {
        if (running.get()) return true
        return try {
            val encoder = MediaCodec.createEncoderByType(MIME_AVC)
            if (!configureEncoder(encoder)) {
                runCatching { encoder.release() }
                return false
            }
            val surface = encoder.createInputSurface()
            encoder.start()
            codec = encoder
            inputSurface = surface
            running.set(true)
            drainThread = thread(name = "WebRemoteH264Drain", isDaemon = true) {
                drainLoop(encoder)
            }
            Log.i(TAG, "Started H.264 encoder ${width}x${height} @ ${initialBitrateBps / 1000}kbps, ${targetFps}fps")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start H.264 encoder: ${e.message}")
            stop()
            false
        }
    }

    private fun configureEncoder(encoder: MediaCodec): Boolean {
        val level = resolveLevel(width, height)
        val profiles = intArrayOf(
            MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
            MediaCodecInfo.CodecProfileLevel.AVCProfileMain,
            MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline,
        )
        // Prefer high-efficiency profiles for sharper text, degrading to Baseline for old devices.
        for (profile in profiles) {
            val format = buildFormat(profile, level, includeLowLatency = true)
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return true
            } catch (e: Exception) {
                Log.d(TAG, "H.264 profile $profile rejected (${e.message}), trying next")
            }
        }
        // Final fallback: minimal standard AVC format without profile/level hints.
        val fallback = buildFormat(profile = null, level = null, includeLowLatency = false)
        return try {
            encoder.configure(fallback, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Fallback H.264 format rejected: ${e.message}")
            false
        }
    }

    private fun buildFormat(profile: Int?, level: Int?, includeLowLatency: Boolean): MediaFormat {
        val clampedInitialBitrate = initialBitrateBps.coerceIn(
            MIN_BITRATE_BPS,
            maxBitrateBps.coerceIn(MIN_BITRATE_BPS, MAX_BITRATE_BPS)
        )
        return MediaFormat.createVideoFormat(MIME_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, clampedInitialBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, targetFps.coerceIn(15, 60))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (profile != null) {
                setInteger(MediaFormat.KEY_PROFILE, profile)
            }
            if (level != null) {
                setInteger(MediaFormat.KEY_LEVEL, level)
            }
            if (includeLowLatency) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                setInteger(MediaFormat.KEY_LATENCY, 1)
            }
        }
    }

    /**
     * Draw [bitmap] onto the encoder's input [Surface], triggering hardware encoding
     * of one video frame.
     */
    fun encodeBitmap(bitmap: Bitmap): Boolean {
        if (!running.get()) return false
        val surface = inputSurface ?: return false
        if (!surface.isValid || bitmap.isRecycled) return false
        val canvas: Canvas = try {
            surface.lockHardwareCanvas()
        } catch (_: Exception) {
            try {
                surface.lockCanvas(null)
            } catch (e: Exception) {
                Log.w(TAG, "lockCanvas failed: ${e.message}")
                return false
            }
        }
        return try {
            canvas.drawBitmap(bitmap, null, dstRect, scalePaint)
            surface.unlockCanvasAndPost(canvas)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post frame to H.264 surface: ${e.message}")
            runCatching { surface.unlockCanvasAndPost(canvas) }
            false
        }
    }

    /** Request an immediate IDR keyframe (e.g. when a new client connects). */
    fun requestKeyFrame() {
        val encoder = codec ?: return
        if (!running.get()) return
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            encoder.setParameters(params)
        }
    }

    /** Dynamically adjust bitrate without restarting the encoder. Returns true if it changed. */
    fun updateBitrate(bitrateBps: Int): Boolean {
        val upper = maxBitrateBps.coerceIn(MIN_BITRATE_BPS, MAX_BITRATE_BPS)
        val clamped = bitrateBps.coerceIn(MIN_BITRATE_BPS, upper)
        if (kotlin.math.abs(clamped - this.bitrateBps) < 250_000) return false
        val encoder = codec ?: return false
        if (!running.get()) return false
        this.bitrateBps = clamped
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, clamped)
            }
            encoder.setParameters(params)
        }
        return true
    }

    fun isAlive(): Boolean = running.get()

    fun stop() {
        if (!running.getAndSet(false) && codec == null) return
        val encoder = codec
        codec = null
        drainThread?.interrupt()
        drainThread = null
        runCatching { encoder?.signalEndOfInputStream() }
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        runCatching { inputSurface?.release() }
        inputSurface = null
        latestConfig = null
    }

    private fun drainLoop(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            val index = try {
                encoder.dequeueOutputBuffer(info, 25_000L)
            } catch (e: Exception) {
                if (running.get()) Log.w(TAG, "dequeueOutputBuffer failed: ${e.message}")
                break
            }
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) continue
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                emitConfigFromFormat(encoder.outputFormat)
                continue
            }
            if (index < 0) continue

            try {
                if (info.size > 0) {
                    val buf = encoder.getOutputBuffer(index)
                    if (buf != null) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size)
                        buf.get(bytes)
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        if (isConfig) {
                            latestConfig = bytes
                        }
                        onFrame(
                            H264EncodedFrame(
                                isConfig = isConfig,
                                isKeyFrame = isKey,
                                ptsUs = info.presentationTimeUs,
                                data = bytes,
                            )
                        )
                    }
                }
            } finally {
                runCatching { encoder.releaseOutputBuffer(index, false) }
            }
        }
    }

    private fun emitConfigFromFormat(format: MediaFormat) {
        val csd0 = format.getByteBuffer("csd-0")
        val csd1 = format.getByteBuffer("csd-1")
        if (csd0 == null && csd1 == null) return
        val sps = csd0?.toByteArrayCopy() ?: ByteArray(0)
        val pps = csd1?.toByteArrayCopy() ?: ByteArray(0)
        if (sps.isEmpty() && pps.isEmpty()) return
        val combined = ByteArray(sps.size + pps.size)
        System.arraycopy(sps, 0, combined, 0, sps.size)
        System.arraycopy(pps, 0, combined, sps.size, pps.size)
        latestConfig = combined
        onFrame(H264EncodedFrame(isConfig = true, isKeyFrame = false, ptsUs = 0L, data = combined))
    }

    private fun ByteBuffer.toByteArrayCopy(): ByteArray {
        val dup = duplicate()
        val bytes = ByteArray(dup.remaining())
        dup.get(bytes)
        return bytes
    }
}
