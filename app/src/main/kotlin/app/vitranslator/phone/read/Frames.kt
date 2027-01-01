package app.vitranslator.phone.read

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.Image
import java.nio.ByteBuffer

/** A picture of the game, whatever it came from. */
interface Frame {
    /** A coarse, cheap luma sample for rejecting visually unchanged frames before copying them. */
    fun fastSamples(): FrameSamples? = null

    /**
     * A copy, taken on the producer's thread while the frame is still there (quick: no
     * conversion); [Snapshot.rgba] then makes the RGBA picture on the reading thread.
     */
    fun snapshot(): Snapshot

    /**
     * The copy for a producer that can make it without waiting (the threaded stream option): [done]
     * gets it, or null when it failed, exactly once, maybe later and on another thread. The frame
     * can be let go once this returns. As [snapshot] for the others.
     */
    fun snapshotLater(done: (Snapshot?) -> Unit) {
        val s = try {
            snapshot()
        } catch (e: RuntimeException) {
            android.util.Log.w("Frame", "copy failed", e)
            null
        }
        done(s)
    }
}

data class FrameSamples(val width: Int, val height: Int, val luma: ByteArray)

/** Per-reader gate with a reusable sample grid and small hysteresis for camera noise. */
class FrameDifference {
    private var last: FrameSamples? = null

    @Synchronized
    fun isUnchanged(current: FrameSamples): Boolean {
        val previous = last ?: return false
        if (previous.width != current.width || previous.height != current.height || previous.luma.size != current.luma.size) return false
        var changed = 0
        for (i in current.luma.indices) {
            val a = current.luma[i].toInt() and 255
            val b = previous.luma[i].toInt() and 255
            if (kotlin.math.abs(a - b) > LUMA_THRESHOLD && ++changed > maxOf(3, SAMPLE_COUNT / 300)) return false
        }
        return true
    }

    @Synchronized
    fun remember(samples: FrameSamples) {
        last = samples.copy(luma = samples.luma.copyOf())
    }

    @Synchronized
    fun reset() {
        last = null
    }

    companion object {
        private const val COLUMNS = 32
        private const val ROWS = 24
        private const val LUMA_THRESHOLD = 16
        const val SAMPLE_COUNT = COLUMNS * ROWS

        fun sample(width: Int, height: Int, lumaAt: (Int, Int) -> Int): FrameSamples {
            val pixels = ByteArray(SAMPLE_COUNT)
            for (row in 0 until ROWS) {
                val y = ((row * 2 + 1) * height / (ROWS * 2)).coerceAtMost(height - 1)
                for (column in 0 until COLUMNS) {
                    val x = ((column * 2 + 1) * width / (COLUMNS * 2)).coerceAtMost(width - 1)
                    pixels[row * COLUMNS + column] = lumaAt(x, y).toByte()
                }
            }
            return FrameSamples(width, height, pixels)
        }
    }
}

interface Snapshot {
    val width: Int
    val height: Int

    /** The picture as RGBA, 4 bytes a pixel, row after row. */
    fun rgba(): ByteArray

    /** The black and white the picture was stretched from ([Levels.shown]), once [rgba] made it; "" when none. */
    fun levels(): String = ""
}

/** A frame the Xbox player was copied into (ARGB_8888: RGBA in memory). */
class BitmapFrame(private val bitmap: Bitmap) : Frame {
    override fun fastSamples(): FrameSamples = FrameDifference.sample(bitmap.width, bitmap.height) { x, y ->
        val pixel = bitmap.getPixel(x, y)
        (77 * (pixel shr 16 and 255) + 150 * (pixel shr 8 and 255) + 29 * (pixel and 255)) shr 8
    }

    override fun snapshot(): Snapshot {
        val b = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        return object : Snapshot {
            override val width = b.width
            override val height = b.height
            override fun rgba(): ByteArray {
                val out = ByteBuffer.allocate(b.byteCount)
                b.copyPixelsToBuffer(out)
                b.recycle()
                return out.array()
            }
        }
    }
}

/** An RGBA ImageReader frame, cropped and copied directly without an intermediate Bitmap. */
class RgbaFrame(private val image: Image, private val crop: Rect) : Frame {
    private val plane get() = image.planes[0]
    private val width get() = crop.width()
    private val height get() = crop.height()

    override fun fastSamples(): FrameSamples {
        val p = plane
        val data = p.buffer.duplicate().apply { rewind() }
        return FrameDifference.sample(width, height) { x, y ->
            val i = (crop.top + y) * p.rowStride + (crop.left + x) * p.pixelStride
            (77 * (data.get(i).toInt() and 255) + 150 * (data.get(i + 1).toInt() and 255) +
                29 * (data.get(i + 2).toInt() and 255)) shr 8
        }
    }

    override fun snapshot(): Snapshot {
        val p = plane
        val data = p.buffer.duplicate().apply { rewind() }
        val rgba = ByteArray(width * height * 4)
        var out = 0
        for (y in crop.top until crop.bottom) {
            for (x in crop.left until crop.right) {
                val i = y * p.rowStride + x * p.pixelStride
                rgba[out++] = data.get(i)
                rgba[out++] = data.get(i + 1)
                rgba[out++] = data.get(i + 2)
                rgba[out++] = data.get(i + 3)
            }
        }
        return ByteArraySnapshot(rgba, width, height)
    }
}

