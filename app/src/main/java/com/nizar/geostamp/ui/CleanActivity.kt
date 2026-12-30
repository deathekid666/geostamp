package com.nizar.geostamp.ui

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.nizar.geostamp.R
import com.nizar.geostamp.data.PhotoImporter
import com.nizar.geostamp.render.WatermarkRemover
import kotlin.concurrent.thread

/**
 * Removes the same watermark from many photos (for photos you own or may edit).
 * Results are new files in Pictures/GeoStamp-Cleaned; originals are not touched.
 */
class CleanActivity : AppCompatActivity() {

    private var uris: List<Uri> = emptyList()
    private var previewing = false
    private var busy = false

    private lateinit var view: MaskView
    private lateinit var status: TextView
    private lateinit var buttons: List<Button>

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            Toast.makeText(this@CleanActivity, "Please wait until processing ends", Toast.LENGTH_SHORT).show()
        }
    }

    // The document picker has no photo-count limit, unlike the photo picker.
    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        if (list.isNotEmpty()) {
            uris = list
            view.clearAll()
            showSample()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_clean)
        view = findViewById(R.id.maskView)
        status = findViewById(R.id.status)
        val choose = findViewById<Button>(R.id.choose)
        val mode = findViewById<Button>(R.id.mode)
        val undo = findViewById<Button>(R.id.undo)
        val preview = findViewById<Button>(R.id.previewBtn)
        val apply = findViewById<Button>(R.id.apply)
        buttons = listOf(choose, mode, undo, preview, apply)
        onBackPressedDispatcher.addCallback(this, back)

        choose.setOnClickListener { picker.launch(arrayOf("image/jpeg", "image/png")) }
        mode.setOnClickListener {
            view.brush = !view.brush
            mode.text = if (view.brush) "Mode: Brush" else "Mode: Box"
        }
        undo.setOnClickListener { if (previewing) showSample() else view.undo() }
        preview.setOnClickListener { if (previewing) showSample() else showPreview() }
        apply.setOnClickListener { applyToAll() }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        back.isEnabled = value
        view.locked = value
        buttons.forEach { it.isEnabled = !value }
        if (value) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun exifOf(uri: Uri): ExifInterface? = try {
        contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
    } catch (_: Exception) {
        null
    }

    private fun degrees(exif: ExifInterface?) =
        when (exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }

    /** Full-resolution, upright, editable copy of a photo. */
    private fun load(uri: Uri, exif: ExifInterface?): Bitmap {
        val opts = BitmapFactory.Options().apply { inMutable = true }
        val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw IllegalStateException("Could not read the image")
        val turn = degrees(exif)
        if (turn == 0) return bmp
        val m = Matrix().apply { postRotate(turn.toFloat()) }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        bmp.recycle()
        return rotated
    }

    private fun showSample() {
        val uri = uris.firstOrNull() ?: return
        previewing = false
        findViewById<Button>(R.id.previewBtn).text = "Preview"
        setBusy(true)
        thread {
            try {
                val exif = exifOf(uri)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                val turn = degrees(exif)
                val swap = turn == 90 || turn == 270
                val w = if (swap) bounds.outHeight else bounds.outWidth
                val h = if (swap) bounds.outWidth else bounds.outHeight
                val small = PhotoImporter.decodeSampled(this, uri, 2048)
                val upright = if (turn == 0) small else Bitmap.createBitmap(
                    small, 0, 0, small.width, small.height,
                    Matrix().apply { postRotate(turn.toFloat()) }, true
                )
                runOnUiThread {
                    view.setPhoto(upright, w, h)
                    view.showMarks = true
                    status.text = "${uris.size} photo(s). Mark the watermark, then tap Preview."
                    setBusy(false)
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    status.text = "Cannot open the first photo: ${e.message}"
                    setBusy(false)
                }
            }
        }
    }

    private fun showPreview() {
        val selection = view.selection() ?: return toast("Mark the watermark first")
        setBusy(true)
        status.text = "Making preview..."
        thread {
            try {
                val bmp = load(uris.first(), exifOf(uris.first()))
                WatermarkRemover.remove(bmp, selection)
                val scale = minOf(1f, 2048f / maxOf(bmp.width, bmp.height))
                val small = Bitmap.createScaledBitmap(
                    bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true
                )
                val w = bmp.width
                val h = bmp.height
                runOnUiThread {
                    view.setPhoto(small, w, h)
                    view.showMarks = false
                    previewing = true
                    findViewById<Button>(R.id.previewBtn).text = "Edit marks"
                    status.text = "Preview. Tap Apply to all, or Edit marks."
                    setBusy(false)
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    status.text = "Preview failed: ${e.message}"
                    setBusy(false)
                }
            }
        }
    }

    private fun nameOf(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "photo_${System.currentTimeMillis()}"

    private fun save(bmp: Bitmap, name: String, png: Boolean, source: ExifInterface?) {
        val base = name.substringBeforeLast('.')
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, base + if (png) ".png" else ".jpg")
            put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/GeoStamp-Cleaned")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val target = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create the output file")
        try {
            val format = if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val written = contentResolver.openOutputStream(target)?.use { bmp.compress(format, 97, it) }
            check(written == true) { "Could not write the output file" }
            if (!png && source != null) copyExif(source, target)
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(target, values, null, null)
        } catch (e: Throwable) {
            contentResolver.delete(target, null, null)
            throw e
        }
    }

    /** Keeps date, camera and location tags. Orientation is already applied to the pixels. */
    private fun copyExif(source: ExifInterface, target: Uri) {
        try {
            contentResolver.openFileDescriptor(target, "rw")?.use { fd ->
                val out = ExifInterface(fd.fileDescriptor)
                listOf(
                    ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL,
                    ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
                    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
                    ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF
                ).forEach { tag -> source.getAttribute(tag)?.let { out.setAttribute(tag, it) } }
                out.saveAttributes()
            }
        } catch (_: Exception) {
            // Metadata is optional; the cleaned photo is still saved.
        }
    }

    private fun applyToAll() {
        val selection = view.selection() ?: return toast("Mark the watermark first")
        val list = uris
        setBusy(true)
        thread {
            var ok = 0
            val failed = mutableListOf<String>()
            list.forEachIndexed { i, uri ->
                var name = "photo ${i + 1}"
                try {
                    name = nameOf(uri)
                    val exif = exifOf(uri)
                    val bmp = load(uri, exif)
                    try {
                        WatermarkRemover.remove(bmp, selection)
                        save(bmp, name, contentResolver.getType(uri) == "image/png", exif)
                    } finally {
                        bmp.recycle()
                    }
                    ok++
                } catch (e: Throwable) {
                    failed.add("$name: ${e.message}")
                }
                runOnUiThread {
                    status.text = "Processed ${i + 1} / ${list.size}  (saved $ok, failed ${failed.size})"
                }
            }
            runOnUiThread {
                setBusy(false)
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this)
                        .setTitle("Saved $ok, failed ${failed.size}")
                        .setMessage(
                            "Cleaned photos are in Pictures/GeoStamp-Cleaned." +
                                if (failed.isEmpty()) "" else "\n\n" + failed.joinToString("\n")
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
