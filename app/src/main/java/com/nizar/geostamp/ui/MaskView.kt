package com.nizar.geostamp.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.nizar.geostamp.render.WatermarkRemover
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Shows the sample photo and lets the user mark the watermark with a finger. */
class MaskView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private var fullWidth = 0
    private var fullHeight = 0
    private val marks = mutableListOf<WatermarkRemover.Mark>()
    private var current: WatermarkRemover.Mark? = null
    private var startX = 0f
    private var startY = 0f
    private val area = RectF()

    var brush = false
    var locked = false
    var showMarks = true
        set(value) { field = value; invalidate() }

    /** [bmp] may be a scaled-down copy; marks are stored in full-size pixels. */
    fun setPhoto(bmp: Bitmap, width: Int, height: Int) {
        bitmap = bmp
        if (width != fullWidth || height != fullHeight) marks.clear()
        fullWidth = width
        fullHeight = height
        invalidate()
    }

    fun undo() {
        marks.removeLastOrNull()
        invalidate()
    }

    fun clearAll() {
        bitmap = null
        fullWidth = 0
        fullHeight = 0
        marks.clear()
        invalidate()
    }

    fun selection(): WatermarkRemover.Selection? =
        if (marks.isEmpty()) null
        else WatermarkRemover.Selection(marks.toList(), fullWidth, fullHeight)

    private fun layoutArea() {
        val scale = min(width.toFloat() / fullWidth, height.toFloat() / fullHeight)
        val w = fullWidth * scale
        val h = fullHeight * scale
        area.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        layoutArea()
        canvas.drawBitmap(bmp, null, area, null)
        if (!showMarks) return
        canvas.save()
        canvas.clipRect(area)
        canvas.translate(area.left, area.top)
        canvas.scale(area.width() / fullWidth, area.height() / fullHeight)
        (marks + listOfNotNull(current)).forEach {
            canvas.drawPath(it.path, WatermarkRemover.paintFor(it, 0x88FF0000.toInt()))
        }
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null || locked || !showMarks) return false
        layoutArea()
        val toFull = fullWidth / area.width()
        val x = ((event.x - area.left) * toFull).coerceIn(0f, fullWidth.toFloat())
        val y = ((event.y - area.top) * toFull).coerceIn(0f, fullHeight.toFloat())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                startX = x
                startY = y
                val width = if (brush) 20 * resources.displayMetrics.density * toFull else 0f
                val path = Path().apply { moveTo(x, y); if (brush) lineTo(x + 0.1f, y) }
                current = WatermarkRemover.Mark(path, width)
            }
            MotionEvent.ACTION_MOVE -> current?.let {
                if (it.width > 0) {
                    it.path.lineTo(x, y)
                } else {
                    it.path.reset()
                    it.path.addRect(
                        min(startX, x), min(startY, y), max(startX, x), max(startY, y),
                        Path.Direction.CW
                    )
                }
            }
            MotionEvent.ACTION_UP -> {
                current?.let {
                    val tapOnly = it.width == 0f && (abs(x - startX) < 4 || abs(y - startY) < 4)
                    if (!tapOnly) marks.add(it)
                }
                current = null
            }
            MotionEvent.ACTION_CANCEL -> current = null
        }
        invalidate()
        return true
    }
}
