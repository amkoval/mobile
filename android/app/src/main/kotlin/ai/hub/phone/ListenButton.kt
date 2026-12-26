package ai.hub.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View

/** The app's main control: one large round button that switches listening on and off. */
@SuppressLint("ViewConstructor")
class ListenButton(context: Context, onClick: () -> Unit) : View(context) {
    var listening = false
        set(value) {
            field = value
            contentDescription = if (value) "Stop listening" else "Start listening"
            removeCallbacks(frame)
            if (value && isAttachedToWindow) post(frame)
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    /** The width and state that the fill's gradient was made for. */
    private var gradientFor = -1L
    private val mic = context.getDrawable(R.drawable.ic_mic)!!.mutate()
    private val stop = context.getDrawable(R.drawable.ic_stop)!!.mutate()

    /** Redraws the pulse about 30 times a second, only while listening and on screen. */
    private val frame = object : Runnable {
        override fun run() {
            if (!listening || !isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) return
            invalidate()
            postDelayed(this, 33)
        }
    }

    init {
        listening = false
        asButton(onClick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (listening) post(frame)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frame)
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // At most 38% of the screen's height, so the buttons below still fit on a small phone.
        val side = minOf(MeasureSpec.getSize(widthMeasureSpec), context.dp(312), (resources.displayMetrics.heightPixels * 0.38f).toInt().coerceAtLeast(context.dp(180)))
        setMeasuredDimension(side, side)
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        val scale = if (isPressed) 0.96f else 1f
        scaleX = scale
        scaleY = scale
    }

    override fun onDraw(canvas: Canvas) {
        val c = width / 2f
        val radius = width * 0.40f
        val from = if (listening) Color.rgb(0x10, 0xB9, 0x81) else Color.rgb(0x7C, 0x6C, 0xFF)
        val to = if (listening) Color.rgb(0x04, 0x78, 0x57) else Color.rgb(0x1D, 0x6F, 0xD8)
        val pulse = if (listening && ValueAnimator.areAnimatorsEnabled()) (SystemClock.uptimeMillis() % 1800) / 1800f else 0.5f
        ring.color = from
        ring.alpha = 0x22
        canvas.drawCircle(c, c, radius + width * 0.05f, ring)
        ring.alpha = if (listening) ((1 - pulse) * 0x50).toInt() else 0x12
        canvas.drawCircle(c, c, radius + width * 0.10f * (if (listening) pulse else 1f), ring)
        // The pulse redraws 30 times a second: the gradient is made again only when the size or the state changed.
        val key = width.toLong() shl 1 or if (listening) 1L else 0L
        if (key != gradientFor) {
            fill.shader = LinearGradient(c - radius, c - radius, c + radius, c + radius, from, to, Shader.TileMode.CLAMP)
            gradientFor = key
        }
        canvas.drawCircle(c, c, radius, fill)

        val icon = if (listening) stop else mic
        val half = (width * 0.13f).toInt()
        val top = (width * 0.26f).toInt()
        icon.setTint(Color.WHITE)
        icon.setBounds((c - half).toInt(), top, (c + half).toInt(), top + 2 * half)
        icon.draw(canvas)
        label.textSize = width * 0.078f
        canvas.drawText(if (listening) "Stop" else "Start", c, width * 0.625f, label)
        canvas.drawText("listening", c, width * 0.715f, label)
    }
}
