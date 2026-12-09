package dev.bedtime.player

import android.content.ContentResolver
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.text.Collator
import java.util.Locale
import java.util.UUID

private val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "aif", "aiff", "amr", "wma", "alac", "mka")

fun String.audioDisplayName(): String {
    val dot = lastIndexOf('.')
    if (dot <= 0) return this
    val extension = substring(dot + 1).lowercase(Locale.ROOT)
    val isAudio = extension in audioExtensions ||
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.startsWith("audio/") == true
    return if (isAudio && substring(0, dot).isNotBlank()) substring(0, dot) else this
}

data class Track(val id: String, val uri: Uri, val title: String, val duration: Long, val grant: Uri) {
    fun item(): MediaItem = MediaItem.Builder().setMediaId(id).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title.audioDisplayName()).build()).build()

    fun json() = JSONObject().put("id", id).put("uri", uri.toString())
        .put("title", title).put("duration", duration).put("grant", grant.toString())
}

private const val ARTWORK_SIZE = 256

class Library(private val context: Context) {
    val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
    val queuePrefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    init {
        // Commit the new copy before dropping the only copy in pre-0.1.8 installations.
        prefs.getString("queue", null)?.let { legacy ->
            if (queuePrefs.contains("queue") || queuePrefs.edit().putString("queue", legacy).commit()) {
                prefs.edit().remove("queue").apply()
            }
        }
    }

    fun load(): List<Track> {
        val array = JSONArray(queuePrefs.getString("queue", null) ?: prefs.getString("queue", "[]"))
        return List(array.length()) { i ->
            val row = array.getJSONObject(i)
            val uri = Uri.parse(row.getString("uri"))
            val grant = when {
                row.has("grant") -> Uri.parse(row.getString("grant"))
                DocumentsContract.isTreeUri(uri) ->
                    DocumentsContract.buildTreeDocumentUri(uri.authority!!, DocumentsContract.getTreeDocumentId(uri))
                else -> uri
            }
            Track(row.getString("id"), uri, row.getString("title"), row.getLong("duration"), grant)
        }
    }

    fun save(tracks: List<Track>) {
        val array = JSONArray()
        tracks.forEach { array.put(it.json()) }
        queuePrefs.edit().putString("queue", array.toString()).apply()
    }

    fun read(uri: Uri, folder: Boolean): List<Track> {
        val resolver = context.contentResolver
        val files = if (folder) children(resolver, uri) else {
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            listOf(uri to (name ?: "Audio"))
        }
        return files.map { (file, name) ->
            Track(UUID.randomUUID().toString(), file, name, 0L, uri)
        }
    }

    fun readDuration(file: Uri): Long = runCatching {
        MediaMetadataRetriever().use { reader ->
            reader.setDataSource(context, file)
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }
    }.getOrDefault(0L)

    private fun Bitmap.png(): ByteArray = ByteArrayOutputStream().use { stream ->
        compress(Bitmap.CompressFormat.PNG, 100, stream)
        stream.toByteArray()
    }

    private val defaultArtwork by lazy {
        val cover = Bitmap.createBitmap(ARTWORK_SIZE, ARTWORK_SIZE, Bitmap.Config.ARGB_8888)
        requireNotNull(context.getDrawable(R.drawable.default_cover)).apply {
            setBounds(0, 0, cover.width, cover.height)
            draw(Canvas(cover))
        }
        cover.png()
    }

    fun readPlaybackMetadata(item: MediaItem): MediaMetadata {
        val result = item.mediaMetadata.buildUpon()
        var artwork: ByteArray? = null
        try {
            MediaMetadataRetriever().use { reader ->
                reader.setDataSource(context, requireNotNull(item.localConfiguration).uri)
                fun tag(key: Int) = reader.extractMetadata(key)?.trim()?.takeIf { it.isNotEmpty() }
                tag(MediaMetadataRetriever.METADATA_KEY_TITLE)?.let { result.setTitle(it) }
                result.setArtist(tag(MediaMetadataRetriever.METADATA_KEY_ARTIST))
                artwork = reader.embeddedPicture?.let { bytes ->
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                        val scale = minOf(1.0, ARTWORK_SIZE.toDouble() / maxOf(info.size.width, info.size.height))
                        decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }.png()
                }
            }
        } catch (_: Exception) {
            // Keep any tags already read, even if the embedded picture cannot be decoded.
        }
        return result.setArtworkData(artwork ?: defaultArtwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()
    }

    private fun children(resolver: ContentResolver, tree: Uri): List<Pair<Uri, String>> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val fields = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val files = mutableListOf<Pair<Uri, String>>()
        resolver.query(query, fields, null, null, null)?.use {
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                val mime = it.getString(2).orEmpty()
                val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val inferred = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                if (mime.startsWith("audio/") || (mime != DocumentsContract.Document.MIME_TYPE_DIR && inferred?.startsWith("audio/") == true)) {
                    files += DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)) to name
                }
            }
        }
        val collator = Collator.getInstance()
        return files.sortedWith { a, b -> collator.compare(a.second, b.second) }
    }
}
