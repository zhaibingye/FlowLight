package io.github.zhaibingye.flowlight.receiver

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.roundToInt

/** Logical coordinates preserve the TV safe area independently of the Android density. */
internal class Stage(context: Context) : FrameLayout(context) {
    private var scale = 1f
    private var leftInset = 0
    private var topInset = 0

    fun reset(background: Boolean = true) {
        removeAllViews()
        scale = minOf(width / 1600f, height / 900f)
        leftInset = (width - px(1600)) / 2
        topInset = (height - px(900)) / 2
        setBackgroundColor(Color.BLACK)
        if (background) {
            addView(Beams(context))
            place(ImageView(context).apply { setImageResource(R.drawable.flow_mark) }, 66, 39, 86, 86)
            label(context.getString(R.string.brand), 163, 38, 552, 84, 39, strong = true)
        }
    }

    fun px(units: Int) = (units * scale).roundToInt()

    fun <V : View> place(view: V, x: Int, y: Int, w: Int, h: Int): V {
        addView(view, LayoutParams(px(w), px(h)).apply {
            leftMargin = leftInset + px(x)
            topMargin = topInset + px(y)
        })
        return view
    }

    fun label(
        value: String, x: Int, y: Int, w: Int, h: Int, size: Int,
        color: Int = Color.WHITE, strong: Boolean = false, gravity: Int = Gravity.START,
    ) = place(TextView(context).apply {
        text = value
        this.gravity = gravity or Gravity.CENTER_VERTICAL
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        if (strong) typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setHorizontallyScrolling(false)
    }, x, y, w, h)

    fun action(
        text: String, x: Int, y: Int, w: Int, h: Int, size: Int,
        filled: Boolean = false, callback: () -> Unit,
    ): TextView = label(text, x, y, w, h, size, strong = true, gravity = Gravity.CENTER).apply {
        id = View.generateViewId()
        isFocusable = true
        isFocusableInTouchMode = false
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(0xff203cc8.toInt(), 4))
            addState(intArrayOf(android.R.attr.state_focused), shape(0xff395bff.toInt(), 4))
            addState(intArrayOf(), shape(if (filled) 0xff2546db.toInt() else 0x171c3359, 0))
        }
        setOnClickListener { callback() }
    }

    private fun shape(color: Int, border: Int) = GradientDrawable().apply {
        cornerRadius = px(20).toFloat()
        setColor(color)
        if (border > 0) setStroke(maxOf(1, px(border)), ColorStateList.valueOf(Color.WHITE))
    }
}

/** No clock or animation here. Gradients are recorded once into a display list. */
private class Beams(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fan = Path().apply {
        moveTo(-20f, 775f)
        lineTo(1600f, 92f)
        lineTo(1600f, 160f)
        lineTo(838f, 880f)
        lineTo(695f, 652f)
        close()
    }
    private val blue = Path().apply {
        moveTo(-20f, 775f)
        lineTo(410f, 240f)
        lineTo(830f, 634f)
        close()
    }
    private val ray = LinearGradient(0f, 770f, 1600f, 108f, intArrayOf(
        0xff00f8ff.toInt(), 0xff0063eb.toInt(), 0xff071453.toInt(),
        0xff100e55.toInt(), 0xff7226fd.toInt()
    ), floatArrayOf(0f, .18f, .4f, .69f, 1f), Shader.TileMode.CLAMP)
    private val glow = RadialGradient(36f, 764f, 520f, 0xff00eaff.toInt(), 0x000027eb, Shader.TileMode.CLAMP)
    private val edge = LinearGradient(1000f, 345f, 1570f, 108f, 0x00000fff, 0xffb67dff.toInt(), Shader.TileMode.CLAMP)
    private val shade = LinearGradient(0f, 150f, 0f, 824f,
        intArrayOf(0x0002071c, 0x0002071c, 0xef02071c.toInt()), floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP)

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xff02071c.toInt())
        canvas.scale(width / 1600f, height / 900f)
        paint.shader = ray
        canvas.drawPath(fan, paint)
        paint.shader = shade
        canvas.drawRect(0f, 0f, 1600f, 900f, paint)
        paint.shader = glow
        canvas.drawPath(blue, paint)
        paint.shader = edge
        paint.strokeWidth = 3f
        canvas.drawLine(-20f, 775f, 1600f, 92f, paint)
    }
}
