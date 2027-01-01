package com.conecode.cloud.features.connection

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.conecode.cloud.R
import kotlin.math.roundToInt

internal class ConnectionScreen(context: Context, retry: () -> Unit) : ScrollView(context) {
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val paper = if (dark) context.getColor(R.color.dark_canvas) else 0xfff8faf7.toInt()
    private val ink = if (dark) 0xfff4f4f5.toInt() else 0xff172924.toInt()
    private val muted = if (dark) 0xffd5d5d7.toInt() else 0xff52645c.toInt()
    private val accent = if (dark) 0xffe6e6e8.toInt() else 0xff196646.toInt()
    private var layoutWidth = -1
    private var layoutDensity = 0f
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val title = TextView(context).apply { setTextColor(ink) }
    private val detail = TextView(context).apply { setTextColor(muted) }
    private var failed = false
    private val diagram = object : View(context) {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2.6f
        }
        override fun onDraw(c: Canvas) {
            c.save()
            c.scale(width / 200f, height / 80f)
            pen.color = ink
            pen.style = Paint.Style.STROKE
            c.drawRoundRect(4f, 12f, 38f, 69f, 6f, 6f, pen)
            c.drawLine(17f, 61f, 25f, 61f, pen)
            for (top in listOf(15f, 42f)) {
                c.drawRoundRect(140f, top, 195f, top + 23f, 5f, 5f, pen)
                c.drawLine(149f, top + 11f, 155f, top + 11f, pen)
            }
            pen.color = muted
            c.drawLine(46f, 40f, if (failed) 80f else 132f, 40f, pen)
            if (failed) {
                c.drawLine(101f, 40f, 132f, 40f, pen)
                pen.color = ink
                c.drawLine(93f, 32f, 85f, 48f, pen)
            } else {
                pen.style = Paint.Style.FILL
                pen.color = accent
                c.drawCircle(50f + progress * 78f, 40f, 5f, pen)
            }
            c.restore()
        }
    }
    private var progress = .5f
    private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400
        repeatCount = ObjectAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { progress = it.animatedValue as Float; diagram.invalidate() }
    }
    private val retryShape = GradientDrawable().apply { setColor(accent) }
    private val retryButton = Button(context).apply {
        text = "重新连接"
        setTextColor(paper)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33888888),
            retryShape, null)
        setOnClickListener { retry() }
    }
    init {
        isFillViewport = true
        isClickable = true
        setBackgroundColor(paper)
        addView(column)
        column.addView(diagram)
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        title.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        column.addView(title)
        column.addView(detail)
        column.addView(retryButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthPx = MeasureSpec.getSize(widthMeasureSpec)
        val density = resources.displayMetrics.density
        if (widthPx != layoutWidth || density != layoutDensity) {
            layoutWidth = widthPx
            layoutDensity = density
            // Match the mobile stylesheet: 100% at 384dp, up to 112.5% at 1184dp.
            val scale = (0.94f + widthPx / density / 6400f).coerceIn(1f, 1.125f)
            fun dp(value: Int) = (value * density * scale).roundToInt()
            val inset = maxOf(minOf(dp(32), widthPx / 10), (widthPx - dp(400)) / 2)
            column.setPadding(inset, dp(24), inset, dp(24))
            diagram.layoutParams.apply {
                width = minOf(dp(200), widthPx - 2 * inset)
                height = (width * 0.4f).roundToInt()
            }
            title.textSize = 31f * scale
            title.setPadding(0, dp(26), 0, dp(8))
            detail.textSize = 16f * scale
            retryButton.textSize = 16f * scale
            // Both View and TextView cache their own minimum height at inflation density.
            retryButton.minimumHeight = dp(52)
            retryButton.minHeight = dp(52)
            retryButton.setPadding(dp(16), dp(8), dp(16), dp(8))
            (retryButton.layoutParams as LinearLayout.LayoutParams).topMargin = dp(24)
            retryShape.cornerRadius = dp(12).toFloat()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun render(error: Boolean) {
        failed = error
        title.text = if (error) "无法连接服务器" else "正在连接服务器"
        detail.text = if (error) "请检查网络连接，稍后再试。" else "正在等待服务器响应…"
        retryButton.visibility = if (error) VISIBLE else GONE
        diagram.invalidate()
        updateMotion()
    }
    private fun updateMotion() {
        if (!failed && isShown && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
            if (!pulse.isStarted) pulse.start()
        } else pulse.cancel()
    }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) updateMotion() else pulse.cancel()
    }
    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }
}
