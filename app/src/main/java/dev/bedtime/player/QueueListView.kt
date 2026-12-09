package dev.bedtime.player

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.ListView
import android.widget.TextView
import kotlin.math.abs

class QueueListView(context: Context, attrs: AttributeSet) : ListView(context, attrs) {
    var onPlay: (String) -> Unit = {}
    var onRemove: (String) -> Unit = {}
    var touching = false
        private set

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val removeDistance = 64 * resources.displayMetrics.density
    private var startX = 0f
    private var startY = 0f
    private var row: View? = null
    private var trackId: String? = null
    private var swiping = false
    private var movingTapId: String? = null

    private val easeOut = DecelerateInterpolator()
    private var slideOut: ObjectAnimator? = null
    private var previousTops: Map<String, Float>? = null

    private fun dismissRow(target: View, id: String) {
        if (ValueAnimator.areAnimatorsEnabled()) {
            val content = target.findViewById<View>(R.id.track_content)
            val distance = target.width + resources.getDimensionPixelSize(R.dimen.queue_row_inset)
            val edge = if (content.translationX < 0) -distance else distance
            val remaining = abs(edge - content.translationX) / target.width.coerceAtLeast(1)
            // Commit immediately, but keep ListView from recycling the outgoing view mid-slide.
            suppressLayout(true)
            slideOut = ObjectAnimator.ofFloat(content, View.TRANSLATION_X, edge.toFloat()).apply {
                duration = (190 * remaining).toLong().coerceIn(70L, 190L)
                interpolator = easeOut
                addUpdateListener { updateReveal(target, it.animatedValue as Float) }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        previousTops = (0 until childCount).mapNotNull { index ->
                            val child = getChildAt(index)
                            (child.tag as? String)?.let { it to child.y }
                        }.toMap()
                        if (target.tag == id) resetRow(target)
                        slideOut = null
                        suppressLayout(false)
                        requestLayout()
                    }
                })
            }
            slideOut?.start()
        } else {
            resetRow(target)
        }
        onRemove(id)
    }

    override fun layoutChildren() {
        val tops = previousTops
        previousTops = null
        super.layoutChildren()
        if (tops == null) return
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val oldTop = tops[child.tag] ?: continue
            val delta = oldTop - child.top
            if (delta == 0f) continue
            child.translationY = delta
            child.animate().translationY(0f).setDuration(160).setInterpolator(easeOut).start()
        }
    }

    override fun onDetachedFromWindow() {
        slideOut?.end()
        previousTops = null
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true
            swiping = false
            startX = event.x
            startY = event.y
            val index = pointToPosition(startX.toInt(), startY.toInt())
            row = getChildAt(index - firstVisiblePosition)?.takeIf { it.tag is String }
            trackId = row?.tag as? String
            movingTapId = trackId?.takeIf { slideOut != null || previousTops != null || row?.translationY != 0f }
            slideOut?.end()
            row?.let { resetRow(it) }
        }

        val id = trackId
        val target = row?.takeIf { it.parent === this && it.tag == id }
        val dx = event.x - startX
        val dy = abs(event.y - startY)

        if (maxOf(abs(dx), dy) > slop || action == MotionEvent.ACTION_POINTER_DOWN) movingTapId = null
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL || target == null) {
            if (target != null && swiping) resetRow(target, animate = true)
            row = null
        } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            if (!swiping && maxOf(abs(dx), dy) > slop) {
                if (abs(dx) > 1.5f * dy) {
                    swiping = true
                    // Hand the gesture over from ListView, cancelling any pending click or fling.
                    cancelListTouch(event)
                } else {
                    row = null
                }
            }
            if (swiping) {
                val travel = (abs(dx) - slop).coerceAtLeast(0f)
                val offset = if (dx < 0) -travel else travel
                target.findViewById<View>(R.id.track_content).translationX = offset
                updateReveal(target, offset)
            }
        }

        val consumed = swiping
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            val tap = movingTapId
            movingTapId = null
            touching = false
            swiping = false
            row = null
            trackId = null
            // ListView resolves normal clicks by position, which can change during reflow.
            if (tap != null && action == MotionEvent.ACTION_UP && event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout()) {
                cancelListTouch(event)
                onPlay(tap)
                return true
            }
            if (consumed && action == MotionEvent.ACTION_UP && target != null && id != null) {
                if (abs(dx) >= removeDistance) dismissRow(target, id) else resetRow(target, animate = true)
            }
        }
        return consumed || super.dispatchTouchEvent(event)
    }

    private fun cancelListTouch(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    companion object {
        private fun updateReveal(row: View, offset: Float) {
            val reveal = row.findViewById<View>(R.id.remove_reveal)
            val fromLeft = offset >= 0f
            val width = reveal.width.toFloat()
            val gap = row.resources.getDimensionPixelSize(R.dimen.queue_row_inset)
            val visible = (abs(offset) - gap).coerceIn(0f, width)
            row.setBackgroundResource(if (offset == 0f) 0 else R.color.page)
            reveal.visibility = if (visible > 0f) View.VISIBLE else View.INVISIBLE
            if (visible == 0f) return

            val label = row.findViewById<TextView>(R.id.remove_hint)
            // Keep a page-colored gutter between the reveal and the moving track.
            val hidden = width - visible
            reveal.translationX = if (fromLeft) -hidden else hidden
            val center = if (fromLeft) hidden + visible / 2 else visible / 2
            label.x = center - label.width / 2f
            val fill = (visible / label.width.coerceAtLeast(1)).coerceIn(0f, 1f)
            reveal.alpha = fill * fill * (3f - 2f * fill)
            label.alpha = ((fill - 0.6f) / 0.4f).coerceIn(0f, 1f)
        }

        fun resetRow(row: View, animate: Boolean = false) {
            val content = row.findViewById<View>(R.id.track_content)
            content.animate().cancel()
            content.animate().setUpdateListener(null)
            if (animate && content.translationX != 0f && ValueAnimator.areAnimatorsEnabled()) {
                content.animate().translationX(0f).setDuration(170).setInterpolator(DecelerateInterpolator())
                    .setUpdateListener { updateReveal(row, content.translationX) }
                    .withEndAction {
                        content.animate().setUpdateListener(null)
                        updateReveal(row, 0f)
                    }.start()
            } else {
                content.translationX = 0f
                updateReveal(row, 0f)
            }
        }
    }
}
