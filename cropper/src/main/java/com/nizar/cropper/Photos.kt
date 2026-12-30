package com.nizar.cropper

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
    fun detect(photo: Bitmap): Float? {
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

    private fun displayName(ctx: Context, uri: Uri): String =
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "photo_${System.currentTimeMillis()}.jpg"

    /** Saves the top [keep] part of the photo at full resolution to Pictures/Cropped. */
    fun saveCropped(ctx: Context, uri: Uri, keep: Float) {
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
