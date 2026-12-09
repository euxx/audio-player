package dev.bedtime.player

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.*
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import java.util.Locale
import kotlin.math.roundToInt

@UnstableApi
class MainActivity : Activity() {
    private enum class ThemeMode(val label: String, val nightMode: Int) {
        SYSTEM("System", Configuration.UI_MODE_NIGHT_UNDEFINED),
        LIGHT("Light", Configuration.UI_MODE_NIGHT_NO),
        DARK("Dark", Configuration.UI_MODE_NIGHT_YES)
    }

    private var themeMode = ThemeMode.SYSTEM
    private var appearance: Context = this
    private var themeNoticeUntil = 0L
    private var appliedNightMode = Configuration.UI_MODE_NIGHT_UNDEFINED
    private val systemAppearance = object : ComponentCallbacks {
        override fun onLowMemory() = Unit
        override fun onConfigurationChanged(config: Configuration) {
            val target = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
            if (themeMode == ThemeMode.SYSTEM && target != appliedNightMode) {
                applyAppearance(target)
                updateThemeButton()
            }
        }
    }
    private val fadeNotice = Runnable {
        val notice = text(R.id.mode_notice)
        notice.animate().alpha(0f).setDuration(150).withEndAction { notice.visibility = View.INVISIBLE }.start()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val saved = newBase.getSharedPreferences("appearance", MODE_PRIVATE).getString("theme", null)
        themeMode = ThemeMode.entries.firstOrNull { it.name == saved } ?: ThemeMode.SYSTEM
        appliedNightMode = if (themeMode == ThemeMode.SYSTEM)
            newBase.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK else themeMode.nightMode
        applyOverrideConfiguration(Configuration().apply { uiMode = appliedNightMode; fontScale = 0f })
    }

