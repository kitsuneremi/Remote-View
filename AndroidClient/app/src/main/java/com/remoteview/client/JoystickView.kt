package com.remoteview.client

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

class JoystickView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA10242B.toInt()
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD18E0D9.toInt()
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 3
    }
    private val stickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEE18E0D9.toInt()
        style = Paint.Style.FILL
    }
    private val stick = PointF()
    private var active = false
    var onAxisChanged: ((Float, Float) -> Unit)? = null

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val centerX = width / 2f
        val centerY = height / 2f
        val radius = outerRadius()
        canvas.drawCircle(centerX, centerY, radius, basePaint)
        canvas.drawCircle(centerX, centerY, radius, ringPaint)
        val stickRadius = radius * 0.34f
        val offsetX = if (active) stick.x else 0f
        val offsetY = if (active) stick.y else 0f
        canvas.drawCircle(centerX + offsetX, centerY + offsetY, stickRadius, stickPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                active = true
                val centerX = width / 2f
                val centerY = height / 2f
                val radius = outerRadius() * 0.66f
                var dx = event.x - centerX
                var dy = event.y - centerY
                val distance = hypot(dx, dy)
                if (distance > radius) {
                    dx = dx / distance * radius
                    dy = dy / distance * radius
                }
                stick.set(dx, dy)
                onAxisChanged?.invoke(dx / radius, dy / radius)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active = false
                stick.set(0f, 0f)
                onAxisChanged?.invoke(0f, 0f)
                invalidate()
                return true
            }
        }
        return true
    }

    private fun outerRadius(): Float = minOf(width, height) * 0.46f
}
