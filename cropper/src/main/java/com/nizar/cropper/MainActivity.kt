package com.nizar.cropper

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlin.concurrent.thread

/**
 * Cuts the black info box off the bottom of many photos, for presentations.
 * Copies go to Pictures/Cropped; originals are not changed.
 */
class MainActivity : ComponentActivity() {

    private lateinit var choose: Button
    private lateinit var status: TextView
    private lateinit var results: LinearLayout

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        if (list.isNotEmpty()) process(list)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        choose = Button(this).apply {
            text = "Choose photos"
            setOnClickListener { picker.launch(arrayOf("image/jpeg", "image/png")) }
        }
        status = TextView(this).apply {
            text = "1. Tap Choose photos.\n2. Long-press the first photo, tap the others, then tap Open or Select.\n" +
                "3. Cropping starts by itself and the results appear below.\n\nCopies are saved in Pictures/Cropped."
            textSize = 16f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 32, 0, 0)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
            addView(choose)
            addView(status)
        }
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(results)
        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun process(list: List<Uri>) {
        choose.isEnabled = false
        results.removeAllViews()
        status.text = "Working on ${list.size} photo(s)..."
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        thread {
            var cropped = 0
            val skipped = mutableListOf<Int>()
            val failed = mutableListOf<Int>()
            val stamp = System.currentTimeMillis()
            list.forEachIndexed { i, uri ->
                try {
                    val photo = load(uri)
                    val cut = cutLine(photo)
                    if (cut == null) {
                        skipped.add(i + 1)
                        show("Photo ${i + 1}: no black box found, not saved", photo, null)
                    } else {
                        val result = Bitmap.createBitmap(photo, 0, 0, photo.width, cut)
                        val saved = save(result, "crop_${stamp}_${i + 1}.jpg")
                        cropped++
                        show("Photo ${i + 1}: cropped and saved (tap to open)", result, saved)
                    }
                } catch (_: Throwable) {
                    failed.add(i + 1)
                }
                runOnUiThread { status.text = "Processed ${i + 1} / ${list.size}" }
            }
            runOnUiThread {
                status.text = "DONE\nCropped: $cropped (in Pictures/Cropped)\n" +
                    "No box found: ${skipped.size} ${skipped.joinToString()}\n" +
                    "Failed: ${failed.size} ${failed.joinToString()}"
                choose.isEnabled = true
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    /** Adds a small preview to the screen. */
    private fun show(caption: String, bmp: Bitmap, saved: Uri?) {
        val width = 600
        val small = Bitmap.createScaledBitmap(bmp, width, maxOf(1, bmp.height * width / bmp.width), true)
        runOnUiThread {
            results.addView(TextView(this).apply {
                text = caption
                setPadding(0, 32, 0, 8)
            })
            results.addView(ImageView(this).apply {
                adjustViewBounds = true
                setImageBitmap(small)
                if (saved != null) setOnClickListener {
                    try {
                        startActivity(
                            Intent(Intent.ACTION_VIEW)
                                .setDataAndType(saved, "image/jpeg")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        )
                    } catch (_: Exception) {
                        status.text = "Open your gallery app and look for the Cropped album."
                    }
                }
            })
        }
    }

    private fun load(uri: Uri): Bitmap {
        val turn = contentResolver.openInputStream(uri)?.use {
            when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            ?: throw IllegalStateException("Could not read the image")
        if (turn == 0f) return bmp
        val m = Matrix().apply { postRotate(turn) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    /** Height to keep, or null when there is no wide black box near the bottom. */
    private fun cutLine(photo: Bitmap): Int? {
        val w = photo.width
        val h = photo.height
        val row = IntArray(w)

        fun read(y: Int) = photo.getPixels(row, 0, w, 0, y, w, 1)
        fun dark(p: Int) = (p shr 16 and 255) < 30 && (p shr 8 and 255) < 30 && (p and 255) < 30
        fun longestRun(y: Int): Int {
            read(y)
            var best = 0
            var current = 0
            for (p in row) {
                current = if (dark(p)) current + 1 else 0
                if (current > best) best = current
            }
            return best
        }
        fun darkShare(y: Int): Float {
            read(y)
            return row.count { dark(it) }.toFloat() / w
        }

        for (start in (h * 6 / 10) until (h * 9 / 10)) {
            if (longestRun(start) < w * 0.45f) continue
            val below = (start until minOf(h, start + h / 10) step 2).toList()
            if (below.count { darkShare(it) > 0.12f } < below.size * 0.8f) continue
            var top = start
            while (top > 0 && longestRun(top - 1) > w * 0.2f) top--
            return top - maxOf(4, h / 200)
        }
        return null
    }

    private fun save(bmp: Bitmap, name: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Cropped")
        }
        val target = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create the file")
        val written = contentResolver.openOutputStream(target)?.use {
            bmp.compress(Bitmap.CompressFormat.JPEG, 97, it)
        }
        if (written != true) {
            contentResolver.delete(target, null, null)
            throw IllegalStateException("Could not save")
        }
        return target
    }
}
