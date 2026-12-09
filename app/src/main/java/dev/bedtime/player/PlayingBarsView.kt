package dev.bedtime.player

import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.AnimationUtils
import kotlin.math.PI
import kotlin.math.cos

class PlayingBarsView(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.accent) }
    private val heights = floatArrayOf(7f, 11f, 9f)
    private var cycleMillis = 0L
    private var observing = false
    private val motionSetting = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = updateMotion()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        observeMotion(isVisible)
    }

    override fun onDetachedFromWindow() {
        observeMotion(false)
        super.onDetachedFromWindow()
    }

    private fun observeMotion(visible: Boolean) {
        if (observing == visible) return
        observing = visible
        if (visible) {
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionSetting
            )
        } else {
            context.contentResolver.unregisterContentObserver(motionSetting)
        }
        updateMotion()
    }

    private fun updateMotion() {
        val speedScale = if (observing) Settings.Global.getFloat(
            context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) else 0f
        cycleMillis = (2000L * speedScale).toLong()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val phase = if (cycleMillis > 0) {
            (AnimationUtils.currentAnimationTimeMillis() % cycleMillis).toDouble() / cycleMillis
        } else 0.0
        canvas.save()
        canvas.scale(width / 10f, height / 11f)
        for (i in heights.indices) {
            val scale = if (cycleMillis == 0L) 1f else
                (0.85 - 0.15 * cos(2 * PI * (phase + i * 0.31))).toFloat()
            val left = 4f * i
            canvas.drawRoundRect(left, 11f - heights[i] * scale, left + 2f, 11f, 1f, 1f, paint)
        }
        canvas.restore()
        if (cycleMillis > 0) postInvalidateDelayed(50)
    }
}
