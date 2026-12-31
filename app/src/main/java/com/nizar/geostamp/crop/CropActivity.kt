package com.nizar.geostamp.crop

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * 1. Choose photos. 2. Review each crop line (tap a photo to adjust it). 3. Save.
 * Copies go to Pictures/Cropped; originals are not changed.
 */
class CropActivity : ComponentActivity() {

    private class Item(val uri: Uri, val thumb: Bitmap?, var auto: Float?) {
        var keep = auto ?: 1f
    }

    private val items = mutableListOf<Item>()
    private var busy = false
    private var editing = -1
    private var done = false
    private var changed = false

    private lateinit var title: TextView
    private lateinit var progress: ProgressBar
    private lateinit var help: TextView
    private lateinit var grid: GridView
    private lateinit var choose: Button
    private lateinit var save: Button
    private lateinit var bulk: Button
    private lateinit var main: LinearLayout
    private lateinit var editor: LinearLayout
    private lateinit var editorTitle: TextView
    private lateinit var cropView: CropView

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        if (list.isNotEmpty()) analyse(list)
    }

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (editing >= 0) closeEditor()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }

    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 16f
        setOnClickListener { action() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        views.forEach { addView(it, LinearLayout.LayoutParams(0, dp(56), 1f)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = label(22f).apply { text = "Crop photos" }
        help = label(16f, Color.LTGRAY)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            visibility = View.GONE
        }
        grid = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = dp(4)
            verticalSpacing = dp(4)
            adapter = this@CropActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> if (!busy) openEditor(pos) }
        }
        choose = button("Choose photos") { picker.launch(arrayOf("image/jpeg", "image/png")) }
        bulk = button("Bulk crop (same cut for many)") { bulkDialog() }
        save = button("Save") { if (done) openGallery() else saveAll() }

        main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(help)
            addView(progress)
            addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(choose, LinearLayout.LayoutParams(-1, dp(56)))
            addView(bulk, LinearLayout.LayoutParams(-1, dp(56)))
            addView(save, LinearLayout.LayoutParams(-1, dp(56)))
        }

        editorTitle = label(16f)
        cropView = CropView(this).apply {
            onChange = { value ->
                items.getOrNull(editing)?.keep = value
                changed = true
                describe()
            }
        }
        editor = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(editorTitle)
            addView(cropView, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(row(
                button("▲ Cut more") { items.getOrNull(editing)?.let { setKeep(it.keep - 0.01f) } },
                button("▼ Cut less") { items.getOrNull(editing)?.let { setKeep(it.keep + 0.01f) } }
            ))
            addView(button("Save this photo") { saveOne() }, LinearLayout.LayoutParams(-1, dp(56)))
            addView(button("Use this line on all photos with no box") { copyLine() },
                LinearLayout.LayoutParams(-1, dp(56)))
            addView(row(
                button("Keep whole photo") { setKeep(1f) },
                button("Auto line") { items.getOrNull(editing)?.let { setKeep(it.auto ?: 1f) } }
            ))
            addView(row(
                button("Previous") { openEditor(editing - 1) },
                button("All photos") { closeEditor() },
                button("Next") { openEditor(editing + 1) }
            ))
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF121212.toInt())
            fitsSystemWindows = true
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(main)
            addView(editor)
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, back)
        start()
    }

    private fun start() {
        help.text = "1. Choose photos (long-press the first one to select many)\n" +
            "2. Check the red areas. Tap a photo to move its line\n" +
            "3. Save. Your originals are not changed"
        refresh()
    }

    private fun refresh() {
        done = false
        val total = items.count { it.thumb != null }
        val cut = items.count { it.thumb != null && it.keep < 0.999f }
        save.text = if (total == 0) "Save all" else "SAVE ALL $total ($cut cropped)"
        save.isEnabled = !busy && total > 0
        bulk.isEnabled = !busy && total > 0
        choose.isEnabled = !busy
        adapter.notifyDataSetChanged()
    }

    private fun setBusy(value: Boolean, max: Int = 0) {
        busy = value
        progress.visibility = if (value) View.VISIBLE else View.GONE
        progress.max = max
        progress.progress = 0
        if (value) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refresh()
    }

    private fun analyse(list: List<Uri>) {
        items.clear()
        setBusy(true, list.size)
        thread {
            list.forEachIndexed { i, uri ->
                val item = try {
                    val photo = Photos.load(this, uri, 2048)
                    val auto = Photos.detect(photo)
                    val width = 270
                    val thumb = Bitmap.createScaledBitmap(
                        photo, width, maxOf(1, photo.height * width / photo.width), true
                    ).copy(Bitmap.Config.RGB_565, false)
                    Item(uri, thumb, auto)
                } catch (_: Throwable) {
                    Item(uri, null, null)
                }
                runOnUiThread {
                    items.add(item)
                    progress.progress = i + 1
                    help.text = "Looking for the black box: ${i + 1} / ${list.size}"
                    adapter.notifyDataSetChanged()
                }
            }
            runOnUiThread { help.text = "Second pass: comparing similar photos..." }
            secondPass()
            runOnUiThread {
                setBusy(false)
                val found = items.count { it.auto != null }
                val broken = items.count { it.thumb == null }
                help.text = "Box found on $found of ${items.size}. " +
                    "Not found on ${items.size - found - broken}" +
                    (if (broken > 0) ", $broken unreadable" else "") +
                    ".\nCheck them, tap any photo to adjust, then Save."
            }
        }
    }

    /**
     * Photos of the same shape usually carry the same stamp at the same height. Use the lines
     * already found to search again in the photos where nothing was detected.
     */
    private fun secondPass() {
        // Runs on the analysis thread, after all items have been posted to the screen thread.
        val latch = CountDownLatch(1)
        var snapshot = emptyList<Item>()
        runOnUiThread {
            snapshot = items.toList()
            latch.countDown()
        }
        latch.await()
        val groups = snapshot.filter { it.thumb != null }
            .groupBy { Math.round(it.thumb!!.height * 20f / it.thumb.width) }
        for (group in groups.values) {
            val lines = group.mapNotNull { it.auto }.sorted()
            if (lines.isEmpty()) continue
            val typical = lines[lines.size / 2]
            for (item in group.filter { it.auto == null }) {
                try {
                    val photo = Photos.load(this, item.uri, 2048)
                    val line = Photos.detectNear(photo, typical) ?: continue
                    runOnUiThread {
                        item.auto = line
                        item.keep = line
                        adapter.notifyDataSetChanged()
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun openEditor(position: Int) {
        val item = items.getOrNull(position) ?: return
        if (item.thumb == null) return
        editing = position
        back.isEnabled = true
        main.visibility = View.GONE
        editor.visibility = View.VISIBLE
        cropView.photo = item.thumb
        cropView.keep = item.keep
        describe()
        thread {
            try {
                val sharp = Photos.load(this, item.uri, 2048)
                runOnUiThread { if (editing == position) cropView.photo = sharp }
            } catch (_: Throwable) {
            }
        }
    }

    private fun describe() {
        val item = items.getOrNull(editing) ?: return
        editorTitle.text = "Photo ${editing + 1} of ${items.size}: " +
            (if (item.keep >= 0.999f) "kept whole" else "red part will be cut") +
            "\nDrag up or down to move the line"
    }

    private fun setKeep(value: Float) {
        val item = items.getOrNull(editing) ?: return
        item.keep = value.coerceIn(0.3f, 1f)
        changed = true
        cropView.keep = item.keep
        describe()
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun saveOne() {
        val item = items.getOrNull(editing) ?: return
        val keep = item.keep
        thread {
            val message = try {
                Photos.saveCropped(this, item.uri, keep)
                "Saved in the Cropped album"
            } catch (e: Throwable) {
                "Could not save: ${e.message}"
            }
            runOnUiThread { toast(message) }
        }
    }

    private fun copyLine() {
        val source = items.getOrNull(editing) ?: return
        if (source.keep >= 0.999f) return toast("Move the line up first")
        val targets = items.filter { it !== source && it.auto == null && it.thumb != null }
        targets.forEach { it.keep = source.keep }
        changed = true
        toast("Line copied to ${targets.size} photo(s). Check them in All photos.")
    }

    /** Cut the same share from the bottom of many photos at once. */
    private fun bulkDialog() {
        var percent = 20
        val text = label(18f).apply { this.text = "Cut $percent% from the bottom" }
        val slider = SeekBar(this).apply {
            max = 40
            progress = percent
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    percent = value
                    text.text = "Cut $percent% from the bottom"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(text)
            addView(slider)
        }
        fun apply(onlyUndetected: Boolean) {
            items.filter { it.thumb != null && (!onlyUndetected || it.auto == null) }
                .forEach { it.keep = 1f - percent / 100f }
            refresh()
            help.text = "Check the red areas, then tap SAVE ALL."
        }
        AlertDialog.Builder(this)
            .setTitle("Bulk crop")
            .setView(box)
            .setPositiveButton("All photos") { _, _ -> apply(false) }
            .setNeutralButton("Only no-box photos") { _, _ -> apply(true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun closeEditor() {
        editing = -1
        back.isEnabled = false
        cropView.photo = null
        editor.visibility = View.GONE
        main.visibility = View.VISIBLE
        if (changed) refresh() else adapter.notifyDataSetChanged()
        changed = false
    }

    private fun saveAll() {
        val list = items.withIndex().filter { it.value.thumb != null }
        setBusy(true, list.size)
        thread {
            var saved = 0
            val failed = mutableListOf<Int>()
            list.forEachIndexed { i, (index, item) ->
                try {
                    Photos.saveCropped(this, item.uri, item.keep)
                    saved++
                } catch (_: Throwable) {
                    failed.add(index + 1)
                }
                runOnUiThread {
                    progress.progress = i + 1
                    help.text = "Saving ${i + 1} / ${list.size}"
                }
            }
            runOnUiThread {
                setBusy(false)
                help.text = "Done. Saved $saved in the Cropped album." +
                    (if (failed.isEmpty()) "" else "\nFailed: ${failed.joinToString()}")
                save.text = "Open gallery"
                save.isEnabled = true
                done = true
            }
        }
    }

    private fun openGallery() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI))
        } catch (_: Exception) {
            help.text = "Open your gallery app and look for the Cropped album."
        }
    }

    private val adapter = object : BaseAdapter() {
        private val shade = Paint().apply { color = 0x99D32F2F.toInt() }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = convertView as? FrameLayout ?: FrameLayout(this@CropActivity).apply {
                layoutParams = AbsListView.LayoutParams(-1, dp(170))
                addView(ImageView(context), FrameLayout.LayoutParams(-1, -1))
                addView(label(12f).apply { setBackgroundColor(0xCC000000.toInt()) },
                    FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            }
            val item = items[position]
            val image = cell.getChildAt(0) as ImageView
            val badge = cell.getChildAt(1) as TextView
            // The whole photo is shown, so nothing about the cut is hidden.
            image.setImageBitmap(item.thumb?.let { thumb ->
                if (item.keep >= 0.999f) thumb else thumb.copy(Bitmap.Config.RGB_565, true).also {
                    Canvas(it).drawRect(0f, it.height * item.keep, it.width.toFloat(), it.height.toFloat(), shade)
                }
            })
            badge.text = "${position + 1}. " + when {
                item.thumb == null -> "Cannot read"
                item.keep >= 0.999f && item.auto == null -> "No box found"
                item.keep >= 0.999f -> "Kept whole"
                item.keep == item.auto -> "Auto"
                else -> "Adjusted"
            }
            return cell
        }
    }
}
