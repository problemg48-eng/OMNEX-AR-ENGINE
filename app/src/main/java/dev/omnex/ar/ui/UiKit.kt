/*
 * OMNEX AR — shared UI kit.
 * Every screen is built in code (no layout XML) so the whole interface derives from one
 * palette + spacing scale and there is no theme drift between screens.
 */
package dev.omnex.ar.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

object UiKit {
    const val CYAN = 0xFF22D3EE.toInt()
    const val MAGENTA = 0xFFFF3D9A.toInt()
    const val AMBER = 0xFFFFB020.toInt()
    const val LIME = 0xFF7CFF6B.toInt()
    const val BG = 0xFF05060A.toInt()
    const val PANEL = 0xFF0C1320.toInt()
    const val PANEL_STROKE = 0xFF1E3A5F.toInt()
    const val TEXT = 0xFFE6F1FF.toInt()
    const val TEXT_DIM = 0xFF7C93AD.toInt()
    const val DANGER = 0xFFFF4757.toInt()

    val MONO: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    val MONO_REGULAR: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    fun panelDrawable(context: Context, fill: Int = PANEL, stroke: Int = PANEL_STROKE, radiusDp: Float = 10f, strokeDp: Float = 1.2f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(fill)
            setStroke(dp(context, strokeDp), stroke)
        }

    fun ripple(context: Context, normal: Int, pressed: Int, radiusDp: Float = 10f, stroke: Int = PANEL_STROKE): RippleDrawable {
        val content = panelDrawable(context, normal, stroke, radiusDp)
        return RippleDrawable(ColorStateList.valueOf(pressed), content, null)
    }

    fun button(
        context: Context,
        text: String,
        accent: Int = CYAN,
        outlined: Boolean = false,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        this.text = text
        typeface = MONO
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(if (outlined) accent else Color.BLACK)
        letterSpacing = 0.12f
        isAllCaps = true
        val fill = if (outlined) 0xFF0A1420.toInt() else accent
        background = ripple(context, fill, accent or 0x33000000, 10f, if (outlined) accent else accent)
        val padV = dp(context, 14f)
        val padH = dp(context, 18f)
        setPadding(padH, padV, padH, padV)
        isClickable = true
        isFocusable = true
        minimumHeight = dp(context, 50f)
        setOnClickListener { onClick() }
    }

    fun title(context: Context, text: String, sizeSp: Float = 26f, color: Int = TEXT): TextView = TextView(context).apply {
        this.text = text
        typeface = MONO
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        letterSpacing = 0.18f
    }

    fun label(context: Context, text: String, sizeSp: Float = 12f, color: Int = TEXT_DIM): TextView = TextView(context).apply {
        this.text = text
        typeface = MONO_REGULAR
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        letterSpacing = 0.06f
    }

    fun column(context: Context, paddingDp: Float = 20f): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(context, paddingDp)
        setPadding(p, p, p, p)
    }

    fun spacer(context: Context, heightDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, heightDp))
    }

    fun divider(context: Context, color: Int = PANEL_STROKE): View = View(context).apply {
        setBackgroundColor(color)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 1f)).apply {
            topMargin = dp(context, 12f)
            bottomMargin = dp(context, 12f)
        }
    }

    fun row(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /**
     * Standard screen scaffold: animated holo backdrop behind the content. Every menu-style
     * screen uses this so the backdrop never blocks input and always fills the window.
     */
    fun holoScreen(context: Context, content: View): android.widget.FrameLayout {
        val root = android.widget.FrameLayout(context)
        root.addView(
            HoloBackgroundView(context),
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        root.addView(
            content,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        return root
    }
}
