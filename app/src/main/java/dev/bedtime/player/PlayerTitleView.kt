package dev.bedtime.player

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils.TruncateAt
import android.util.AttributeSet
import android.widget.TextView

class PlayerTitleView(context: Context, attrs: AttributeSet) : TextView(context, attrs) {
    private var trackId: String? = null
    private var playing = false
    private var visibleToUser = false
    private val startMarquee = Runnable {
        ellipsize = TruncateAt.MARQUEE
        isSelected = true
    }
    private val motionSetting = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = updateMarquee()
    }

    fun bind(id: String?, title: String, isPlaying: Boolean) {
        if (trackId == id && text.toString() == title && playing == isPlaying) return
        trackId = id
        playing = isPlaying
        if (text.toString() != title) text = title
        updateMarquee()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (visibleToUser == isVisible) return
        visibleToUser = isVisible
        if (isVisible) {
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionSetting
            )
        } else {
            context.contentResolver.unregisterContentObserver(motionSetting)
        }
        updateMarquee()
    }

    private fun updateMarquee() {
        removeCallbacks(startMarquee)
        isSelected = false
        ellipsize = TruncateAt.END
        if (visibleToUser && playing && Settings.Global.getFloat(
                context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            ) > 0f) {
            postDelayed(startMarquee, 1200)
        }
    }
}
