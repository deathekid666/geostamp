package com.nizar.geostamp.crop

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns

/** Reading, black-box detection and saving. Originals are never written to. */
object Photos {

    /** Upright photo, scaled down (by powers of two) until its longest side is at most [maxSide]. */
    fun load(ctx: Context, uri: Uri, maxSide: Int = Int.MAX_VALUE): Bitmap {
        val turn = ctx.contentResolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw IllegalStateException("Could not read the image")
        if (turn == 0f) return bmp
        val m = Matrix().apply { postRotate(turn) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    /**
     * Fraction of the height to keep so that the wide black box at the bottom is cut off,
     * or null when no such box is found.
     */
    fun detect(photo: Bitmap): Float? = detectBlackBox(photo) ?: detectDateBox(photo)

    /** Second pass with looser limits, only around the line found on similar photos. */
    fun detectNear(photo: Bitmap, line: Float): Float? = detectDateBox(photo, line, 0.55f, 0.006f)

    private fun detectBlackBox(photo: Bitmap): Float? {
        val w = photo.width
        val h = photo.height
        val pixels = IntArray(w * h)
        photo.getPixels(pixels, 0, w, 0, 0, w, h)

        fun dark(p: Int) = (p shr 16 and 255) < 34 && (p shr 8 and 255) < 34 && (p and 255) < 34

        val runs = IntArray(h)
        val share = FloatArray(h)
        for (y in h / 2 until h) {
            var current = 0
            var total = 0
            for (x in 0 until w) {
                if (dark(pixels[y * w + x])) {
                    current++
                    total++
                    if (current > runs[y]) runs[y] = current
                } else current = 0
            }
            share[y] = total.toFloat() / w
        }

        // The box must reach close to the bottom of the photo.
        if ((h * 85 / 100 until h).none { runs[it] > w * 0.45f }) return null

        for (start in h / 2 until h * 92 / 100) {
            if (runs[start] < w * 0.45f) continue
            val below = (start until minOf(h, start + h / 10) step 2).toList()
            if (below.count { share[it] > 0.12f } < below.size * 0.8f) continue
            var top = start
            while (top > h / 2 && runs[top - 1] > w * 0.2f) top--
            return (top - maxOf(4, h / 200)).toFloat() / h
        }
        return null
    }

    /** The see-through dark box with white date text in the bottom-right corner. */
    private fun detectDateBox(
        photo: Bitmap,
        near: Float? = null,
        minShare: Float = 0.8f,
        minWhite: Float = 0.012f
    ): Float? {
        val w = 800
        val h = maxOf(1, photo.height * w / photo.width)
        val small = Bitmap.createScaledBitmap(photo, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== photo) small.recycle()

        fun grey(x: Int, y: Int): Float {
            val p = pixels[y * w + x]
            return 0.299f * (p shr 16 and 255) + 0.587f * (p shr 8 and 255) + 0.114f * (p and 255)
        }

        val left = w * 70 / 100
        val right = w * 97 / 100
        var bestRow = -1
        var bestShare = 0f
        var from = maxOf(3, h * 6 / 10)
        var to = h - h * 6 / 100
        if (near != null) {
            // Only look close to where similar photos have their box.
            val row = (near * h).toInt()
            from = maxOf(from, row - h * 3 / 100)
            to = minOf(to, row + h * 4 / 100)
        }
        for (y in from until to) {
            var darker = 0
            for (x in left until right) {
                val above = grey(x, y - 3)
                val below = grey(x, y + 3)
                if (above > 40 && below < above * 0.8f && below > above * 0.2f) darker++
            }
            val share = darker.toFloat() / (right - left)
            if (share < minShare || share <= bestShare) continue
            var white = 0
            var total = 0
            for (row in y + 4 until h - 2) {
                for (x in left until right) {
                    total++
                    if (grey(x, row) > 200) white++
                }
            }
            if (total == 0 || white.toFloat() / total !in minWhite..0.35f) continue
            bestRow = y
            bestShare = share
        }
        return if (bestRow < 0) null else (bestRow - maxOf(4, h / 200)).toFloat() / h
    }

    /** Copies an uncropped photo byte for byte, so the Cropped album holds the whole set. */
    private fun copyWhole(ctx: Context, uri: Uri) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName(ctx, uri))
            put(MediaStore.Images.Media.MIME_TYPE, ctx.contentResolver.getType(uri) ?: "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Cropped")
        }
        val target = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create the file")
        try {
            val input = ctx.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Could not read the image")
            input.use { source ->
                val output = ctx.contentResolver.openOutputStream(target)
                    ?: throw IllegalStateException("Could not save")
                output.use { source.copyTo(it) }
            }
        } catch (e: Throwable) {
            ctx.contentResolver.delete(target, null, null)
            throw e
        }
    }

    private fun displayName(ctx: Context, uri: Uri): String =
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "photo_${System.currentTimeMillis()}.jpg"

    /** Saves the top [keep] part of the photo at full resolution to Pictures/Cropped. */
    fun saveCropped(ctx: Context, uri: Uri, keep: Float) {
        if (keep >= 0.999f) return copyWhole(ctx, uri)
        val photo = load(ctx, uri)
        val height = (photo.height * keep).toInt().coerceIn(1, photo.height)
        val result = Bitmap.createBitmap(photo, 0, 0, photo.width, height)
        val png = ctx.contentResolver.getType(uri) == "image/png"
        val name = displayName(ctx, uri).substringBeforeLast('.') + "_cropped" + if (png) ".png" else ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Cropped")
        }
        val target = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create the file")
        val format = if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val written = ctx.contentResolver.openOutputStream(target)?.use { result.compress(format, 97, it) }
        if (result !== photo) result.recycle()
        photo.recycle()
        if (written != true) {
            ctx.contentResolver.delete(target, null, null)
            throw IllegalStateException("Could not save")
        }
    }
}