    private lateinit var library: Library
    private lateinit var adapter: QueueAdapter
    private var cardArtwork: ByteArray? = null
    private var tracks = emptyList<Track>()
    private var controller: MediaController? = null
    private lateinit var connection: com.google.common.util.concurrent.ListenableFuture<MediaController>
    private val handler = Handler(Looper.getMainLooper())
    private var launcherCommand: String? = null
    private var started = false
    private var resumed = false
    private var seeking = false
    private var settingsDialog: AlertDialog? = null
    private var timerInput: EditText? = null
    private var removedId: String? = null
    private var pendingImport: Pair<Uri, Boolean>? = null
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            "queue" -> {
                tracks = library.load()
                render()
            }
            "reason" -> refreshMessage()
            "deadline" -> refreshTime()
            "minutes" -> updateTimerWidth()
        }
    }
    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) refreshControls()
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED)) {
                adapter.notifyDataSetChanged()
            }
            refreshTime()
        }
    }
    private fun text(id: Int) = findViewById<TextView>(id)
    private fun button(id: Int) = findViewById<ImageButton>(id)
    private val seek get() = findViewById<SeekBar>(R.id.seek)
    private fun format(ms: Long): String {
        val seconds = ms.coerceAtLeast(0) / 1000
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.main)
        findViewById<ImageView>(R.id.cover).clipToOutline = true
        val root = findViewById<View>(R.id.root)
        val topPadding = root.paddingTop
        val card = findViewById<View>(R.id.player_card)
        val fade = findViewById<View>(R.id.queue_bottom_fade)
        val headerFade = findViewById<View>(R.id.queue_header_fade)
        val cardTopFade = findViewById<View>(R.id.card_top_fade)
        updateEdgeColors()
        val minimumBottom = (card.layoutParams as FrameLayout.LayoutParams).bottomMargin
        val cardSpacing = resources.getDimensionPixelSize(R.dimen.card_edge_spacing)
        fun updateCardMargin(topInset: Int, bottomInset: Int) {
            val params = card.layoutParams as FrameLayout.LayoutParams
            val margin = maxOf(minimumBottom, cardSpacing + topInset - bottomInset)
            if (params.bottomMargin != margin) {
                params.bottomMargin = margin
                card.layoutParams = params
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val top = topPadding + bars.top
                v.setPadding(bars.left, top, bars.right, bars.bottom)
                updateCardMargin(bars.top, bars.bottom)
                insets
            }
        } else {
            // On Android 10 the decor already reserves space for both system bars.
            root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val insets = v.rootWindowInsets ?: return@addOnLayoutChangeListener
                updateCardMargin(insets.stableInsetTop, insets.stableInsetBottom)
            }
        }
        library = Library(this)
        tracks = library.load()
        launcherCommand = when {
            savedInstanceState != null -> savedInstanceState.getString("pendingLauncherCommand")
            fromLauncher(intent) -> PlaybackService.REOPEN
            else -> null
        }
        savedInstanceState?.getString("pendingUri")?.let { pendingImport = Uri.parse(it) to savedInstanceState.getBoolean("folder") }
        adapter = QueueAdapter()
        val list = findViewById<QueueListView>(R.id.queue)
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, scrollState: Int) = Unit

            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                val firstRow = view.getChildAt(0)
                headerFade.alpha = when {
                    firstRow == null || firstRow.height == 0 -> 0f
                    first > 0 -> 1f
                    else -> ((view.paddingTop - firstRow.top) / (firstRow.height * 0.5f)).coerceIn(0f, 1f)
                }
            }
        })
        // Scroll the final row clear of the measured card, including its bottom margin.
        val endSpace = Space(this)
        // ListView reserves a divider between the final track and the footer.
        val endGap = (12 * resources.displayMetrics.density).roundToInt() - list.dividerHeight
        list.addFooterView(endSpace, null, false)
        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            cardTopFade.translationY = (card.top - cardTopFade.layoutParams.height).toFloat()
            val bottomMargin = (card.layoutParams as FrameLayout.LayoutParams).bottomMargin
            // The midpoint of the fade meets the card's bottom edge.
            if (fade.layoutParams.height != 2 * bottomMargin) {
                fade.layoutParams = fade.layoutParams.apply { height = 2 * bottomMargin }
            }
            text(R.id.empty_add).translationY = -(card.height + bottomMargin) / 2f
            val clearance = card.height + bottomMargin + endGap
            if (endSpace.layoutParams?.height != clearance) {
                endSpace.layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, clearance)
            }
        }
        list.adapter = adapter
        list.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, row: View?, position: Int, id: Long) {
                if (row == null || list.isInTouchMode || !card.isLaidOut) return
                val visibleBottom = card.top - list.top
                if (row.bottom > visibleBottom) {
                    list.setSelectionFromTop(position, (visibleBottom - row.height).coerceAtLeast(0))
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        list.onPlay = { id -> command(PlaybackService.PLAY, Bundle().apply { putString("id", id) }) }
        list.setOnItemClickListener { _, row, _, _ ->
            (row.tag as? String)?.let(list.onPlay)
        }
        list.onRemove = ::removeFromQueue
        list.setOnItemLongClickListener { _, _, index, _ ->
            val track = tracks.getOrNull(index) ?: return@setOnItemLongClickListener false
            if (!list.touching) confirmRemoval(track)
            true
        }
        application.registerComponentCallbacks(systemAppearance)
        updateThemeButton()
        button(R.id.theme).setOnClickListener {
            themeMode = nextTheme()
            getSharedPreferences("appearance", MODE_PRIVATE).edit().putString("theme", themeMode.name).apply()
            themeNoticeUntil = SystemClock.uptimeMillis() + 1200
            val target = if (themeMode == ThemeMode.SYSTEM)
                application.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK else themeMode.nightMode
            applyAppearance(target)
            updateThemeButton()
            showModeNotice(R.id.theme, themeMode.label, themeNoticeUntil)
        }
        themeNoticeUntil = savedInstanceState?.getLong("themeNoticeUntil") ?: 0L
        if (themeNoticeUntil > SystemClock.uptimeMillis()) {
            button(R.id.theme).post { showModeNotice(R.id.theme, themeMode.label, themeNoticeUntil) }
        }
        val addMenu = View.OnClickListener { anchor ->
            PopupMenu(ContextThemeWrapper(appearance, R.style.AddMenuTheme), anchor).apply {
                menu.add("Add file").setOnMenuItemClickListener { pick(false); true }
                menu.add("Add folder").setOnMenuItemClickListener { pick(true); true }
            }.show()
        }
        button(R.id.add).setOnClickListener(addMenu)
        text(R.id.empty_add).setOnClickListener(addMenu)
        button(R.id.play).setOnClickListener {
            val p = controller ?: return@setOnClickListener
            if (p.playWhenReady) p.pause() else command(PlaybackService.PLAY)
        }
        button(R.id.repeat).setOnClickListener {
            controller?.let { player ->
                val current = playbackMode(player)
                val next = PlaybackMode.entries[(current.ordinal + 1) % PlaybackMode.entries.size]
                player.repeatMode = if (next == PlaybackMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_ALL
                player.shuffleModeEnabled = next == PlaybackMode.SHUFFLE
                themeNoticeUntil = 0L
                showModeNotice(R.id.repeat, next.label, SystemClock.uptimeMillis() + 1200)
            }
        }
        findViewById<View>(R.id.timer_slot).addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) updateTimerPlacement()
        }
        text(R.id.timer).setOnClickListener { showTimer() }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar) { seeking = false }
            override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) {
                if (user) controller?.let {
                    if (it.duration > 0) {
                        it.seekTo(it.duration * progress / bar.max)
                    }
                }
            }
        })
        library.queuePrefs.registerOnSharedPreferenceChangeListener(prefListener)
        library.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        connection = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        connection.addListener({
            if (!isDestroyed) runCatching { connection.get() }
                .onSuccess { p ->
                    controller = p
                    p.addListener(playerListener)
                    dispatchPending()
                    render()
                    savedInstanceState?.getString("minutesInput")?.let { showTimer(it) }
                    val id = savedInstanceState?.getString("removeId")
                    tracks.firstOrNull { it.id == id }?.let { confirmRemoval(it) }
                }.onFailure { toast("Playback service unavailable.") }
        }, mainExecutor)
        render()
    }

    private fun updateEdgeColors() {
        val fade = findViewById<View>(R.id.queue_bottom_fade)
        val page = appearance.getColor(R.color.page)
        val rgb = page and 0x00ffffff
        fade.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(rgb, rgb or (192 shl 24), page))
        val headerFade = findViewById<View>(R.id.queue_header_fade)
        val cardTopFade = findViewById<View>(R.id.card_top_fade)
        val softEdge = rgb or (96 shl 24)
        headerFade.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(softEdge, rgb))
        cardTopFade.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(rgb, softEdge))
    }

    private fun applyAppearance(nightMode: Int) {
        if (nightMode == appliedNightMode) return
        appliedNightMode = nightMode
        appearance = ContextThemeWrapper(this, R.style.AppTheme).apply {
            applyOverrideConfiguration(Configuration().apply { uiMode = nightMode; fontScale = 0f })
        }
        val page = appearance.getColor(R.color.page)
        window.setBackgroundDrawable(ColorDrawable(page))
        window.statusBarColor = page
        window.navigationBarColor = page
        val lightBars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val flags = window.decorView.systemUiVisibility
        window.decorView.systemUiVisibility = if (nightMode == Configuration.UI_MODE_NIGHT_YES)
            flags and lightBars.inv() else flags or lightBars

        val muted = appearance.getColorStateList(R.color.muted)
        text(R.id.empty_add).apply {
            setTextColor(muted)
            compoundDrawableTintList = muted
        }
        text(R.id.queue_heading).setTextColor(appearance.getColor(R.color.queue_heading))
        button(R.id.add).imageTintList = appearance.getColorStateList(R.color.queue_secondary)
        findViewById<View>(R.id.player_card).background = appearance.getDrawable(R.drawable.card)
        findViewById<ImageView>(R.id.cover).background = appearance.getDrawable(R.drawable.cover_mask)
        text(R.id.title).setTextColor(appearance.getColor(R.color.hero_ink))
        for (id in listOf(R.id.message, R.id.artist, R.id.mode_notice, R.id.timer)) text(id).setTextColor(muted)
        for (id in listOf(R.id.theme, R.id.repeat, R.id.play)) button(id).imageTintList = muted
        button(R.id.play).background = appearance.getDrawable(R.drawable.primary_button)
        text(R.id.timer).compoundDrawableTintList = muted
        seek.progressDrawable = SeekBar(appearance).progressDrawable
        seek.thumbTintList = appearance.getColorStateList(R.color.accent)
        updateEdgeColors()
        val list = findViewById<QueueListView>(R.id.queue)
        val dividerHeight = list.dividerHeight
        list.divider = ColorDrawable(appearance.getColor(R.color.divider))
        list.dividerHeight = dividerHeight
        adapter.notifyDataSetChanged()

        settingsDialog?.let { dialog ->
            val minutes = timerInput?.text?.toString()
            val track = tracks.firstOrNull { it.id == removedId }
            dialog.dismiss()
            if (minutes != null) showTimer(minutes) else track?.let(::confirmRemoval)
        }
    }

    private fun nextTheme() = ThemeMode.entries[(themeMode.ordinal + 1) % ThemeMode.entries.size]

    private fun updateThemeButton() {
        button(R.id.theme).apply {
            setImageResource(if (appliedNightMode == Configuration.UI_MODE_NIGHT_YES) R.drawable.ic_moon else R.drawable.ic_sun)
            contentDescription = "Theme: ${themeMode.label}. Switch to ${nextTheme().label}"
        }
    }

    private enum class PlaybackMode(val label: String, val icon: Int) {
        ALL("Repeat all", R.drawable.ic_repeat),
        ONE("Repeat one", R.drawable.ic_repeat_one),
        SHUFFLE("Shuffle", R.drawable.ic_shuffle)
    }

    private fun playbackMode(player: Player?) = when {
        player?.repeatMode == Player.REPEAT_MODE_ONE -> PlaybackMode.ONE
        player?.shuffleModeEnabled == true -> PlaybackMode.SHUFFLE
        else -> PlaybackMode.ALL
    }

    private fun showModeNotice(anchorId: Int, label: String, until: Long) {
        if (until <= SystemClock.uptimeMillis()) return
        val notice = text(R.id.mode_notice)
        handler.removeCallbacks(fadeNotice)
        notice.animate().cancel()
        val anchor = button(anchorId)
        val bounds = Rect()
        anchor.getDrawingRect(bounds)
        val row = notice.parent as ViewGroup
        row.offsetDescendantRectToMyCoords(anchor, bounds)
        notice.text = label
        notice.translationX = bounds.exactCenterX() - row.width / 2f
        notice.alpha = 1f
        notice.visibility = View.VISIBLE
        handler.postAtTime(fadeNotice, until)
    }

    private fun fromLauncher(request: Intent): Boolean =
        request.action == Intent.ACTION_MAIN && request.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            request.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launcherCommand = if (fromLauncher(intent)) launcherCommand ?: PlaybackService.LAUNCH else null
        dispatchPending()
    }

    private fun dispatchPending() {
        if (!resumed || controller == null) return
        launcherCommand?.let { action ->
            launcherCommand = null
            command(action)
        }
        pendingImport?.let { (uri, folder) ->
            pendingImport = null
            command(PlaybackService.IMPORT, Bundle().apply {
                putString("uri", uri.toString())
                putBoolean("folder", folder)
            })
        }
    }

    private fun command(action: String, args: Bundle = Bundle()) {
        val result = controller?.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args) ?: return
        result.addListener({
            if (!isDestroyed && runCatching { result.get().resultCode }.getOrNull() != SessionResult.RESULT_SUCCESS) {
                toast(if (action == PlaybackService.IMPORT) "No audio could be added." else "Action unavailable.")
            }
        }, mainExecutor)
    }

    private fun pick(folder: Boolean) {
        val request = if (folder) Intent(Intent.ACTION_OPEN_DOCUMENT_TREE) else Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "audio/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        request.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        startActivityForResult(request, if (folder) 2 else 1)
    }

    @Deprecated("Framework document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || requestCode !in 1..2) return
        val uri = data?.data ?: return
        pendingImport = uri to (requestCode == 2)
        dispatchPending()
    }

    private fun showCardDialog(builder: AlertDialog.Builder, timerAnchor: View? = null, onDismiss: () -> Unit): AlertDialog {
        val dialog = builder.create()
        dialog.create()
        val panel = requireNotNull(dialog.window)
        // Scroll the entire panel on short screens, including its title and actions.
        val content = dialog.findViewById<FrameLayout>(android.R.id.content)
        val body = content.getChildAt(0)
        content.removeView(body)
        val scroll = ScrollView(dialog.context)
        val fullPanel = FrameLayout(dialog.context)
        fullPanel.addView(body)
        scroll.addView(fullPanel)
        content.addView(scroll)
        val card = findViewById<View>(R.id.player_card)
        val density = resources.displayMetrics.density
        val anchor = timerAnchor ?: card
        val widthDp = if (timerAnchor == null) 336f else 100f * resources.configuration.fontScale.coerceAtLeast(1f)
        val gap = ((if (timerAnchor == null) 10 else 6) * density).roundToInt()
        val frame = Rect()
        val location = IntArray(2)
        fun placePanel() {
            if (!anchor.isLaidOut) return
            card.getWindowVisibleDisplayFrame(frame)
            anchor.getLocationOnScreen(location)
            val width = minOf(card.width, frame.width() - (48 * density).roundToInt(), (widthDp * density).roundToInt())
            if (width <= 0) return
            val params = panel.attributes
            val offset = (frame.bottom - location[1]).coerceAtLeast(0) + gap
            val y = if (frame.height() - offset >= (48 * density).roundToInt()) offset else 0
            body.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(frame.height(), View.MeasureSpec.AT_MOST))
            val fullHeight = body.measuredHeight
            if (body.layoutParams.height != fullHeight) {
                body.layoutParams = body.layoutParams.apply { height = fullHeight }
            }
            val height = minOf(fullHeight, frame.height() - y)
            val left = if (timerAnchor == null) location[0] + (card.width - width) / 2
                else location[0] + anchor.width - width
            val x = left.coerceIn(frame.left, frame.right - width) + width / 2 - frame.centerX()
            if (params.width == width && params.height == height && params.x == x && params.y == y) return
            params.width = width
            params.height = height
            params.x = x
            params.y = y
            panel.attributes = params
        }
        panel.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        val viewportListener = ViewTreeObserver.OnGlobalLayoutListener { placePanel() }
        card.viewTreeObserver.addOnGlobalLayoutListener(viewportListener)
        placePanel()
        settingsDialog = dialog
        dialog.show()
        panel.decorView.viewTreeObserver.addOnGlobalLayoutListener(viewportListener)
        dialog.setOnDismissListener {
            if (card.viewTreeObserver.isAlive) card.viewTreeObserver.removeOnGlobalLayoutListener(viewportListener)
            panel.decorView.viewTreeObserver.removeOnGlobalLayoutListener(viewportListener)
            if (settingsDialog === dialog) {
                settingsDialog = null
                onDismiss()
            }
        }
        for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)) {
            dialog.getButton(which)?.apply {
                isAllCaps = false
                setTextColor(appearance.getColor(R.color.accent))
            }
        }
        return dialog
    }

    private fun showTimer(value: String = library.prefs.getInt("minutes", 30).toString()) {
        val row = LayoutInflater.from(appearance).inflate(R.layout.sleep_timer, null)
        val input = row.findViewById<EditText>(R.id.timer_minutes)
        input.setText(value)
        input.selectAll()
        timerInput = input
        val builder = AlertDialog.Builder(appearance, R.style.SettingsDialog).setView(row)
        val dialog = showCardDialog(builder, timerAnchor = text(R.id.timer)) { timerInput = null }
        dialog.window?.setBackgroundDrawableResource(R.drawable.timer_surface)
        dialog.setCanceledOnTouchOutside(true)
        row.findViewById<View>(R.id.duration_field).setOnClickListener {
            input.requestFocus()
            getSystemService(InputMethodManager::class.java).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
        val confirm = row.findViewById<Button>(R.id.set_timer)
        fun minutes() = input.text.toString().toIntOrNull()?.takeIf { it > 0 }
        fun updateConfirm() {
            input.textSize = if (input.length() > 2) 16f else 21f
            confirm.isEnabled = minutes() != null
            confirm.alpha = if (confirm.isEnabled) 1f else 0.5f
        }
        updateConfirm()
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateConfirm()
        })
        input.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            if (confirm.isEnabled) confirm.performClick()
            true
        }
        confirm.setOnClickListener {
            val duration = minutes() ?: return@setOnClickListener
            command(PlaybackService.TIMER, Bundle().apply { putInt("minutes", duration) })
            dialog.dismiss()
        }
    }

    private fun removeFromQueue(id: String) {
        command(PlaybackService.REMOVE, Bundle().apply { putString("id", id) })
    }

    private fun confirmRemoval(track: Track) {
        removedId = track.id
        val builder = AlertDialog.Builder(appearance, R.style.SettingsDialog).setTitle(track.title)
            .setPositiveButton("Remove from queue") { _, _ -> removeFromQueue(track.id) }
            .setNegativeButton("Cancel", null)
        showCardDialog(builder) { removedId = null }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun render() {
        refreshControls()
        refreshQueue()
        refreshTime()
    }

    private fun refreshControls() {
        val p = controller
        val empty = tracks.isEmpty()
        val active = p?.currentMediaItem?.takeUnless { empty }
        val ready = p != null
        text(R.id.empty_add).apply {
            visibility = if (empty) View.VISIBLE else View.GONE
            isEnabled = ready
        }
        text(R.id.timer).isEnabled = ready
        button(R.id.add).isEnabled = ready
        val metadata = p?.mediaMetadata?.takeIf { active != null }
        val title = metadata?.title ?: active?.mediaMetadata?.title
            ?: tracks.firstOrNull()?.title?.audioDisplayName() ?: getString(R.string.no_audio_yet)
        findViewById<PlayerTitleView>(R.id.title).bind(active?.mediaId, title.toString(), p?.isPlaying == true)
        text(R.id.artist).apply {
            text = metadata?.artist
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        val artwork = metadata?.artworkData
        if (started && !artwork.contentEquals(cardArtwork)) {
            cardArtwork = artwork
            val bitmap = artwork?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            findViewById<ImageView>(R.id.cover).apply {
                if (bitmap != null) setImageBitmap(bitmap) else setImageResource(R.drawable.default_cover)
            }
        }
        val playing = !empty && p?.playWhenReady == true
        val canPlay = ready && !empty
        for (id in listOf(R.id.play, R.id.repeat)) button(id).apply {
            isEnabled = canPlay
            alpha = if (canPlay) 1f else 0.45f
        }
        button(R.id.play).apply {
            setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            contentDescription = if (playing) "Pause" else "Play"
        }
        val mode = playbackMode(p)
        button(R.id.repeat).apply {
            setImageResource(mode.icon)
            contentDescription = mode.label
        }
    }

    private fun refreshQueue() {
        updateTimerWidth()
        adapter.notifyDataSetChanged()
        refreshMessage()
    }

    private fun refreshMessage() {
        val message = if (tracks.isNotEmpty() && library.prefs.getString("reason", "") == "unplayable")
            "No playable files. Add a file or folder." else ""
        text(R.id.message).apply { text = message; visibility = if (message.isEmpty()) View.GONE else View.VISIBLE }
    }

    private fun updateTimerWidth() {
        val timer = text(R.id.timer)
        val configuredTime = format(library.prefs.getInt("minutes", 30) * 60000L).padStart(5, '0')
        timer.minWidth = kotlin.math.ceil(timer.paint.measureText(configuredTime)).toInt() +
            timer.compoundPaddingLeft + timer.compoundPaddingRight
        updateTimerPlacement()
    }

    private fun updateTimerPlacement() {
        val slot = findViewById<FrameLayout>(R.id.timer_slot)
        if (slot.width == 0) return
        val timer = text(R.id.timer)
        val card = findViewById<LinearLayout>(R.id.player_card)
        // Preserve the centered controls. Give an enlarged readout a separate line only if needed.
        val separateLine = timer.minWidth > slot.width - slot.paddingEnd
        val parent = if (separateLine) card else slot
        if (timer.parent === parent) return
        (timer.parent as ViewGroup).removeView(timer)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        if (separateLine) {
            card.addView(timer, LinearLayout.LayoutParams(wrap, wrap).apply {
                gravity = Gravity.END
                marginEnd = (seek.layoutParams as LinearLayout.LayoutParams).marginEnd
            })
        } else {
            slot.addView(timer, FrameLayout.LayoutParams(wrap, wrap, Gravity.END or Gravity.CENTER_VERTICAL))
        }
    }

    private fun refreshTime() {
        val empty = tracks.isEmpty()
        val remaining = if (empty) 0L else library.prefs.getLong("deadline", 0) - SystemClock.elapsedRealtime()
        text(R.id.timer).apply {
            val label = format(remaining + 999).padStart(5, '0')
            if (text != label) {
                text = label
                contentDescription = "Sleep timer, " + label
            }
        }
        val p = controller
        if (empty || p == null) {
            seek.isEnabled = false
            seek.alpha = 0.45f
            seek.progress = 0
            return
        }
        seek.alpha = 1f
        val length = p.duration.takeIf { it > 0 } ?: tracks.getOrNull(p.currentMediaItemIndex)?.duration ?: 0
        seek.isEnabled = p.isCurrentMediaItemSeekable && length > 0
        if (!seeking) {
            seek.progress = if (length > 0) (p.currentPosition * seek.max / length).toInt() else 0
        }
    }

    private val pulse = object : Runnable {
        override fun run() { refreshTime(); handler.postDelayed(this, 500) }
    }

    override fun onStart() {
        super.onStart()
        started = true
        refreshControls()
    }

    override fun onStop() {
        started = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        dispatchPending()
        handler.post(pulse)
    }
    override fun onPause() {
        resumed = false
        handler.removeCallbacks(pulse)
        super.onPause()
    }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("pendingLauncherCommand", launcherCommand)
        out.putLong("themeNoticeUntil", themeNoticeUntil)
        out.putString("minutesInput", timerInput?.text?.toString())
        out.putString("removeId", removedId)
        pendingImport?.let { out.putString("pendingUri", it.first.toString()); out.putBoolean("folder", it.second) }
    }
    override fun onDestroy() {
        application.unregisterComponentCallbacks(systemAppearance)
        handler.removeCallbacks(fadeNotice)
        library.queuePrefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        library.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        controller?.removeListener(playerListener)
        MediaController.releaseFuture(connection)
        super.onDestroy()
    }

    private inner class QueueAdapter : BaseAdapter() {
        override fun getCount() = tracks.size
        override fun getItem(position: Int) = tracks[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView?.takeIf { it.context === appearance }
                ?: LayoutInflater.from(appearance).inflate(R.layout.track, parent, false)
            val track = getItem(position)
            if (row.tag != track.id) {
                row.tag = track.id
                row.animate().cancel()
                row.translationY = 0f
                QueueListView.resetRow(row)
            }
            val active = controller?.currentMediaItem?.mediaId == track.id
            val playing = active && controller?.isPlaying == true
            row.findViewById<TextView>(R.id.number).apply {
                text = String.format(Locale.US, "%02d", position + 1)
                visibility = if (playing) View.INVISIBLE else View.VISIBLE
            }
            row.findViewById<View>(R.id.playing_mark).visibility = if (playing) View.VISIBLE else View.GONE
            row.findViewById<TextView>(R.id.name).apply {
                text = track.title.audioDisplayName()
                setTextColor(appearance.getColor(if (active) R.color.accent else R.color.queue_title))
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            }
            row.findViewById<TextView>(R.id.length).text = if (track.duration > 0) format(track.duration) else "—"
            return row
        }
    }
}
