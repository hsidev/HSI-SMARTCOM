package com.example.intercom

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated aurora background — five large soft-blurred color blobs that
 * drift slowly. Light/dark variants pull from values/values-night colors.
 *
 * Uses software-rendered BlurMaskFilter so the blur works on all API
 * levels (no RenderEffect dependency, which would be API 31+).
 */
class AuroraView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : View(context, attrs, defStyle) {

    private data class Stop(val color: Int, val xPct: Float, val yPct: Float)

    private val isDark: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    private val baseBg: Int
        get() = ContextCompat.getColor(
            context,
            if (isDark) R.color.aurora_dark_base else R.color.aurora_light_base
        )

    private val stops: List<Stop>
        get() = if (isDark) DARK_STOPS_LAZY else LIGHT_STOPS_LAZY

    private val LIGHT_STOPS_LAZY: List<Stop> by lazy {
        listOf(
            Stop(c(R.color.aurora_light_1), 0.00f, 0.00f),
            Stop(c(R.color.aurora_light_2), 0.25f, 0.30f),
            Stop(c(R.color.aurora_light_3), 0.75f, 0.25f),
            Stop(c(R.color.aurora_light_4), 0.60f, 0.75f),
            Stop(c(R.color.aurora_light_5), 0.90f, 0.95f),
        )
    }

    private val DARK_STOPS_LAZY: List<Stop> by lazy {
        listOf(
            Stop(Color.parseColor("#0A2A2E"), 0.00f, 0.00f),
            Stop(Color.parseColor("#1D6B5E"), 0.30f, 0.25f),
            Stop(Color.parseColor("#2DD4A4"), 0.70f, 0.55f),
            Stop(Color.parseColor("#0E7C8A"), 0.90f, 0.90f),
            Stop(Color.parseColor("#08161C"), 0.50f, 1.00f),
        )
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = BlurMaskFilter(80f, BlurMaskFilter.Blur.NORMAL)
    }

    private var phase: Float = 0f
    private val animator: ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 24_000L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        // BlurMaskFilter requires a software layer
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(baseBg)
        val w = width.toFloat()
        val h = height.toFloat()
        val drift = 60f
        stops.forEachIndexed { i, stop ->
            val angle = phase * 2.0 * PI + i
            val cx = stop.xPct * w + (sin(angle) * drift).toFloat() * if (i % 2 == 0) 1f else -1f
            val cy = stop.yPct * h + (cos(angle) * drift * 0.7f).toFloat() * if (i % 3 == 0) -1f else 1f
            paint.color = stop.color
            paint.alpha = if (isDark) 140 else 165 // ~0.55 / 0.65
            canvas.drawCircle(cx, cy, 230f, paint)
        }
    }

    private fun c(resId: Int): Int = ContextCompat.getColor(context, resId)
}
