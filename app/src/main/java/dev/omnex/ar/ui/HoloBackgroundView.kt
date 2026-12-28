/*
 * OMNEX AR — animated menu backdrop.
 * A slow horizon grid, pulsing arena rings and a scan sweep. Drawn on canvas at the display
 * refresh rate only while attached and visible; zero allocations inside onDraw after warm-up.
 */
package dev.omnex.ar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

class HoloBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = 0x3322D3EE
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val sweepPaint = Paint().apply {
        color = 0x2222D3EE
    }
    private var startNanos = 0L
    private var horizonShader: Shader? = null

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        setBackgroundColor(UiKit.BG)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startNanos = System.nanoTime()
        postInvalidateOnAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        horizonShader = LinearGradient(
            0f, h * 0.35f, 0f, h.toFloat(),
            intArrayOf(0xFF05060A.toInt(), 0xFF081322.toInt(), 0xFF0A1B2E.toInt()),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        paint.shader = horizonShader
    }

    private fun elapsedSeconds(): Float {
        if (startNanos == 0L) startNanos = System.nanoTime()
        return ((System.nanoTime() - startNanos) / 1_000_000_000.0).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val t = elapsedSeconds()

        paint.shader = horizonShader
        canvas.drawRect(0f, 0f, w, h, paint)

        // Horizon perspective grid, bottom third of the screen.
        val horizonY = h * 0.72f
        val gridLines = 14
        for (i in 0..gridLines) {
            val x = w * i / gridLines
            val drift = ((t * 0.05f) % 1f) * w / gridLines
            canvas.drawLine(x + drift, h, w * 0.5f + (x - w * 0.5f) * 0.25f, horizonY, gridPaint)
        }
        for (i in 1..8) {
            val p = ((i + (t * 0.35f) % 1f) / 8f).coerceIn(0f, 1f)
            val y = horizonY + (h - horizonY) * p * p
            canvas.drawLine(0f, y, w, y, gridPaint)
        }

        // Pulsing arena rings above the horizon.
        val cx = w * 0.5f
        val cy = h * 0.28f
        for (ring in 0..2) {
            val phase = ((t * 0.25f + ring / 3f) % 1f)
            val radius = w * (0.12f + phase * 0.55f)
            val alpha = ((1f - phase) * 140f).toInt().coerceIn(0, 255)
            paint.color = Color.argb(alpha, 34, 211, 238)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f + (1f - phase) * 3f
            canvas.drawCircle(cx, cy, radius, paint)
        }
        paint.style = Paint.Style.FILL

        // Scan sweep.
        val sweepY = ((t * 0.18f) % 1f) * h
        sweepPaint.color = 0x1822D3EE
        canvas.drawRect(0f, sweepY, w, sweepY + 2f, sweepPaint)

        // Corner brackets.
        ringPaint.color = 0x6622D3EE
        val m = 18f
        val len = 34f
        canvas.drawLine(m, m, m + len, m, ringPaint)
        canvas.drawLine(m, m, m, m + len, ringPaint)
        canvas.drawLine(w - m, m, w - m - len, m, ringPaint)
        canvas.drawLine(w - m, m, w - m, m + len, ringPaint)
        canvas.drawLine(m, h - m, m + len, h - m, ringPaint)
        canvas.drawLine(m, h - m, m, h - m - len, ringPaint)
        canvas.drawLine(w - m, h - m, w - m - len, h - m, ringPaint)
        canvas.drawLine(w - m, h - m, w - m, h - m - len, ringPaint)

        if (isAttachedToWindow) postInvalidateOnAnimation()
    }
}
