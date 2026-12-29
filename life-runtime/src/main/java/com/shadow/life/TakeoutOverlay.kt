package com.shadow.life

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs

enum class TakeoutChoice(val label: String) {
    Home("回桌面"), Continue("这次继续"), Dinner("这是晚饭"), Other("替人点"),
    Wrong("误判了"), Pause("今晚暂停"), Dismiss("收起")
}

fun Long.takeoutTime() = String.format(Locale.ROOT, "%02d:%02d", this / 60, this % 60)

internal fun takeoutAdvice(stage: TakeoutStage, recorded: Boolean, start: Long): Pair<String, String> {
    val time = start.takeoutTime()
    return when {
        recorded -> "今晚先别点夜宵了" to "Life 已有晚餐记录，也过了你设的 $time。"
        stage == TakeoutStage.Checkout -> "下单前，先停一下" to "已经过了 $time。如果是夜宵，今晚就别点了。"
        else -> "这是晚饭，还是想加一餐？" to "已经过了 $time。要不要先放下手机？"
    }
}

/** No input focus, touch interception outside the card, or automated actions in the merchant app. */
internal class TakeoutOverlay(private val service: AccessibilityService, private val preview: Boolean = false, private val decide: (TakeoutChoice) -> Unit) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private fun dp(n: Int) = (n * service.resources.displayMetrics.density).toInt()
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun label(size: Float, color: Int) = TextView(service).apply {
        setTextColor(color)
        textSize = size
        includeFontPadding = false
    }
    private val title = label(18f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) }
    private val detail = label(14f, 0xffe0e6ec.toInt()).apply { setPadding(0, dp(5), 0, dp(10)) }
    private val main = LinearLayout(service)
    private val more = LinearLayout(service).apply { visibility = View.GONE }
    private val view = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(10))
        background = shape(0xff20252b.toInt(), 18)
        elevation = dp(8).toFloat()
        addView(title)
        addView(detail)
        addView(main)
        addView(more)
    }
    private fun button(row: LinearLayout, caption: String, primary: Boolean = false, onClick: () -> Unit) {
        val button = label(14f, if (primary) 0xff1a2721.toInt() else Color.WHITE).apply {
            text = caption
            gravity = Gravity.CENTER
            if (primary) background = shape(0xffb1efcf.toInt(), 12)
            setOnClickListener { onClick() }
        }
        row.addView(button, LinearLayout.LayoutParams(0, dp(46), 1f))
    }
    init {
        if (preview) button(main, "收起这条提醒", true) { decide(TakeoutChoice.Dismiss) }
        else setupButtons()
        setupSwipe()
    }

    private fun setupButtons() {
        button(main, "回桌面", true) { decide(TakeoutChoice.Home) }
        button(main, "这次继续") { decide(TakeoutChoice.Continue) }
        button(main, "更多") { main.visibility = View.GONE; more.visibility = View.VISIBLE }
        for (choice in listOf(TakeoutChoice.Dinner, TakeoutChoice.Other, TakeoutChoice.Wrong, TakeoutChoice.Pause))
            button(more, choice.label) { decide(choice) }
    }

    private fun setupSwipe() {
        var x = 0f
        var y = 0f
        view.setOnClickListener { decide(TakeoutChoice.Dismiss) }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x = e.rawX; y = e.rawY }
                MotionEvent.ACTION_UP -> if (abs(e.rawX - x) > dp(48) || y - e.rawY > dp(32)) v.performClick()
            }
            true
        }
    }

    fun update(stage: TakeoutStage, recorded: Boolean, start: Long) {
        val (heading, caption) = if (preview) {
            val phase = when (stage) {
                TakeoutStage.Checkout -> "确认订单"
                TakeoutStage.Cart -> "购物车已有餐品"
                else -> "选择餐品"
            }
            "试提醒 · $phase" to "已识别点餐动作，不影响今晚的提醒。"
        } else takeoutAdvice(stage, recorded, start)
        if (title.text != heading) title.text = heading
        if (detail.text != caption) detail.text = caption
    }

    fun show(): Boolean = runCatching {
        val metrics = service.resources.displayMetrics
        val width = minOf(dp(396), metrics.widthPixels - dp(24))
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        if (view.measuredHeight + dp(68) > metrics.heightPixels * 0.65) return false
        wm.addView(view, WindowManager.LayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SECURE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(60)
        })
        true
    }.getOrDefault(false)

    fun close() { runCatching { wm.removeViewImmediate(view) } }
}
