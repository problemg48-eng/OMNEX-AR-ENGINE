/*
 * OMNEX AR — in-game HUD overlay.
 * Drawn on top of the GL surface: crosshair, health, timer, team score, tracking/latency
 * telemetry, respawn countdown, hit markers, off-screen contact arrow driven by the motion
 * detector, virtual joystick and fire control. Touch is owned by GameActivity; this view
 * only renders the state it is handed.
 */
package dev.omnex.ar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import dev.omnex.ar.engine.Team

class HudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    // --- state written by GameActivity (game thread) ---
    @Volatile var health: Int = 100
    @Volatile var alive: Boolean = true
    @Volatile var respawnSeconds: Int = 0
    @Volatile var remainingSeconds: Int = 0
    @Volatile var cyanScore: Int = 0
    @Volatile var magentaScore: Int = 0
    @Volatile var soloScore: Int = 0
    @Volatile var localKills: Int = 0
    @Volatile var localDeaths: Int = 0
    @Volatile var team: Team = Team.NONE
    @Volatile var statusLine: String = ""
    @Volatile var fps: Int = 0
    @Volatile var latencyMs: Int = 0
    @Volatile var countdown: Int = -1
    @Volatile var banner: String? = null
    @Volatile var hitMarkerUntil: Long = 0L
    @Volatile var damageFlashUntil: Long = 0L
    @Volatile var killFeedUntil: Long = 0L
    @Volatile var killFeedText: String = ""
    @Volatile var motionBearing: Float = 0f
    @Volatile var motionActive: Boolean = false
    @Volatile var joystickVisible: Boolean = true
    @Volatile var joystickX: Float = 0f
    @Volatile var joystickY: Float = 0f
    @Volatile var firePressed: Boolean = false
    @Volatile var fireCooldown: Float = 0f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = UiKit.MONO
        textAlign = Paint.Align.LEFT
    }
    private val textCenter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = UiKit.MONO
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val path = Path()

    fun requestRedraw() = postInvalidateOnAnimation()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val density = resources.displayMetrics.density
        val now = System.currentTimeMillis()

        // Damage flash border
        if (now < damageFlashUntil) {
            val alpha = (120 * ((damageFlashUntil - now) / 320f)).toInt().coerceIn(0, 120)
            fill.color = Color.argb(alpha, 255, 71, 87)
            canvas.drawRect(0f, 0f, w, h, fill)
        }

        drawCrosshair(canvas, w, h, density, now)
        drawTopBar(canvas, w, density)
        drawTelemetry(canvas, w, h, density)
        drawHealth(canvas, w, h, density)
        drawJoystick(canvas, w, h, density)
        drawFireControl(canvas, w, h, density)
        drawMotionArrow(canvas, w, h, density)
        drawKillFeed(canvas, w, h, density, now)
        drawBanner(canvas, w, h, density)
    }

    private fun drawCrosshair(canvas: Canvas, w: Float, h: Float, d: Float, now: Long) {
        val cx = w / 2f
        val cy = h / 2f
        val gap = 8f * d
        val len = 12f * d
        val hit = now < hitMarkerUntil
        val color = when {
            hit -> 0xFFFF4D6D.toInt()
            !alive -> 0xFF56657A.toInt()
            else -> UiKit.CYAN
        }
        stroke.color = color
        stroke.strokeWidth = 2.2f * d
        stroke.alpha = if (alive) 235 else 120
        canvas.drawLine(cx - gap - len, cy, cx - gap, cy, stroke)
        canvas.drawLine(cx + gap, cy, cx + gap + len, cy, stroke)
        canvas.drawLine(cx, cy - gap - len, cx, cy - gap, stroke)
        canvas.drawLine(cx, cy + gap, cx, cy + gap + len, stroke)
        stroke.strokeWidth = 1.4f * d
        canvas.drawCircle(cx, cy, gap + len + 4f * d, stroke)
        if (hit) {
            stroke.color = 0xFFFF4D6D.toInt()
            stroke.strokeWidth = 2.6f * d
            val r = (gap + 6f * d)
            canvas.drawLine(cx - r, cy - r, cx - r * 0.45f, cy - r * 0.45f, stroke)
            canvas.drawLine(cx + r, cy - r, cx + r * 0.45f, cy - r * 0.45f, stroke)
            canvas.drawLine(cx - r, cy + r, cx - r * 0.45f, cy + r * 0.45f, stroke)
            canvas.drawLine(cx + r, cy + r, cx + r * 0.45f, cy + r * 0.45f, stroke)
        }
        stroke.alpha = 255
    }

    private fun drawTopBar(canvas: Canvas, w: Float, d: Float) {
        val top = 14f * d
        val boxW = w - 28f * d
        rect.set(14f * d, top, 14f * d + boxW, top + 40f * d)
        fill.color = 0xB30A1220.toInt()
        canvas.drawRoundRect(rect, 8f * d, 8f * d, fill)
        stroke.color = 0xFF1E3A5F.toInt()
        stroke.strokeWidth = 1.2f * d
        canvas.drawRoundRect(rect, 8f * d, 8f * d, stroke)

        val minutes = remainingSeconds / 60
        val seconds = remainingSeconds % 60
        textCenter.textSize = 18f * d
        textCenter.color = UiKit.TEXT
        textCenter.textAlign = Paint.Align.CENTER
        canvas.drawText(String.format("%02d:%02d", minutes, seconds), w / 2f, top + 27f * d, textCenter)

        text.textSize = 13f * d
        text.color = UiKit.CYAN
        text.textAlign = Paint.Align.LEFT
        canvas.drawText("CYAN $cyanScore", 26f * d, top + 26f * d, text)

        text.color = UiKit.MAGENTA
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText("$magentaScore MAGENTA", w - 26f * d, top + 26f * d, text)
        if (team == Team.NONE) {
            text.color = UiKit.AMBER
            text.textAlign = Paint.Align.CENTER
            canvas.drawText("SOLO $soloScore", w / 2f, top + 56f * d, text)
        }
    }

    private fun drawTelemetry(canvas: Canvas, w: Float, h: Float, d: Float) {
        text.textAlign = Paint.Align.LEFT
        text.textSize = 11f * d
        text.color = UiKit.TEXT_DIM
        canvas.drawText(statusLine.take(48), 16f * d, h - 62f * d, text)
        text.color = if (latencyMs in 1..90) UiKit.LIME else if (latencyMs > 90) UiKit.AMBER else UiKit.TEXT_DIM
        canvas.drawText("RTT ${latencyMs}ms · ${fps}fps · K $localKills / D $localDeaths", 16f * d, h - 46f * d, text)
    }

    private fun drawHealth(canvas: Canvas, w: Float, h: Float, d: Float) {
        val barW = 210f * d
        val barH = 10f * d
        val x = 18f * d
        val y = h - 34f * d
        rect.set(x, y, x + barW, y + barH)
        fill.color = 0x99101822.toInt()
        canvas.drawRoundRect(rect, 5f * d, 5f * d, fill)
        val fraction = (health.coerceIn(0, 100)) / 100f
        val color = when {
            fraction > 0.6f -> 0xFF22D3EE.toInt()
            fraction > 0.3f -> UiKit.AMBER
            else -> UiKit.DANGER
        }
        rect.set(x, y, x + barW * fraction, y + barH)
        fill.color = color
        canvas.drawRoundRect(rect, 5f * d, 5f * d, fill)
        text.textSize = 12f * d
        text.color = UiKit.TEXT
        text.textAlign = Paint.Align.LEFT
        canvas.drawText("INTEGRITY $health", x, y - 6f * d, text)
    }

    private fun drawJoystick(canvas: Canvas, w: Float, h: Float, d: Float) {
        if (!joystickVisible) return
        val cx = 96f * d
        val cy = h - 150f * d
        val radius = 54f * d
        stroke.color = 0x8022D3EE.toInt()
        stroke.strokeWidth = 2f * d
        canvas.drawCircle(cx, cy, radius, stroke)
        fill.color = 0x331D2836
        canvas.drawCircle(cx, cy, radius, fill)
        fill.color = 0xCC22D3EE.toInt()
        canvas.drawCircle(cx + joystickX * radius * 0.7f, cy - joystickY * radius * 0.7f, 18f * d, fill)
    }

    private fun drawFireControl(canvas: Canvas, w: Float, h: Float, d: Float) {
        val cx = w - 86f * d
        val cy = h - 128f * d
        val radius = 50f * d
        fill.color = if (firePressed) 0x6622D3EE else 0x22FFFFFF
        canvas.drawCircle(cx, cy, radius, fill)
        stroke.color = if (alive) UiKit.CYAN else 0xFF56657A.toInt()
        stroke.strokeWidth = 3f * d
        canvas.drawCircle(cx, cy, radius, stroke)
        if (fireCooldown > 0f) {
            stroke.color = 0xFFFFB020.toInt()
            canvas.drawArc(RectF(cx - radius, cy - radius, cx + radius, cy + radius), -90f, 360f * fireCooldown, false, stroke)
        }
        textCenter.textSize = 12f * d
        textCenter.color = UiKit.TEXT
        canvas.drawText("FIRE", cx, cy + 5f * d, textCenter)
    }

    private fun drawMotionArrow(canvas: Canvas, w: Float, h: Float, d: Float) {
        if (!motionActive) return
        val cx = w / 2f
        val cy = h * 0.36f
        val half = 9f * d
        val offset = motionBearing * 70f * d
        path.reset()
        path.moveTo(cx + offset, cy - half)
        path.lineTo(cx + offset + half, cy + half)
        path.lineTo(cx + offset - half, cy + half)
        path.close()
        fill.color = 0xCC7CFF6B.toInt()
        canvas.drawPath(path, fill)
        textCenter.textSize = 10f * d
        textCenter.color = UiKit.LIME
        canvas.drawText("MOTION", cx + offset, cy - half - 6f * d, textCenter)
    }

    private fun drawKillFeed(canvas: Canvas, w: Float, h: Float, d: Float, now: Long) {
        if (killFeedText.isEmpty()) return
        val remaining = killFeedUntil - now
        if (remaining <= 0) return
        val alpha = (255 * (remaining / 2500f)).toInt().coerceIn(0, 255)
        textCenter.textSize = 14f * d
        textCenter.color = Color.argb(alpha, 255, 176, 32)
        canvas.drawText(killFeedText, w / 2f, h * 0.62f, textCenter)
    }

    private fun drawBanner(canvas: Canvas, w: Float, h: Float, d: Float) {
        if (countdown >= 0) {
            textCenter.textSize = 96f * d
            textCenter.color = UiKit.CYAN
            canvas.drawText(countdown.toString(), w / 2f, h / 2f, textCenter)
        }
        banner?.let { message ->
            textCenter.textSize = 18f * d
            textCenter.color = UiKit.TEXT
            canvas.drawText(message, w / 2f, h * 0.42f, textCenter)
        }
        if (!alive && respawnSeconds > 0) {
            rect.set(w / 2f - 150f * d, h / 2f - 46f * d, w / 2f + 150f * d, h / 2f + 56f * d)
            fill.color = 0xB305070B.toInt()
            canvas.drawRoundRect(rect, 10f * d, 10f * d, fill)
            textCenter.textSize = 20f * d
            textCenter.color = UiKit.DANGER
            canvas.drawText("OFFLINE", w / 2f, h / 2f, textCenter)
            textCenter.textSize = 14f * d
            textCenter.color = UiKit.TEXT
            canvas.drawText("RECONSTRUCTING IN ${respawnSeconds}s", w / 2f, h / 2f + 30f * d, textCenter)
        }
    }
}
