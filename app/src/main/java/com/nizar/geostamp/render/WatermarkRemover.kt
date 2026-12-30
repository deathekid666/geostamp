package com.nizar.geostamp.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/** Fills a marked area from its surroundings (OpenCV inpainting). Works fully offline. */
object WatermarkRemover {

    private const val RADIUS = 3.0

    /** One mark in sample-photo pixels. [width] is the brush width, or 0 for a filled box. */
    class Mark(val path: Path, val width: Float) {
        fun bounds(): RectF {
            val r = RectF()
            path.computeBounds(r, true)
            r.inset(-width / 2, -width / 2)
            return r
        }
    }

    class Selection(val marks: List<Mark>, val sampleWidth: Int, val sampleHeight: Int)

    fun paintFor(mark: Mark, color: Int) = Paint().apply {
        this.color = color
        strokeWidth = mark.width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = if (mark.width > 0) Paint.Style.STROKE else Paint.Style.FILL
    }

    /**
     * Maps sample coordinates onto a photo of another size: the selection scales with the short
     * side and keeps its distance from the nearest edges (or stays centred).
     */
    private fun placement(sel: Selection, box: RectF, width: Int, height: Int): Matrix {
        val m = Matrix()
        if (width == sel.sampleWidth && height == sel.sampleHeight) return m
        val scale = min(width, height).toFloat() / min(sel.sampleWidth, sel.sampleHeight)

        fun offset(start: Float, end: Float, old: Int, new: Int): Float {
            val centre = (start + end) / 2 / old
            val pos = when {
                centre < 0.4f -> start * scale
                centre > 0.6f -> new - (old - start) * scale
                else -> new / 2f + (start - old / 2f) * scale
            }
            return pos - start * scale
        }
        m.setScale(scale, scale)
        m.postTranslate(
            offset(box.left, box.right, sel.sampleWidth, width),
            offset(box.top, box.bottom, sel.sampleHeight, height)
        )
        return m
    }

    /** Edits [photo] (must be mutable) in place. Only marked pixels change. */
    fun remove(photo: Bitmap, sel: Selection) {
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }
        val box = RectF()
        sel.marks.forEach { box.union(it.bounds()) }
        val matrix = placement(sel, box, photo.width, photo.height)
        matrix.mapRect(box)

        // Work on a small region around the selection to keep memory use low.
        val pad = 24
        val left = (floor(box.left).toInt() - pad).coerceIn(0, photo.width - 1)
        val top = (floor(box.top).toInt() - pad).coerceIn(0, photo.height - 1)
        val right = (ceil(box.right).toInt() + pad).coerceIn(left + 1, photo.width)
        val bottom = (ceil(box.bottom).toInt() + pad).coerceIn(top + 1, photo.height)
        val w = right - left
        val h = bottom - top

        val maskBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(maskBitmap)
        canvas.drawColor(Color.BLACK)
        canvas.translate(-left.toFloat(), -top.toFloat())
        canvas.concat(matrix)
        sel.marks.forEach { canvas.drawPath(it.path, paintFor(it, Color.WHITE)) }

        val pixels = IntArray(w * h)
        photo.getPixels(pixels, 0, w, left, top, w, h)
        val region = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            .copy(Bitmap.Config.ARGB_8888, true)

        val rgba = Mat()
        val rgb = Mat()
        val maskRgba = Mat()
        val mask = Mat()
        val filled = Mat()
        try {
            Utils.bitmapToMat(region, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Utils.bitmapToMat(maskBitmap, maskRgba)
            Imgproc.cvtColor(maskRgba, mask, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.threshold(mask, mask, 1.0, 255.0, Imgproc.THRESH_BINARY)
            Photo.inpaint(rgb, mask, filled, RADIUS, Photo.INPAINT_TELEA)
            Utils.matToBitmap(filled, region)

            val marked = ByteArray(w * h)
            check(mask.type() == CvType.CV_8UC1 && Core.countNonZero(mask) > 0) {
                "The selection falls outside this photo"
            }
            mask.get(0, 0, marked)
            val result = IntArray(w * h)
            region.getPixels(result, 0, w, 0, 0, w, h)
            for (i in pixels.indices) {
                if (marked[i].toInt() != 0) {
                    pixels[i] = (pixels[i] and 0xFF000000.toInt()) or (result[i] and 0x00FFFFFF)
                }
            }
            photo.setPixels(pixels, 0, w, left, top, w, h)
        } finally {
            listOf(rgba, rgb, maskRgba, mask, filled).forEach { it.release() }
            maskBitmap.recycle()
            region.recycle()
        }
    }
}
