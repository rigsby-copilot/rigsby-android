package com.rigsby.operator.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * A 3x3 pattern pad that behaves like Android's: dots are numbered 0-8 row by row, and
 * crossing an unused dot on a straight line between two dots selects it too.
 *
 * Invisible by default so nobody nearby can see the pattern: no lines and no highlighted
 * dots, only a short vibration as each dot is picked up.
 */
class PatternView(context: Context, private val onComplete: (List<Int>) -> Unit) : View(context) {
    private val selected = mutableListOf<Int>()
    private var finger: PointF? = null

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GRAY }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(26, 115, 232) }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(160, 26, 115, 232)
        strokeCap = Paint.Cap.ROUND
    }

    fun reset() {
        selected.clear()
        finger = null
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(size, size)
    }

    private fun cell() = minOf(width, height) / 3f

    private fun center(dot: Int) = PointF((dot % 3 + 0.5f) * cell(), (dot / 3 + 0.5f) * cell())

    var visible: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (!visible) {
            for (dot in 0..8) {
                val c = center(dot)
                canvas.drawCircle(c.x, c.y, cell() * 0.07f, dotPaint)
            }
            return
        }
        linePaint.strokeWidth = cell() * 0.08f
        for (i in 1 until selected.size) {
            val a = center(selected[i - 1])
            val b = center(selected[i])
            canvas.drawLine(a.x, a.y, b.x, b.y, linePaint)
        }
        val last = selected.lastOrNull()
        val f = finger
        if (last != null && f != null) {
            val a = center(last)
            canvas.drawLine(a.x, a.y, f.x, f.y, linePaint)
        }
        for (dot in 0..8) {
            val c = center(dot)
            if (dot in selected) canvas.drawCircle(c.x, c.y, cell() * 0.12f, activePaint)
            else canvas.drawCircle(c.x, c.y, cell() * 0.07f, dotPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                selected.clear()
                track(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> track(event.x, event.y)
            MotionEvent.ACTION_UP -> {
                finger = null
                invalidate()
                if (selected.isNotEmpty()) onComplete(selected.toList())
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun track(x: Float, y: Float) {
        finger = PointF(x, y)
        for (dot in 0..8) {
            if (dot in selected) continue
            val c = center(dot)
            if (hypot(c.x - x, c.y - y) < cell() * 0.3f) add(dot)
        }
        invalidate()
    }

    private fun add(dot: Int) {
        val last = selected.lastOrNull()
        if (last != null) {
            val (r1, c1) = last / 3 to last % 3
            val (r2, c2) = dot / 3 to dot % 3
            if ((r1 + r2) % 2 == 0 && (c1 + c2) % 2 == 0) {
                val middle = (r1 + r2) / 2 * 3 + (c1 + c2) / 2
                if (middle !in selected) selected.add(middle)
            }
        }
        selected.add(dot)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
}
