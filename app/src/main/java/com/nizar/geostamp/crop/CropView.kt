package com.nizar.geostamp.crop

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/** A photo with a draggable crop line. Everything in the shaded part is removed. */
class CropView(context: Context) : View(context) {

    var keep = 1f
        set(value) {
            field = value.coerceIn(0.3f, 1f)
            invalidate()
        }
    var photo: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }
    var onChange: (Float) -> Unit = {}

    private val dp = resources.displayMetrics.density
    private val shade = Paint().apply { color = 0x99D32F2F.toInt() }
    private val line = Paint().apply { color = 0xFFFFEB3B.toInt(); strokeWidth = 3 * dp; isAntiAlias = true }
    private val area = RectF()
    private var lastY = 0f

    private fun layoutArea(bmp: Bitmap) {
        val margin = 16 * dp
        val scale = minOf(width.toFloat() / bmp.width, (height - 2 * margin) / bmp.height)
        val w = bmp.width * scale
        val h = bmp.height * scale
        area.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = photo ?: return
        layoutArea(bmp)
        canvas.drawBitmap(bmp, null, area, null)
        val y = area.top + area.height() * keep
        canvas.drawRect(area.left, y, area.right, area.bottom, shade)
        canvas.drawLine(area.left, y, area.right, y, line)
        canvas.drawCircle(area.centerX(), y, 14 * dp, line)
    }

    /** Dragging anywhere moves the line by the same distance, so the finger need not cover it. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bmp = photo ?: return false
        layoutArea(bmp)
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            keep += (event.y - lastY) / area.height()
            onChange(keep)
        }
        lastY = event.y
        return true
    }
}