private class ByteArraySnapshot(
    private val data: ByteArray,
    override val width: Int,
    override val height: Int,
) : Snapshot {
    override fun rgba() = data
}

/**
 * A YUV 4:2:0 frame from a decoder or camera.
 * The planes are copied as they are; the colours are converted later, off the decoder's way.
 */
class YuvFrame(
    private val image: Image,
    private val levels: Levels = Levels.ps5(),
    private val rotationDegrees: Int = 0,
) : Frame {
    override fun fastSamples(): FrameSamples {
        val pic = frameRect()
        val p = image.planes[0]
        val y = p.buffer.duplicate().apply { rewind() }
        val rotation = rotationDegrees.mod(360)
        val width = if (rotation == 90 || rotation == 270) pic.height() else pic.width()
        val height = if (rotation == 90 || rotation == 270) pic.width() else pic.height()
        return FrameDifference.sample(width, height) { x, row ->
            val (sourceX, sourceY) = when (rotation) {
                90 -> row to pic.height() - 1 - x
                180 -> pic.width() - 1 - x to pic.height() - 1 - row
                270 -> pic.width() - 1 - row to x
                else -> x to row
            }
            y.get((pic.top + sourceY) * p.rowStride + (pic.left + sourceX) * p.pixelStride).toInt() and 255
        }
    }

    override fun snapshot(): Snapshot {
        // (the decoder's buffers may be a little bigger than the picture, 1088 rows for 1080: its crop is the picture)
        val pic = frameRect()
        val p = image.planes
        return YuvSnapshot(
            pic,
            bytes(p[0].buffer), p[0].rowStride, p[0].pixelStride,
            bytes(p[1].buffer), bytes(p[2].buffer), p[1].rowStride, p[1].pixelStride,
            levels, rotationDegrees,
        )
    }

    private fun bytes(b: ByteBuffer): ByteArray {
        val d = b.duplicate()
        d.rewind()
        return ByteArray(d.remaining()).also { d.get(it) }
    }

    private fun frameRect(): Rect {
        val full = Rect(0, 0, image.width, image.height)
        val crop = Rect(image.cropRect)
        return if (crop.intersect(full) && !crop.isEmpty) crop else full
    }
}

class YuvSnapshot(
    private val pic: Rect,
    private val y: ByteArray,
    private val yRow: Int,
    private val yPix: Int,
    private val u: ByteArray,
    private val v: ByteArray,
    private val cRow: Int,
    private val cPix: Int,
    private val levels: Levels,
    private val rotationDegrees: Int = 0,
) : Snapshot {
    private val rotated = rotationDegrees.mod(360) in listOf(90, 270)
    override val width get() = if (rotated) pic.height() else pic.width()
    override val height get() = if (rotated) pic.width() else pic.height()

    /**
     * BT.709 limited range (an HD stream's) to RGBA, then the stream's own black and white stretched
     * to the HDMI picture's ([Levels]: the game pages' colour checks are tuned on that picture).
     */
    override fun rgba(): ByteArray {
        val sourceWidth = pic.width()
        val sourceHeight = pic.height()
        val out = ByteArray(sourceWidth * sourceHeight * 4)
        var i = 0
        for (row in pic.top until pic.top + sourceHeight) {
            val yBase = row * yRow
            val cBase = (row shr 1) * cRow
            for (col in pic.left until pic.left + sourceWidth) {
                val ci = cBase + (col shr 1) * cPix
                pixel(out, i, y[yBase + col * yPix].toInt() and 255, u[ci].toInt() and 255, v[ci].toInt() and 255)
                i += 4
            }
        }
        levels.apply(out, sourceWidth, sourceHeight)
        return when (rotationDegrees.mod(360)) {
            90, 180, 270 -> rotate(out, sourceWidth, sourceHeight, rotationDegrees.mod(360))
            else -> out
        }
    }

    override fun levels() = levels.shown

    private fun rotate(src: ByteArray, w: Int, h: Int, degrees: Int): ByteArray {
        val out = ByteArray(src.size)
        val outWidth = if (degrees == 90 || degrees == 270) h else w
        for (y in 0 until h) for (x in 0 until w) {
            val (dx, dy) = when (degrees) {
                90 -> h - 1 - y to x
                180 -> w - 1 - x to h - 1 - y
                else -> y to w - 1 - x
            }
            val from = (y * w + x) * 4
            val to = (dy * outWidth + dx) * 4
            System.arraycopy(src, from, out, to, 4)
        }
        return out
    }

    companion object {
        /** One pixel's Y, U, V (0..255) as RGBA at out[i]: BT.709, limited range (16-235) to full. */
        @Suppress("NOTHING_TO_INLINE")
        inline fun pixel(out: ByteArray, i: Int, y: Int, u: Int, v: Int) {
            val uu = u - 128
            val vv = v - 128
            // (fixed point, x1024, rounded)
            val c = 1192 * (y - 16).coerceAtLeast(0) + 512
            out[i] = ((c + 1836 * vv) shr 10).coerceIn(0, 255).toByte()
            out[i + 1] = ((c - 218 * uu - 546 * vv) shr 10).coerceIn(0, 255).toByte()
            out[i + 2] = ((c + 2163 * uu) shr 10).coerceIn(0, 255).toByte()
            out[i + 3] = -1
        }
    }
}
