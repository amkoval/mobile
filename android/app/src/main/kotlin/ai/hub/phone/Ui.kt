package ai.hub.phone

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LeadingMarginSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

/** The app's look: colours and the few building blocks its screens share. */
object Palette {
    val background = Color.rgb(0x0D, 0x12, 0x24)
    val card = Color.rgb(0x1A, 0x21, 0x3B)
    val line = Color.rgb(0x2C, 0x35, 0x58)
    val text = Color.rgb(0xF3, 0xF5, 0xFF)
    val muted = Color.rgb(0xA9, 0xB2, 0xD0)
    val accent = Color.rgb(0x8B, 0x7D, 0xFF)
    /** The filled buttons. */
    val button = Color.rgb(0x5B, 0x4B, 0xE0)
    val green = Color.rgb(0x4A, 0xDE, 0x80)
    val amber = Color.rgb(0xFB, 0xBF, 0x24)
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun Context.icon(id: Int, color: Int = Palette.text, sizeDp: Int = 24): ImageView = ImageView(this).apply {
    setImageResource(id)
    imageTintList = ColorStateList.valueOf(color)
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

fun Context.text(value: CharSequence, size: Float = 16f, color: Int = Palette.text, bold: Boolean = false): TextView = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(color)
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

fun Context.rounded(color: Int, radiusDp: Int = 20, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radiusDp).toFloat()
    if (stroke != null) setStroke(dp(1), stroke)
}

fun pressable(shape: Drawable): Drawable = RippleDrawable(ColorStateList.valueOf(Color.argb(0x40, 0xFF, 0xFF, 0xFF)), shape, null)

/** A screen's content. Vertical from the start: the orientation decides how wide the views added to it become. */
fun Context.column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

/** A rounded group of rows. */
fun Context.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = rounded(Palette.card, stroke = Palette.line)
    setPadding(dp(16), dp(8), dp(16), dp(8))
}

fun LinearLayout.gap(heightDp: Int) = addView(View(context), LinearLayout.LayoutParams(1, context.dp(heightDp)))

fun Context.section(title: String): TextView = text(title, 13f, Palette.muted, bold = true).apply { setPadding(dp(4), dp(20), 0, dp(8)) }

/** A card with room inside, for one thing on its own. */
fun Context.box(): LinearLayout = card().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }

/** Adds [view] full width with a gap above it, as one card of a list. */
fun LinearLayout.addSpaced(view: View) = addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })

/** The line that says what became of the last tap; hidden until [say] shows it. */
fun Context.banner(selectable: Boolean = false): TextView = text("", 14f).apply {
    background = rounded(Palette.card, 16, Palette.line)
    setPadding(dp(16), dp(12), dp(16), dp(12))
    visibility = View.GONE
    if (selectable) setTextIsSelectable(true)
}

/** Shows [value] in a [banner]; [toTop] scrolls the screen up to it, also when the user tapped far down the list. */
fun TextView.say(value: String, toTop: Boolean = false) {
    text = value
    visibility = View.VISIBLE
    if (toTop) (parent?.parent as? ScrollView)?.let { scroll -> scroll.post { scroll.smoothScrollTo(0, 0) } }
}

/** Something that went wrong or needs care, such as why the hub refused an answer; it can be copied. */
fun Context.warning(value: String, size: Float = 14f): TextView = text(value, size, Palette.amber).apply { setTextIsSelectable(true) }

/** A text field in the app's look. */
fun Context.input(hint: String, type: Int): EditText = EditText(this).apply {
    this.hint = hint
    contentDescription = hint
    inputType = type
    setTextColor(Palette.text)
    setHintTextColor(Palette.muted)
    background = rounded(Palette.background, 12, Palette.line)
    setPadding(dp(14), dp(12), dp(14), dp(12))
}

/**
 * Blocking work off the main thread, one job at a time. The result comes back on the main thread, and only while the
 * screen still exists: a reply that arrives after the user left it has nowhere to go.
 */
class OneAtATime(private val activity: Activity) {
    var busy = false
        private set

    /** Starts [work] and hands its result to [then]; returns false, doing nothing, while another job runs. */
    fun <T> start(work: () -> T, then: (Result<T>) -> Unit): Boolean {
        if (busy) return false
        busy = true
        thread {
            val result = runCatching(work)
            activity.runOnUiThread {
                busy = false
                if (!activity.isDestroyed) then(result)
            }
        }
        return true
    }
}

/** A wide filled button. */
fun Context.action(label: String, primary: Boolean = true, onClick: () -> Unit): TextView =
    text(label, 16f, Palette.text, bold = true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(52)
        background = pressable(if (primary) rounded(Palette.button, 16) else rounded(Palette.card, 16, Palette.line))
        asButton(onClick)
    }

/** Makes a plain view act and read as a button. */
fun View.asButton(onClick: () -> Unit) {
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = android.widget.Button::class.java.name
        }
    }
}

/** Steps to do in this order. Lines after the first start below the words, and a screen reader says that it is a list. */
fun Context.numbered(steps: List<String>): LinearLayout = column().apply {
    accessibilityDelegate = describe { it.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(steps.size, 1, false)) }
    steps.forEachIndexed { i, step ->
        val number = "${i + 1}.  "
        val line = text("", 16f)
        line.text = SpannableString(number + step).apply { setSpan(LeadingMarginSpan.Standard(0, line.paint.measureText(number).toInt()), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        line.accessibilityDelegate = describe { it.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(i, 1, 0, 1, false)) }
        if (i > 0) gap(10)
        addView(line)
    }
}

@Suppress("DEPRECATION") // The constructors that replace obtain need Android 11.
private fun describe(what: (AccessibilityNodeInfo) -> Unit) = object : View.AccessibilityDelegate() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        what(info)
    }
}

/** A row with a title, a line below it and whatever goes on the right. */
fun Context.row(title: String, detail: TextView?, end: View?, onClick: (() -> Unit)? = null): LinearLayout = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    minimumHeight = dp(64)
    setPadding(0, dp(8), 0, dp(8))
    val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    words.addView(text(title, 16f, bold = true))
    detail?.let(words::addView)
    addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })
    end?.let { addView(it) }
    if (onClick != null) {
        background = pressable(rounded(Color.TRANSPARENT, 12))
        asButton(onClick)
    }
}

/** Puts [column] on the screen: scrolling, clear of the system bars and of the keyboard. */
fun Activity.show(column: LinearLayout) {
    column.setPadding(dp(20), dp(12), dp(20), dp(24))
    val scroll = ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(Palette.background)
        addView(column, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                @Suppress("DEPRECATION")
                insets.consumeSystemWindowInsets()
            }
        }
    }
    setContentView(scroll)
}

/** The top of a sub-screen: a back arrow and its title. */
fun Activity.titleBar(title: String): LinearLayout = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    val back = icon(R.drawable.ic_back).apply {
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = pressable(rounded(Palette.card, 24))
        contentDescription = "Back"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        asButton { finish() }
    }
    addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
    addView(text(title, 24f, bold = true).apply { setPadding(dp(16), 0, 0, 0) })
}
