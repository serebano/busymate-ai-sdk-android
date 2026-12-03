package ai.busymate.view

import ai.busymate.Busymate
import ai.busymate.BusymateOpener
import ai.busymate.OnOpenerListener
import ai.busymate.OnTeaserListener
import ai.busymate.sdk.R
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import androidx.core.view.ViewCompat

/**
 * The ready-made launcher with openers, for Views: the follow-up bubble, then (when the mate has
 * something to say on the current screen, see [Busymate.setScreen]) one to three message bubbles that
 * appear one after the other, the quick replies and a dismiss control, then the chat button with its badge.
 * An unread follow-up wins: while its bubble shows, the opener waits.
 *
 *     launcher.onOpenChat = { startActivity(Intent(this, ChatActivity::class.java)) }
 *
 * A tap on a bubble or a reply records the event and then calls [onOpenChat]; load the chat through
 * `BusymateLaunch.chatUrl(...)` there so it starts from what the person tapped. The x dismisses the
 * bubbles and keeps the badge until the chat opens. With "Remove animations" on, everything appears at
 * once. Without `BusymateConfig(openers = true)` it is just the button and the follow-up bubble.
 */
class BusymateOpenerLauncher @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {
    private val teaserBubble = BusymateTeaserBubble(context)
    private val stack = LinearLayout(context)
    private val scroll = object : ScrollView(context) {
        override fun dispatchDraw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.clipRect(scrollX, scrollY, scrollX + width, scrollY + height)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(saved)
        }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = (resources.displayMetrics.heightPixels * 0.65f).toInt()
            val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) cap else minOf(cap, MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
        }
    }
    private val button = BusymateLauncherButton(context)
    private var opener: BusymateOpener? = null
    private var teaserShowing = false
    private val openerListener = OnOpenerListener { opener = it; render() }
    private val teaserListener = OnTeaserListener { teaserShowing = it != null; render() }

    /** Called after a tap on a bubble, a reply, the follow-up bubble or the button: show your chat screen here. */
    var onOpenChat: (() -> Unit)? = null

    /** Replace to use your own colours. */
    var colors: BusymateColors = BusymateColors.from(context)
        set(value) { field = value; teaserBubble.colors = value; button.colors = value; render() }

    init {
        orientation = VERTICAL
        gravity = Gravity.END
        clipChildren = false
        clipToPadding = false
        stack.orientation = VERTICAL
        stack.gravity = Gravity.END
        // Room inside the scroll box for the bubbles' shadows (it cuts what is drawn outside it), taken back by the
        // margins below, so nothing moves.
        scroll.clipToPadding = false
        scroll.setPadding(dp(8f), 0, dp(8f), dp(8f))
        scroll.visibility = View.GONE
        ViewCompat.setAccessibilityLiveRegion(stack, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        teaserBubble.setOnClickListener { onOpenChat?.invoke() }
        button.setOnClickListener { onOpenChat?.invoke() }
        addView(teaserBubble, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END; bottomMargin = dp(8f) })
        scroll.addView(stack)
        addView(scroll, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END; leftMargin = -dp(8f); rightMargin = -dp(8f) })
        addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isInEditMode) return
        Busymate.addOnTeaserListener(teaserListener)
        Busymate.addOnOpenerListener(openerListener)
    }

    override fun onDetachedFromWindow() {
        Busymate.removeOnOpenerListener(openerListener)
        Busymate.removeOnTeaserListener(teaserListener)
        super.onDetachedFromWindow()
    }

    private var drawn: BusymateOpener? = null

    private fun render() {
        val show = opener?.takeIf { (!teaserShowing || !it.followupsWin) && (!it.smallScreenBadgeOnly || resources.configuration.screenWidthDp >= 600) }
        if (show == drawn) return
        drawn = show
        stack.removeAllViews()
        if (show == null) { scroll.visibility = View.GONE; return }
        scroll.visibility = View.VISIBLE
        scroll.scrollTo(0, 0)
        val moving = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()
        var index = 0
        fun add(view: View) {
            stack.addView(view, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END; topMargin = dp(6f) })
            if (moving) {
                view.alpha = 0f
                view.translationY = dp(12f).toFloat()
                view.animate().alpha(1f).translationY(0f).setStartDelay(index * 140L).setDuration(260).start()
            }
            index += 1
        }
        add(dismissButton())
        show.messages.forEach { message -> add(bubble(message)) }
        show.quickReplies.forEachIndexed { i, reply -> add(chip(reply, i)) }
    }

    private val palette get() = this.colors

    private fun dismissButton(): View = ImageView(context).apply {
        setImageResource(R.drawable.busymate_ic_close)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = dp(14f)
        setPadding(pad, pad, pad, pad)
        minimumWidth = dp(48f); minimumHeight = dp(48f)
        imageTintList = ColorStateList.valueOf(palette.onSurfaceVariant)
        contentDescription = resources.getString(R.string.busymate_opener_dismiss)
        background = RippleDrawable(ColorStateList.valueOf((palette.onSurface and 0x00FFFFFF) or 0x1F000000), null, android.graphics.drawable.ShapeDrawable(android.graphics.drawable.shapes.OvalShape()))
        setOnClickListener { Busymate.dismissOpener() }
    }

    private fun bubble(message: String): View = TextView(context).apply {
        text = message
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setLineSpacing(0f, 1.15f)
        setTextColor(palette.onSurface)
        maxWidth = dp(320f)
        setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        elevation = dp(BusymateColors.BUBBLE_ELEVATION_DP).toFloat()
        val large = dp(20f).toFloat()
        val small = dp(6f).toFloat()
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val radii = floatArrayOf(large, large, large, large, if (rtl) large else small, if (rtl) large else small, if (rtl) small else large, if (rtl) small else large)
        val shape = GradientDrawable().apply { cornerRadii = radii; setColor(palette.surface); setStroke(dp(1f), palette.bubbleEdge) }
        background = RippleDrawable(ColorStateList.valueOf((palette.onSurface and 0x00FFFFFF) or 0x1F000000), shape, null)
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        isClickable = true
        isFocusable = true
        contentDescription = resources.getString(R.string.busymate_opener_message, message)
        setOnClickListener { Busymate.openOpener(); onOpenChat?.invoke() }
    }

    private fun chip(reply: String, index: Int): View = TextView(context).apply {
        text = reply
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(palette.accent)
        maxWidth = dp(320f)
        minHeight = dp(48f)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16f), 0, dp(16f), 0)
        val shape = GradientDrawable().apply { cornerRadius = dp(100f).toFloat(); setColor(palette.surface); setStroke(dp(1f), palette.accent) }
        background = RippleDrawable(ColorStateList.valueOf((palette.accent and 0x00FFFFFF) or 0x1F000000), shape, null)
        elevation = dp(BusymateColors.BUBBLE_ELEVATION_DP).toFloat()
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        isClickable = true
        isFocusable = true
        contentDescription = resources.getString(R.string.busymate_opener_reply, reply)
        setOnClickListener { Busymate.openOpener(index); onOpenChat?.invoke() }
    }

    private fun dp(value: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()
}
