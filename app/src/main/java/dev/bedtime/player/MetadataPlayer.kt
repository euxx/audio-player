package dev.bedtime.player

import android.os.Handler
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Exposes the current track's display metadata without modifying the playback queue. */
@UnstableApi
internal class MetadataPlayer(player: Player, private val library: Library) : ForwardingSimpleBasePlayer(player) {
    private val reader = Executors.newSingleThreadExecutor()
    private val handler = Handler(player.applicationLooper)
    private var pending: Future<*>? = null
    private var currentId: String? = null
    private var metadata: MediaMetadata? = null

    fun load(item: MediaItem?) {
        if (currentId == item?.mediaId) return
        pending?.cancel(true)
        currentId = item?.mediaId
        metadata = null
        if (item == null) return
        pending = reader.submit {
            val result = library.readPlaybackMetadata(item)
            handler.post {
                if (currentId == item.mediaId) {
                    metadata = result
                    invalidateState()
                }
            }
        }
    }

    override fun getState(): State {
        val state = super.getState()
        val item = player.currentMediaItem ?: return state
        val display = metadata?.takeIf { item.mediaId == currentId } ?: item.mediaMetadata
        val merged = state.currentMetadata.buildUpon()
            .setTitle(display.title).setDisplayTitle(display.title).setArtist(display.artist)
            .setArtworkUri(null).setArtworkData(display.artworkData, display.artworkDataType)
            .build()
        return state.buildUpon().setPlaylist(state.timeline, state.currentTracks, merged).build()
    }

    fun close() {
        currentId = null
        reader.shutdownNow()
    }
}
