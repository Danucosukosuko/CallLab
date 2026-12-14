package com.danucosukosuko.calllab

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.TextView

/** Utilidades de interfaz (todo se construye en código, sin layouts XML). */
object Ui {
    const val BG = 0xFF121A24.toInt()
    const val CARD = 0xFF1E2A38.toInt()
    const val TEXT = Color.WHITE
    const val MUTED = 0xFF9AA7B5.toInt()
    const val ORANGE = 0xFFFF8A00.toInt()
    const val GREEN = 0xFF2E9D4A.toInt()
    const val RED = 0xFFD83A3A.toInt()
    const val BLUE = 0xFF3A7BD8.toInt()

    fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    fun rounded(ctx: Context, color: Int, radiusDp: Int = 16): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = ctx.dp(radiusDp).toFloat()
        }

    fun text(ctx: Context, s: String, sizeSp: Float = 16f, color: Int = TEXT, bold: Boolean = false) =
        TextView(ctx).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    fun button(ctx: Context, label: String, color: Int, sizeSp: Float = 16f, onClick: () -> Unit) =
        Button(ctx).apply {
            text = label
            textSize = sizeSp
            isAllCaps = false
            setTextColor(TEXT)
            background = rounded(ctx, color, 14)
            gravity = Gravity.CENTER
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    fun duration(sec: Long): String = "%d:%02d".format(sec / 60, sec % 60)
}
