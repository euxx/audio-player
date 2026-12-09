package dev.bedtime.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executors

@UnstableApi
class PlaybackService : MediaSessionService() {
    companion object {
        const val LAUNCH = "launcher"
        const val REOPEN = "reopen"
        const val IMPORT = "import"
        const val REMOVE = "remove"
        const val PLAY = "playFrom"
        const val TIMER = "setMinutes"
        val commands = listOf(LAUNCH, REOPEN, IMPORT, REMOVE, PLAY, TIMER)
    }

    private lateinit var library: Library
    private lateinit var player: ExoPlayer
    private lateinit var sessionPlayer: MetadataPlayer
    private lateinit var session: MediaSession
    private val queue = mutableListOf<Track>()
    private val failed = mutableSetOf<String>()
    private val imports = Executors.newSingleThreadExecutor()
    private val metadata = Executors.newSingleThreadExecutor()
    private val importing = mutableListOf<Uri>()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs get() = library.prefs
    private var deadline = 0L
    private var reason = "ready"
    private var minutes = 30
    private var lastCheckpoint = 0L
    private var released = false
    private var headphonesBlocked = false

    override fun onCreate() {
        super.onCreate()
        library = Library(this)
        minutes = prefs.getInt("minutes", 30)
        reason = prefs.getString("reason", "ready") ?: "ready"
        headphonesBlocked = prefs.getBoolean("headphonesBlocked", false)
        val boot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        if (boot != -1 && prefs.getInt("boot", -2) == boot) deadline = prefs.getLong("deadline", 0)
        prefs.edit().putInt("boot", boot).apply()
        queue.addAll(library.load())
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_ALL)
        player.shuffleModeEnabled = prefs.getBoolean("shuffle", false)
        if (queue.isNotEmpty()) {
            val currentId = prefs.getString("current", null)
            val index = queue.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
            player.setMediaItems(queue.map { it.item() }, index, prefs.getLong("position", 0))
        }
        sessionPlayer = MetadataPlayer(player, library)
        sessionPlayer.load(player.currentMediaItem)
        player.addListener(listener)
        if (queue.isNotEmpty() && reason != "unplayable") player.prepare()
        fillDurations(queue.filter { it.duration == 0L })
        val needed = queue.mapTo(mutableSetOf()) { it.grant }
        contentResolver.persistedUriPermissions.filter { it.uri !in needed }.forEach { releaseGrant(it.uri) }
        val openPlayer = Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
        val pending = PendingIntent.getActivity(this, 0, openPlayer, PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, sessionPlayer).setSessionActivity(pending).setCallback(Commands()).build()
        checkExpiry()
        save()
        handler.post(pulse)
    }

    private fun save() {
        prefs.edit().putLong("deadline", deadline).putInt("minutes", minutes)
            .putString("reason", reason).putBoolean("headphonesBlocked", headphonesBlocked)
            .putString("current", player.currentMediaItem?.mediaId)
            .putLong("position", player.currentPosition.coerceAtLeast(0))
            .putInt("repeat", player.repeatMode).putBoolean("shuffle", player.shuffleModeEnabled).apply()
    }

    private fun checkExpiry(): Boolean {
        if (deadline == 0L || SystemClock.elapsedRealtime() < deadline) return false
        deadline = 0
        if (player.playWhenReady || reason == "playing") reason = "expired"
        player.pause()
        save()
        return true
    }

    private val pulse = object : Runnable {
        override fun run() {
            checkExpiry()
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying && now - lastCheckpoint >= 5000) {
                lastCheckpoint = now
                save()
            }
            val remaining = deadline - now
            handler.postDelayed(this, if (remaining > 0) remaining.coerceAtMost(5000) else 5000)
        }
    }

    private fun startTimer() {
        deadline = SystemClock.elapsedRealtime() + minutes * 60000L
        handler.removeCallbacks(pulse)
        handler.post(pulse)
        save()
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            sessionPlayer.load(mediaItem)
        }

        override fun onPlayWhenReadyChanged(ready: Boolean, change: Int) {
            if (ready) {
                reason = "playing"
                headphonesBlocked = false
            } else if (change == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                reason = "paused"
                headphonesBlocked = true
            } else if (reason == "playing") reason = "paused"
            save()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                if (checkExpiry()) return
                failed.clear()
                if (deadline == 0L) return startTimer()
            }
            save()
        }

        override fun onEvents(p: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
                checkExpiry()
                save()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val bad = player.currentMediaItem?.mediaId ?: return
            failed.add(bad)
            val resume = player.playWhenReady && !checkExpiry()
            val next = nextPlayableIndex()
            if (next == C.INDEX_UNSET) {
                reason = "unplayable"
                deadline = 0
                player.pause()
            } else {
                player.seekToDefaultPosition(next)
                player.playWhenReady = resume
                player.prepare()
            }
            save()
        }
    }

    private fun nextPlayableIndex(): Int {
        val timeline = player.currentTimeline
        var index = player.currentMediaItemIndex
        repeat(timeline.windowCount) {
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_ALL, player.shuffleModeEnabled)
            if (player.getMediaItemAt(index).mediaId !in failed) return index
        }
        return C.INDEX_UNSET
    }

    private fun play(id: String? = null) {
        if (queue.isEmpty()) return
        checkExpiry()
        failed.clear()
        if (id != null) {
            val index = queue.indexOfFirst { it.id == id }
            if (index < 0) return
            player.seekToDefaultPosition(index)
        }
        headphonesBlocked = false
        reason = "playing"
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
        save()
    }

    private fun releaseGrant(uri: Uri) {
        if (uri in importing || queue.any { it.grant == uri }) return
        try {
            contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // The provider or user already revoked the permission.
        }
    }

    private fun fillDurations(entries: List<Track>) {
        if (entries.isEmpty()) return
        metadata.execute {
            val durations = mutableMapOf<String, Long>()
            for (entry in entries) {
                if (Thread.currentThread().isInterrupted) return@execute
                val duration = library.readDuration(entry.uri)
                if (duration > 0) durations[entry.id] = duration
            }
            handler.post {
                if (released || durations.isEmpty()) return@post
                var changed = false
                for (i in queue.indices) {
                    val duration = durations[queue[i].id] ?: continue
                    queue[i] = queue[i].copy(duration = duration)
                    changed = true
                }
                if (changed) library.save(queue)
            }
        }
    }

    private fun append(entries: List<Track>) {
        if (entries.isEmpty()) return
        val shouldStart = !headphonesBlocked && (queue.isEmpty() || reason == "unplayable")
        queue.addAll(entries)
        library.save(queue)
        player.addMediaItems(entries.map { it.item() })
        if (shouldStart) play(entries.first().id)
        fillDurations(entries)
        save()
    }

    private fun remove(id: String?) {
        val index = queue.indexOfFirst { it.id == id }
        if (index < 0) return
        checkExpiry()
        val wrap = index == player.currentMediaItemIndex && index == queue.lastIndex
        val resume = player.playWhenReady
        val removed = queue.removeAt(index)
        library.save(queue)
        if (queue.isEmpty()) {
            reason = "ready"
            deadline = 0
            player.pause()
        }
        player.removeMediaItem(index)
        releaseGrant(removed.grant)
        if (wrap && queue.isNotEmpty()) {
            player.seekToDefaultPosition(0)
            if (resume && !checkExpiry()) { player.prepare(); player.play() }
        }
        save()
    }

    private inner class Commands : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val allowed = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            if (controller.packageName == packageName) commands.forEach { allowed.add(SessionCommand(it, Bundle.EMPTY)) }
            val playback = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .remove(Player.COMMAND_SET_MEDIA_ITEM)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(allowed.build()).setAvailablePlayerCommands(playback).build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                REOPEN -> {
                    // A fresh launcher task starts a new listening session, even if the
                    // old playback service outlived its screen. Keep the item and position.
                    if (queue.isNotEmpty()) {
                        deadline = 0
                        if (player.isPlaying) startTimer() else play()
                    } else if (headphonesBlocked) {
                        headphonesBlocked = false
                        save()
                    }
                }
                LAUNCH -> {
                    checkExpiry()
                    if (!player.playWhenReady && !headphonesBlocked && reason !in listOf("paused", "unplayable")) play()
                }
                PLAY -> play(args.getString("id"))
                REMOVE -> remove(args.getString("id"))
                TIMER -> {
                    val value = args.getInt("minutes")
                    if (value < 1) return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    checkExpiry()
                    minutes = value
                    if (deadline > 0) startTimer() else save()
                }
                IMPORT -> {
                    val uri = Uri.parse(args.getString("uri") ?: "")
                    val folder = args.getBoolean("folder")
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    importing.add(uri)
                    val result = com.google.common.util.concurrent.SettableFuture.create<SessionResult>()
                    imports.execute {
                        val entries = runCatching { library.read(uri, folder) }.getOrDefault(emptyList())
                        handler.post {
                            importing.remove(uri)
                            if (!released) {
                                append(entries)
                                if (entries.isEmpty()) releaseGrant(uri)
                            }
                            val code = if (released || entries.isEmpty()) SessionError.ERROR_BAD_VALUE else SessionResult.RESULT_SUCCESS
                            result.set(SessionResult(code))
                        }
                    }
                    return result
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        released = true
        save()
        imports.shutdown()
        metadata.shutdownNow()
        handler.removeCallbacks(pulse)
        player.removeListener(listener)
        session.release()
        sessionPlayer.close()
        player.release()
        super.onDestroy()
    }
}
