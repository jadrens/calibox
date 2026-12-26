package dev.calibox.android.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.*
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.*
import android.view.View.MeasureSpec
import android.view.View.OnTouchListener
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.widget.TextView.OnEditorActionListener
import dev.calibox.android.R
import java.util.*
import kotlin.math.max
import kotlin.math.min

/** Small view factory so the pages can be built in code without AndroidX.  */
internal object Ui {
    fun dp(context: Context, value: Float): Int {
        return Math.round(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()
            )
        )
    }

    fun color(context: Context?, res: Int): Int {
        return Theme.color(checkNotNull(context), res)
    }

    fun rounded(color: Int, radius: Float): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(color)
        shape.setCornerRadius(radius)
        return shape
    }

    fun ripple(context: Context?, content: Drawable?, radius: Float): Drawable {
        return RippleDrawable(
            ColorStateList.valueOf(color(context, R.color.app_ripple)),
            content, rounded(-0x1, radius)
        )
    }

    fun clickable(view: View, radiusDp: Float) {
        val background = view.getBackground()
        view.setBackground(
            ripple(
                view.getContext(), background,
                dp(view.getContext(), radiusDp).toFloat()
            )
        )
        view.setClickable(true)
        view.setFocusable(true)
    }

    fun vertical(context: Context?): LinearLayout {
        val layout = LinearLayout(context)
        layout.setOrientation(LinearLayout.VERTICAL)
        return layout
    }

    fun horizontal(context: Context?): LinearLayout {
        val layout = LinearLayout(context)
        layout.setOrientation(LinearLayout.HORIZONTAL)
        layout.setGravity(Gravity.CENTER_VERTICAL)
        return layout
    }

    /** Section cards; list cards use [LIST_RADIUS] and nodes [NODE_RADIUS], as in the dashboard.  */
    const val CARD_RADIUS: Float = 14f
    const val LIST_RADIUS: Float = 12f
    const val NODE_RADIUS: Float = 8f

    /** Flat surface with a hairline border: layers are told apart by tone, not by shadow.  */
    @JvmOverloads
    fun outlined(
        context: Context, fill: Int, radiusDp: Float,
        stroke: Int = color(context, R.color.app_outline), strokeDp: Float = 1f
    ): GradientDrawable {
        val shape = rounded(fill, dp(context, radiusDp).toFloat())
        shape.setStroke(max(1, dp(context, strokeDp)), stroke)
        return shape
    }

    /** The background of a card in a list.  */
    fun surface(context: Context): GradientDrawable {
        return outlined(context, color(context, R.color.app_surface), LIST_RADIUS)
    }

    fun card(context: Context): LinearLayout {
        val card = vertical(context)
        val pad = dp(context, 16f)
        card.setPadding(pad, pad, pad, pad)
        card.setBackground(outlined(context, color(context, R.color.app_surface), CARD_RADIUS))
        return card
    }

    /** Soft shadow that follows the rounded background, like FlClash's e1 surface.  */
    fun elevate(view: View, dp: Float) {
        view.setOutlineProvider(ViewOutlineProvider.BACKGROUND)
        view.setElevation(dp(view.getContext(), dp).toFloat())
        if (Build.VERSION.SDK_INT >= 28) {
            view.setOutlineAmbientShadowColor(0x33000000)
            view.setOutlineSpotShadowColor(0x40000000)
        }
    }

    /**
     * Elastic press: the view sinks a little under the finger and springs back on release.
     * Clicks still go through, since the listener never consumes the event.
     */
    // The listener only animates and never consumes the event, so performClick still runs.
    @SuppressLint("ClickableViewAccessibility")
    fun <T : View> press(view: T): T {
        view.setOnTouchListener(OnTouchListener { v: View?, event: MotionEvent? ->
            when (event!!.getActionMasked()) {
                MotionEvent.ACTION_DOWN -> {
                    if (!v!!.isEnabled()) return@OnTouchListener false
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(110)
                        .setInterpolator(DecelerateInterpolator()).start()
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v!!.animate().scaleX(1f).scaleY(1f).setDuration(320)
                    .setInterpolator(OvershootInterpolator(3f)).start()

                else -> {}
            }
            false
        })
        return view
    }

    /** Cards of a page rise in one after another, as LibChecker and FlClash lists do.  */
    fun stagger(column: ViewGroup) {
        var shown = 0
        for (i in 0..<column.getChildCount()) {
            val child = column.getChildAt(i)
            if (child.getVisibility() != View.VISIBLE) continue
            child.animate().cancel()
            child.setAlpha(0f)
            child.setTranslationY(dp(column.getContext(), 24f).toFloat())
            child.animate().alpha(1f).translationY(0f).setStartDelay(min(shown, 6) * 45L)
                .setDuration(340).setInterpolator(DecelerateInterpolator(2f))
                .withEndAction(Runnable { child.animate().setStartDelay(0) }).start()
            shown++
        }
    }

    /** Big tabular figure with a small, quiet unit: "12.4 MB/s" → 12.4 large, MB/s small.  */
    fun figure(context: Context?, value: String): CharSequence {
        val space = value.lastIndexOf(' ')
        if (space <= 0) return value
        val text = SpannableString(value)
        text.setSpan(RelativeSizeSpan(0.5f), space, value.length, 0)
        text.setSpan(
            ForegroundColorSpan(
                color(context, R.color.app_on_surface_variant)
            ), space, value.length, 0
        )
        return text
    }

    /** Height and fade animation for showing or hiding a block inside a card.  */
    fun expand(view: View, open: Boolean) {
        view.animate().cancel()
        val running = view.getTag(R.id.ui_height_animator)
        if (running is Animator) running.cancel()
        val params = view.getLayoutParams()
        val from = if (view.getVisibility() == View.VISIBLE) view.getHeight() else 0
        var to = 0
        if (open) {
            val parent = view.getParent() as View?
            val width =
                if (parent == null) 0 else parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight()
            view.measure(
                MeasureSpec.makeMeasureSpec(max(width, 0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            to = view.getMeasuredHeight()
            view.setVisibility(View.VISIBLE)
        }
        val animator = ValueAnimator.ofInt(from, to)
        animator.setDuration((if (open) 300 else 240).toLong())
        animator.setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
        animator.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? ->
            params.height = a!!.getAnimatedValue() as Int
            view.setLayoutParams(params)
        })
        view.setAlpha(if (open) 0f else 1f)
        view.animate().alpha(if (open) 1f else 0f).setDuration((if (open) 260 else 160).toLong())
            .setStartDelay((if (open) 60 else 0).toLong()).start()
        animator.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(a: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(a: Animator) {
                view.setTag(R.id.ui_height_animator, null)
                if (cancelled) return
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT
                view.setLayoutParams(params)
                if (!open) view.setVisibility(View.GONE)
                view.animate().setStartDelay(0)
            }
        })
        view.setTag(R.id.ui_height_animator, animator)
        animator.start()
    }


    /** Card heading: a tonal icon tile followed by the title.  */
    fun cardTitle(context: Context, iconRes: Int, value: CharSequence?): LinearLayout {
        val row = horizontal(context)
        val icon = icon(context, iconRes, R.color.app_on_secondary_container, 36f)
        val pad = dp(context, 8f)
        icon.setPadding(pad, pad, pad, pad)
        icon.setBackground(rounded(color(context, R.color.app_secondary_container), dp(context, 10f).toFloat()))
        val iconParams = LinearLayout.LayoutParams(dp(context, 36f), dp(context, 36f))
        iconParams.rightMargin = dp(context, 12f)
        row.addView(icon, iconParams)
        val title = title(context, value)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        row.addView(single(title), weight(1f))
        row.setPadding(0, 0, 0, dp(context, 4f))
        return row
    }

    /**
     * Folds a card built with [.cardTitle] into its heading row. The open state is kept
     * per key, so sections people use stay open across launches.
     */
    fun collapsible(context: Context, card: LinearLayout, key: String, openByDefault: Boolean): LinearLayout {
        val heading = card.getChildAt(0)
        card.removeViewAt(0)
        val body = vertical(context)
        while (card.getChildCount() > 0) {
            val child = card.getChildAt(0)
            val params = child.getLayoutParams()
            card.removeViewAt(0)
            if (params is LinearLayout.LayoutParams) body.addView(child, params)
            else body.addView(child)
        }
        val header = if (heading is LinearLayout) heading else horizontal(context)
        if (header !== heading) header.addView(heading, weight(1f))
        header.setPadding(0, 0, 0, 0)
        val chevron = icon(context, R.drawable.ic_expand, R.color.app_on_surface_variant, 22f)
        header.addView(chevron)
        clickable(header, 14f)
        val pad = dp(context, 16f)
        card.setPadding(pad, dp(context, 12f), pad, dp(context, 12f))
        card.addView(header, matchWidth())
        body.setPadding(0, dp(context, 8f), 0, dp(context, 6f))
        card.addView(body, matchWidth())
        val prefs = Prefs.get(context)
        val pref = Prefs.SECTION_OPEN + key
        val isOpen = prefs.getBoolean(pref, openByDefault)
        body.setVisibility(if (isOpen) View.VISIBLE else View.GONE)
        chevron.setRotation((if (isOpen) 180 else 0).toFloat())
        header.setOnClickListener(View.OnClickListener { v: View? ->
            val now = body.getVisibility() != View.VISIBLE || body.getLayoutParams().height == 0
            expand(body, now)
            chevron.animate().rotation((if (now) 180 else 0).toFloat()).setDuration(300)
                .setInterpolator(OvershootInterpolator(1.5f)).start()
            prefs.edit().putBoolean(pref, now).apply()
        })
        return card
    }

    /**
     * Material shared-axis entrance: with a direction the page slides in from that side (1 from
     * the right, -1 from the left); without one it rises a little.
     */
    /** Fades and lifts a view in, used when pages and tabs change.  */
    @JvmOverloads
    fun enter(view: View, direction: Int = 0) {
        view.animate().cancel()
        view.setAlpha(0f)
        val shift = dp(view.getContext(), 36f).toFloat()
        view.setTranslationX(direction * shift)
        view.setTranslationY((if (direction == 0) dp(view.getContext(), 14f) else 0).toFloat())
        view.animate().alpha(1f).translationX(0f).translationY(0f).setDuration(300)
            .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f)).start()
    }

    fun cardParams(context: Context): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.bottomMargin = dp(context, 12f)
        return params
    }

    fun weight(weight: Float): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
    }

    fun wrap(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    fun matchWidth(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    fun margins(
        params: LinearLayout.LayoutParams, context: Context,
        left: Float, top: Float, right: Float, bottom: Float
    ): LinearLayout.LayoutParams {
        params.setMargins(
            dp(context, left), dp(context, top), dp(context, right),
            dp(context, bottom)
        )
        return params
    }

    fun text(context: Context?, value: CharSequence?, sp: Float, colorRes: Int): TextView {
        val view = TextView(context)
        view.setText(value)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        view.setTextColor(color(context, colorRes))
        return view
    }

    fun title(context: Context, value: CharSequence?): TextView {
        val view = text(context, value, 16f, R.color.app_on_surface)
        view.setTypeface(Typeface.DEFAULT_BOLD)
        return view
    }

    fun label(context: Context, value: CharSequence?): TextView {
        val view = text(context, value, 12f, R.color.app_on_surface_variant)
        view.setPadding(0, dp(context, 10f), 0, dp(context, 4f))
        return view
    }

    fun body(context: Context?, value: CharSequence?): TextView {
        return text(context, value, 14f, R.color.app_on_surface)
    }

    fun mono(context: Context?, value: CharSequence, sp: Float): TextView {
        val view = text(context, value, sp, R.color.app_on_surface)
        view.setTypeface(Typeface.MONOSPACE)
        return view
    }

    fun single(view: TextView): TextView {
        view.setSingleLine(true)
        view.setEllipsize(TextUtils.TruncateAt.END)
        return view
    }

    fun chip(context: Context, value: String, textColor: Int, backgroundColor: Int): TextView {
        val view = text(context, value, 11f, R.color.app_on_surface)
        view.setTextColor(textColor)
        view.setTypeface(Typeface.DEFAULT_BOLD)
        val h = dp(context, 7f)
        val v = dp(context, 2f)
        view.setPadding(h, v, h, v)
        view.setBackground(rounded(backgroundColor, dp(context, 6f).toFloat()))
        view.setSingleLine(true)
        return view
    }

    /** Filled button for the main action, tonal for the rest.  */
    fun button(context: Context, value: String?, primary: Boolean): TextView {
        val view = text(context, value, 14f, R.color.app_on_surface)
        view.setClickable(true)
        view.setFocusable(true)
        view.setTypeface(Typeface.DEFAULT_BOLD)
        view.setGravity(Gravity.CENTER)
        view.setSingleLine(true)
        view.setMinHeight(dp(context, 48f))
        press(view)
        val h = dp(context, 16f)
        view.setPadding(h, 0, h, 0)
        view.setTag(if (primary) BUTTON_PRIMARY else BUTTON_TONAL)
        styleButton(view, true)
        return view
    }

    private const val BUTTON_PRIMARY = "button-primary"
    private const val BUTTON_TONAL = "button-tonal"

    // A faded filled button still reads as the strongest action, so disabled buttons go grey.
    private fun styleButton(view: TextView, enabled: Boolean) {
        val context = view.getContext()
        val primary = BUTTON_PRIMARY == view.getTag()
        val background = if (!enabled)
            R.color.app_surface_variant
        else
            if (primary) R.color.app_primary else R.color.app_secondary_container
        val text = if (!enabled)
            R.color.app_on_surface_variant
        else
            if (primary) R.color.app_on_primary else R.color.app_on_secondary_container
        view.setTextColor(color(context, text))
        view.setBackground(
            ripple(
                context, rounded(color(context, background), dp(context, 24f).toFloat()),
                dp(context, 24f).toFloat()
            )
        )
    }

    fun setEnabled(view: View, enabled: Boolean) {
        view.setEnabled(enabled)
        if (BUTTON_PRIMARY == view.getTag() || BUTTON_TONAL == view.getTag()) {
            styleButton(view as TextView, enabled)
            view.setAlpha(if (enabled) 1f else 0.7f)
        } else {
            view.setAlpha(if (enabled) 1f else 0.45f)
        }
    }

    fun icon(context: Context, drawable: Int, colorRes: Int, sizeDp: Float): ImageView {
        val view = ImageView(context)
        view.setImageResource(drawable)
        view.setImageTintList(ColorStateList.valueOf(color(context, colorRes)))
        val size = dp(context, sizeDp)
        view.setLayoutParams(LinearLayout.LayoutParams(size, size))
        return view
    }

    /** Round icon button with ripple, used in toolbars and list rows.  */
    fun iconButton(context: Context, drawable: Int, description: String?): ImageView {
        val view = icon(context, drawable, R.color.app_on_surface_variant, 40f)
        val pad = dp(context, 9f)
        view.setPadding(pad, pad, pad, pad)
        view.setContentDescription(description)
        view.setBackground(rounded(0x00000000, dp(context, 20f).toFloat()))
        clickable(view, 20f)
        return view
    }

    fun input(context: Context, hint: String?, numeric: Boolean): EditText {
        val view = EditText(context)
        view.setHint(hint)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        view.setTextColor(color(context, R.color.app_on_surface))
        view.setHintTextColor(color(context, R.color.app_on_surface_variant))
        view.setSingleLine(true)
        view.setInputType(
            if (numeric)
                InputType.TYPE_CLASS_NUMBER
            else
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        val h = dp(context, 12f)
        val v = dp(context, 8f)
        view.setPadding(h, v, h, v)
        view.setBackground(rounded(color(context, R.color.app_surface_variant), dp(context, 12f).toFloat()))
        return view
    }

    fun switchRow(context: Context, value: String?): Switch {
        val view = Switch(context)
        view.setText(value)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        view.setTextColor(color(context, R.color.app_on_surface))
        view.setMinHeight(dp(context, 44f))
        // The framework switch takes colorAccent from the theme, which a chosen accent can't change.
        val states = arrayOf<IntArray?>(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val primary = color(context, R.color.app_primary)
        view.setThumbTintList(
            ColorStateList(
                states,
                intArrayOf(primary, color(context, R.color.app_on_surface_variant))
            )
        )
        view.setTrackTintList(
            ColorStateList(
                states,
                intArrayOf(primary and 0x00FFFFFF or -0x80000000, color(context, R.color.app_surface_variant))
            )
        )
        return view
    }

    /** Wraps a row of buttons with equal widths and gaps.  */
    fun buttonRow(context: Context, vararg buttons: View?): LinearLayout {
        val row = horizontal(context)
        for (i in buttons.indices) {
            val params = weight(1f)
            if (i > 0) params.leftMargin = dp(context, 8f)
            row.addView(buttons[i], params)
        }
        return row
    }

    /**
     * Single-choice list: one row per option, the chosen one tinted and ticked. Unlike
     * [Segmented] it has room for any number of options and long names.
     */
    fun choices(
        context: Context, values: Array<out String?>, labels: Array<out String?>, selected: String?,
        listener: SegmentListener
    ): LinearLayout {
        val list = vertical(context)
        for (i in values.indices) {
            val value = values[i]
            val chosen = value == selected
            val row = horizontal(context)
            row.setMinimumHeight(dp(context, 48f))
            val pad = dp(context, 14f)
            row.setPadding(pad, 0, dp(context, 10f), 0)
            row.setBackground(
                rounded(
                    if (chosen) color(context, R.color.app_secondary_container) else 0,
                    dp(context, 12f).toFloat()
                )
            )
            clickable(row, 12f)
            press(row)
            val label = single(
                text(
                    context, labels[i], 15f, if (chosen)
                        R.color.app_on_secondary_container
                    else
                        R.color.app_on_surface
                )
            )
            if (chosen) label.setTypeface(Typeface.DEFAULT_BOLD)
            row.addView(label, weight(1f))
            val check = icon(context, R.drawable.ic_check, R.color.app_on_secondary_container, 20f)
            check.setVisibility(if (chosen) View.VISIBLE else View.INVISIBLE)
            row.addView(check)
            row.setContentDescription(labels[i])
            row.setSelected(chosen)
            row.setOnClickListener(View.OnClickListener { v: View? ->
                if (value != selected) listener.onSelected(value)
            })
            val params = matchWidth()
            if (i > 0) params.topMargin = dp(context, 4f)
            list.addView(row, params)
        }
        return list
    }

    fun bytes(value: Long): String {
        val units = arrayOf<String?>("B", "KB", "MB", "GB", "TB")
        var amount = max(0, value).toDouble()
        var unit = 0
        while (amount >= 1024 && unit < units.size - 1) {
            amount /= 1024.0
            unit++
        }
        return String.format(
            Locale.ROOT, if (unit == 0) "%.0f %s" else if (amount >= 100)
                "%.0f %s"
            else
                "%.1f %s", amount, units[unit]
        )
    }

    fun rate(value: Long): String {
        return bytes(value) + "/s"
    }

    fun elapsed(context: Context, millis: Long): String {
        val seconds = max(0, millis / 1000)
        if (seconds < 60) return context.getString(R.string.elapsed_seconds, seconds)
        if (seconds < 3600) return context.getString(R.string.elapsed_minutes, seconds / 60)
        if (seconds < 86400) return context.getString(R.string.elapsed_hours, seconds / 3600, seconds % 3600 / 60)
        return context.getString(R.string.elapsed_days, seconds / 86400, seconds % 86400 / 3600)
    }

    /** Latency colour like the web dashboard: green, yellow, orange, grey for none.  */
    fun latencyColor(context: Context?, delay: Int): Int {
        if (delay <= 0) return color(context, R.color.app_on_surface_variant)
        if (delay < 800) return color(context, R.color.app_good)
        if (delay < 1500) return color(context, R.color.app_warn)
        return color(context, R.color.app_bad)
    }

    /** Monospace log box that stays hidden until the first line arrives.  */
    fun logView(context: Context): TextView {
        val view = mono(context, "", 11f)
        view.setTextColor(color(context, R.color.app_on_surface_variant))
        view.setBackground(rounded(color(context, R.color.app_surface_variant), dp(context, 12f).toFloat()))
        val pad = dp(context, 10f)
        view.setPadding(pad, pad, pad, pad)
        view.setTextIsSelectable(true)
        view.setVisibility(View.GONE)
        return view
    }

    /** Appends a line from any thread.  */
    fun appendLog(activity: MainActivity, target: TextView, line: String?) {
        activity.main.post(Runnable {
            target.setVisibility(View.VISIBLE)
            val old = target.getText()
            target.setText(if (old.length == 0) line else old.toString() + "\n" + line)
        })
    }

    internal fun interface QueryListener {
        fun onQuery(text: String)
    }

    /** Pill search field with leading search icon, focus ring, and one-tap clear button.  */
    internal class SearchBar(context: Context, hint: String?) : LinearLayout(context) {
        val input: EditText
        private val icon: ImageView
        private val clear: ImageView
        private val shape: GradientDrawable
        private var listener: QueryListener? = null

        init {
            setOrientation(HORIZONTAL)
            setGravity(Gravity.CENTER_VERTICAL)
            setMinimumHeight(dp(context, 44f))
            setPadding(dp(context, 14f), 0, dp(context, 6f), 0)

            shape = rounded(color(context, R.color.app_surface_variant), dp(context, 22f).toFloat())
            setBackground(shape)

            icon = icon(context, R.drawable.ic_search, R.color.app_on_surface_variant, 18f)
            val iconParams = LayoutParams(
                dp(context, 18f), dp(context, 18f)
            )
            iconParams.rightMargin = dp(context, 10f)
            addView(icon, iconParams)

            input = EditText(context)
            input.setHint(hint)
            input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            input.setTextColor(color(context, R.color.app_on_surface))
            input.setHintTextColor(color(context, R.color.app_on_surface_variant))
            input.setSingleLine(true)
            input.setBackground(null)
            input.setPadding(0, dp(context, 10f), 0, dp(context, 10f))
            input.setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            input.setImeOptions(EditorInfo.IME_ACTION_SEARCH)
            addView(input, weight(1f))

            clear = icon(context, R.drawable.ic_close, R.color.app_on_surface_variant, 32f)
            val pad = dp(context, 7f)
            clear.setPadding(pad, pad, pad, pad)
            clear.setContentDescription(context.getString(R.string.apps_clear))
            clear.setBackground(rounded(0x00000000, dp(context, 16f).toFloat()))
            clickable(clear, 16f)
            clear.setVisibility(GONE)
            clear.setOnClickListener(OnClickListener { v: View? ->
                input.setText("")
                input.requestFocus()
            })
            addView(clear)

            setOnClickListener(OnClickListener { v: View? ->
                input.requestFocus()
                val imm =
                    context.getSystemService(
                        Context.INPUT_METHOD_SERVICE
                    ) as InputMethodManager?
                if (imm != null) imm.showSoftInput(input, 0)
            })

            input.setOnFocusChangeListener(OnFocusChangeListener { v: View?, hasFocus: Boolean -> updateState(hasFocus) })
            input.setOnEditorActionListener(OnEditorActionListener { v: TextView?, actionId: Int, event: KeyEvent? ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                ) {
                    input.clearFocus()
                    val imm =
                        context.getSystemService(
                            Context.INPUT_METHOD_SERVICE
                        ) as InputMethodManager?
                    if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0)
                    return@OnEditorActionListener true
                }
                false
            })
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}

                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}

                override fun afterTextChanged(s: Editable) {
                    val text = s.toString()
                    clear.setVisibility(if (text.isEmpty()) GONE else VISIBLE)
                    updateState(input.hasFocus())
                    if (listener != null) listener!!.onQuery(text)
                }
            })
        }

        fun listener(value: QueryListener): SearchBar {
            listener = value
            return this
        }

        fun text(): String {
            return input.getText().toString()
        }

        private fun updateState(focused: Boolean) {
            val context = getContext()
            val active = focused || input.length() > 0
            shape.setStroke(
                if (focused) max(2, dp(context, 1.5f)) else 0,
                color(context, R.color.app_primary)
            )
            icon.setImageTintList(
                ColorStateList.valueOf(
                    color(
                        context,
                        if (active) R.color.app_primary else R.color.app_on_surface_variant
                    )
                )
            )
        }
    }

    /**
     * An icon that carries the state (tick, warning, error, waiting) followed by short text, so
     * the state reads at a glance instead of from a sentence.
     */
    internal class StatusLine @JvmOverloads constructor(context: Context, sp: Float = 13f) : LinearLayout(context) {
        val icon: ImageView
        val text: TextView

        init {
            setOrientation(HORIZONTAL)
            setGravity(Gravity.CENTER_VERTICAL)
            val size = dp(context, sp + 4)
            icon = ImageView(context)
            addView(icon, margins(LayoutParams(size, size), context, 0f, 0f, 8f, 0f))
            text = single(text(context, "", sp, R.color.app_on_surface_variant))
            addView(text, weight(1f))
        }

        /** iconRes 0 hides the icon; the text keeps the muted colour unless textColorRes is set.  */
        @JvmOverloads
        fun set(
            iconRes: Int,
            colorRes: Int,
            value: CharSequence?,
            textColorRes: Int = R.color.app_on_surface_variant
        ): StatusLine {
            icon.setVisibility(if (iconRes == 0) GONE else VISIBLE)
            if (iconRes != 0) {
                icon.setImageResource(iconRes)
                icon.setImageTintList(ColorStateList.valueOf(color(getContext(), colorRes)))
            }
            text.setText(value)
            text.setTextColor(color(getContext(), textColorRes))
            return this
        }
    }

    internal fun interface SegmentListener {
        fun onSelected(value: String?)
    }

    /**
     * Segmented control: a few options, one tap to pick. The highlight slides between options
     * with a little overshoot instead of jumping, like FlClash's connected buttons.
     */
    internal class Segmented(context: Context) : LinearLayout(context) {
        private val items: MutableList<TextView> = ArrayList<TextView>()
        private val values: MutableList<String?> = ArrayList<String?>()
        private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val indicator = RectF()
        private var left = -1f
        private var right = -1f
        private var slide: ValueAnimator? = null
        private var selected: String? = null
        private var listener: SegmentListener? = null

        init {
            setOrientation(HORIZONTAL)
            val pad = max(1, dp(context, 1f))
            setPadding(pad, pad, pad, pad)
            setBackground(outlined(context, 0, 20f, color(context, R.color.app_outline_strong)))
            indicatorPaint.setColor(color(context, R.color.app_secondary_container))
            setWillNotDraw(false)
        }

        fun options(newValues: Array<out String?>, labels: Array<out String?>): Segmented {
            removeAllViews()
            items.clear()
            values.clear()
            for (i in newValues.indices) {
                val value = newValues[i]
                val item = text(getContext(), labels[i], 13f, R.color.app_on_surface_variant)
                item.setGravity(Gravity.CENTER)
                item.setSingleLine(true)
                item.setEllipsize(TextUtils.TruncateAt.END)
                item.setMinHeight(dp(getContext(), 38f))
                item.setPadding(dp(getContext(), 8f), 0, dp(getContext(), 8f), 0)
                item.setOnClickListener(OnClickListener { v: View? ->
                    if (!isEnabled() || value == selected) return@OnClickListener
                    select(value)
                    if (listener != null) listener!!.onSelected(value)
                })
                addView(item, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                items.add(item)
                values.add(value)
            }
            right = -1f
            left = right
            render()
            return this
        }

        /** Shows each option as an icon; its label stays as the description and long-press tooltip.  */
        fun icons(resIds: IntArray): Segmented {
            for (i in items.indices) {
                val item = items[i]
                val label = item.getText()
                item.setContentDescription(label)
                item.setTooltipText(label)
                val icon = getContext().getDrawable(resIds[i])!!.mutate()
                val size = dp(getContext(), 20f)
                icon.setBounds(0, 0, size, size)
                val text = android.text.SpannableString(" ")
                text.setSpan(android.text.style.ImageSpan(icon), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                item.setText(text)
                item.setTag(R.id.segment_icon, icon)
            }
            render()
            return this
        }

        fun listener(value: SegmentListener): Segmented {
            listener = value
            return this
        }

        fun select(value: String?) {
            selected = value
            render()
        }

        fun selected(): String? {
            return selected
        }

        private fun indexOfSelected(): Int {
            for (i in values.indices) if (values.get(i)
                    .equals(if (selected == null) "" else selected, ignoreCase = true)
            ) return i
            return -1
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val index = indexOfSelected()
            if (index >= 0 && (left < 0 || changed) && (slide == null || !slide!!.isRunning())) {
                val item: View = items.get(index)
                left = item.getLeft().toFloat()
                right = item.getRight().toFloat()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (indexOfSelected() < 0 || left < 0) return
            val inset = 0f
            indicator.set(
                left + inset,
                getPaddingTop().toFloat(),
                right - inset,
                (getHeight() - getPaddingBottom()).toFloat()
            )
            val radius = indicator.height() / 2f
            canvas.drawRoundRect(indicator, radius, radius, indicatorPaint)
        }

        private fun render() {
            val context = getContext()
            val index = indexOfSelected()
            for (i in items.indices) {
                val item = items.get(i)
                val active = i == index
                item.setTextColor(
                    color(
                        context,
                        if (active) R.color.app_on_secondary_container else R.color.app_on_surface_variant
                    )
                )
                item.setTypeface(if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
                (item.getTag(R.id.segment_icon) as? android.graphics.drawable.Drawable)?.setTint(
                    color(context, if (active) R.color.app_on_secondary_container else R.color.app_on_surface_variant)
                )
                item.setBackground(null)
            }
            if (index < 0) {
                right = -1f
                left = right
                invalidate()
                return
            }
            val target: View = items.get(index)
            if (left < 0 || target.getWidth() == 0 || !isLaidOut()) {
                // Not laid out yet: onLayout places the highlight without animating.
                right = -1f
                left = right
                requestLayout()
                invalidate()
                return
            }
            val fromLeft = left
            val fromRight = right
            val toLeft = target.getLeft().toFloat()
            val toRight = target.getRight().toFloat()
            if (slide != null) slide!!.cancel()
            slide = ValueAnimator.ofFloat(0f, 1f)
            slide!!.setDuration(380)
            slide!!.setInterpolator(OvershootInterpolator(1.1f))
            slide!!.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? ->
                val f = a!!.getAnimatedValue() as Float
                left = fromLeft + (toLeft - fromLeft) * f
                right = fromRight + (toRight - fromRight) * f
                invalidate()
            })
            slide!!.start()
        }
    }

    /**
     * Row of filter chips that scrolls sideways, the dashboard's header tabs: outlined, with the
     * selected one filled. It has room for every part's name, unlike [Segmented].
     */
    internal class TabStrip(context: Context) : HorizontalScrollView(context) {
        private val row = horizontal(context)
        private val tabs = LinkedHashMap<String?, TextView>()
        private var selected: String? = null
        private var listener: SegmentListener? = null

        init {
            setHorizontalScrollBarEnabled(false)
            setClipToPadding(false)
            addView(row)
        }

        /** Icons are optional; 0 leaves one out.  */
        fun options(values: Array<out String?>, labels: Array<out String?>, icons: IntArray? = null): TabStrip {
            val context = getContext()
            row.removeAllViews()
            tabs.clear()
            for (i in values.indices) {
                val value = values[i]
                val tab = text(context, labels[i], 13f, R.color.app_on_surface_variant)
                tab.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                tab.setGravity(Gravity.CENTER)
                tab.setSingleLine(true)
                tab.setPadding(dp(context, 12f), 0, dp(context, 12f), 0)
                if (icons != null && icons[i] != 0) {
                    val icon = context.getDrawable(icons[i])!!.mutate()
                    val size = dp(context, 16f)
                    icon.setBounds(0, 0, size, size)
                    tab.setCompoundDrawablesRelative(icon, null, null, null)
                    tab.setCompoundDrawablePadding(dp(context, 6f))
                }
                tab.setFocusable(true)
                tab.setOnClickListener(OnClickListener {
                    if (value == selected) return@OnClickListener
                    select(value)
                    listener?.onSelected(value)
                })
                val params = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(context, 34f))
                if (i > 0) params.leftMargin = dp(context, 8f)
                row.addView(tab, params)
                tabs[value] = tab
            }
            render()
            return this
        }

        fun listener(value: SegmentListener): TabStrip {
            listener = value
            return this
        }

        fun select(value: String?) {
            selected = value
            render()
            reveal(true)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (changed) reveal(false)
        }

        /** Centres the selected chip as far as the row allows.  */
        private fun reveal(animate: Boolean) {
            val tab = tabs[selected] ?: return
            if (tab.getWidth() == 0) return
            val x = max(0, tab.getLeft() + tab.getWidth() / 2 - getWidth() / 2)
            if (animate) smoothScrollTo(x, 0) else scrollTo(x, 0)
        }

        private fun render() {
            val context = getContext()
            for ((value, tab) in tabs) {
                val active = value == selected
                val tint = color(
                    context,
                    if (active) R.color.app_on_secondary_container else R.color.app_on_surface_variant
                )
                val shape = if (active)
                    rounded(color(context, R.color.app_secondary_container), dp(context, 8f).toFloat())
                else
                    outlined(context, 0, 8f, color(context, R.color.app_outline_strong))
                tab.setBackground(ripple(context, shape, dp(context, 8f).toFloat()))
                tab.setTextColor(tint)
                tab.getCompoundDrawablesRelative()[0]?.setTint(tint)
                tab.setSelected(active)
            }
        }
    }
}
