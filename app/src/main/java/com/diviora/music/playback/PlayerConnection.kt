package com.diviora.music.playback

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.diviora.music.core.model.MediaSource
import com.diviora.music.data.db.MediaEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class QueueEntry(val index: Int, val mediaId: String, val title: String, val artist: String?)

data class PlayerUiState(
    val connected: Boolean = false,
    val mediaId: String? = null,
    val title: String = "",
    val artist: String? = null,
    val artworkUri: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val speed: Float = 1f,
    val isVideo: Boolean = false,
    val queue: List<QueueEntry> = emptyList(),
    val currentIndex: Int = 0,
    val error: String? = null,
    val sleepTimerEndsAtMs: Long? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    /** Set when the current item is a YouTube/Spotify/SoundCloud link shown in its official player in the same block. */
    val embedUri: String? = null,
    /** Position in the list the user started (all types), and whether there is something before/after. */
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
) {
    val isEmbed: Boolean get() = embedUri != null
}

/** UI-side connection to [PlaybackService] through a Media3 MediaController. */
class PlayerConnection(private val context: Context, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()
    var controller: MediaController? = null
        private set
    private var ticker: Job? = null
    private var sleepJob: Job? = null
    private val pending = ArrayList<(MediaController) -> Unit>()

    fun connect() {
        if (controller != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(listener)
            refresh()
            pending.forEach { it(c) }; pending.clear()
        }, ContextCompat.getMainExecutor(context))
    }

    private fun withController(block: (MediaController) -> Unit) {
        val c = controller
        if (c != null) block(c) else { pending += block; connect() }
    }

    /** Hook to refresh expiring signed URLs before playback (set by the app container). */
    var beforePlay: (suspend (List<MediaEntity>) -> List<MediaEntity>)? = null

    fun playItems(items: List<MediaEntity>, startIndex: Int = 0) {
        if (items.isEmpty()) return
        val hook = beforePlay
        if (hook != null) { scope.launch(Dispatchers.Main) { playNow(runCatching { hook(items) }.getOrDefault(items), startIndex) }; return }
        playNow(items, startIndex)
    }

    /**
     * One player for every kind of item. The list the user started is kept as the "context": consecutive local/online
     * audio/video items play as one run in ExoPlayer; a YouTube/Spotify/SoundCloud item is shown in its official player in
     * the same Now Playing block. Next/Previous walk the whole context in order, whatever the type.
     */
    private var contextItems: List<MediaEntity> = emptyList()
    private var embedIndex: Int = -1

    private fun playNow(items: List<MediaEntity>, startIndex: Int) {
        val start = startIndex.coerceIn(0, items.lastIndex)
        contextItems = items
        val target = items[start]
        if (target.source == MediaSource.EMBED) {
            controller?.pause()
            embedIndex = start
            publishEmbed(target)
            com.diviora.music.ui.UiEvents.open("player")
            return
        }
        embedIndex = -1
        // The run of playable items around the start, up to the nearest embed on each side.
        var from = start; while (from > 0 && items[from - 1].source != MediaSource.EMBED) from--
        var to = start; while (to < items.lastIndex && items[to + 1].source != MediaSource.EMBED) to++
        val run = items.subList(from, to + 1)
        withController { c ->
            c.setMediaItems(run.map { it.toMediaItem() }, start - from, 0L)
            c.prepare(); c.play()
        }
    }

    private fun publishEmbed(m: MediaEntity) {
        val i = embedIndex
        _state.update {
            it.copy(
                mediaId = m.id.toString(), title = m.title, artist = m.artist, artworkUri = m.artworkUri,
                isPlaying = false, isBuffering = false, positionMs = 0, durationMs = 0, error = null,
                isVideo = m.kind == com.diviora.music.core.model.MediaKind.VIDEO, embedUri = m.uri,
                queue = contextItems.mapIndexed { n, e -> QueueEntry(n, e.id.toString(), e.title, e.artist) }, currentIndex = i,
                hasPrevious = i > 0, hasNext = i < contextItems.lastIndex,
            )
        }
    }

    /** Index in the context of the item ExoPlayer is playing now. */
    private fun nativeContextIndex(c: MediaController): Int =
        contextItems.indexOfFirst { it.id.toString() == c.currentMediaItem?.mediaId }

    private fun step(delta: Int) {
        if (embedIndex >= 0) {
            val n = embedIndex + delta
            if (n in contextItems.indices) playNow(contextItems, n)
            return
        }
        withController { c ->
            val canInPlayer = if (delta > 0) c.hasNextMediaItem() else c.hasPreviousMediaItem()
            val ci = nativeContextIndex(c)
            when {
                delta < 0 && c.currentPosition > 3000 -> c.seekTo(0)
                canInPlayer -> if (delta > 0) c.seekToNextMediaItem() else c.seekToPreviousMediaItem()
                ci >= 0 && (ci + delta) in contextItems.indices -> playNow(contextItems, ci + delta)
                delta < 0 -> c.seekTo(0)
            }
        }
    }

    /** Stops playback and clears the queue (the mini player's close button). */
    fun close() {
        embedIndex = -1; contextItems = emptyList()
        _state.update { PlayerUiState(connected = it.connected) }
        withController { c -> c.stop(); c.clearMediaItems(); setSleepTimer(null) }
    }
    fun seekBy(deltaMs: Long) = withController { c -> c.seekTo((c.currentPosition + deltaMs).coerceAtLeast(0)) }

    fun addToQueue(items: List<MediaEntity>, next: Boolean = false) = withController { c ->
        val mapped = items.filter { it.source != MediaSource.EMBED }.map { it.toMediaItem() }
        if (mapped.isEmpty()) return@withController
        if (c.mediaItemCount == 0) { c.setMediaItems(mapped); c.prepare(); return@withController }
        if (next) c.addMediaItems(c.currentMediaItemIndex + 1, mapped) else c.addMediaItems(mapped)
    }

    /** For an embedded player the platform's own controls play/pause; this toggles DIVIORA's own player only. */
    fun togglePlay() {
        if (embedIndex >= 0) return
        withController { c -> if (c.isPlaying) c.pause() else { if (c.playbackState == Player.STATE_IDLE) c.prepare(); c.play() } }
    }
    fun next() = step(+1)
    fun previous() = step(-1)
    fun seekTo(ms: Long) = withController { it.seekTo(ms) }
    /** Jump to an entry of the Up next list (context indices when an embed is showing, player indices otherwise). */
    fun jumpTo(index: Int) {
        if (embedIndex >= 0) { if (index in contextItems.indices) playNow(contextItems, index); return }
        withController { it.seekTo(index, 0); it.play() }
    }
    fun removeAt(index: Int) = withController { it.removeMediaItem(index) }
    fun moveItem(from: Int, to: Int) = withController { it.moveMediaItem(from, to) }
    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
    fun setSpeed(speed: Float) = withController { it.playbackParameters = PlaybackParameters(speed) }

    /** Sleep timer: pauses after [minutes]. Pass null to cancel it. */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        if (minutes == null) { _state.update { it.copy(sleepTimerEndsAtMs = null) }; return }
        val endsAt = System.currentTimeMillis() + minutes * 60_000L
        _state.update { it.copy(sleepTimerEndsAtMs = endsAt) }
        sleepJob = scope.launch(Dispatchers.Main) {
            delay(minutes * 60_000L)
            controller?.pause()
            _state.update { it.copy(sleepTimerEndsAtMs = null) }
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            // End of a run of DIVIORA-played items: continue with the next item of the list (e.g. a YouTube link).
            if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED && embedIndex < 0) {
                val c = controller
                if (c != null && !c.hasNextMediaItem() && c.repeatMode == Player.REPEAT_MODE_OFF) {
                    val ci = nativeContextIndex(c)
                    if (ci >= 0 && ci < contextItems.lastIndex) { playNow(contextItems, ci + 1); return }
                }
            }
            // Something (e.g. a Bluetooth play button) resumed DIVIORA's player while an embed was showing.
            if (embedIndex >= 0 && player.isPlaying) embedIndex = -1
            refresh()
        }
    }

    private fun refresh() {
        val c = controller ?: return
        if (embedIndex >= 0) { _state.update { it.copy(connected = true) }; return }
        val item: MediaItem? = c.currentMediaItem
        val queue = (0 until c.mediaItemCount).map { i ->
            val m = c.getMediaItemAt(i)
            QueueEntry(i, m.mediaId, m.mediaMetadata.title?.toString() ?: "", m.mediaMetadata.artist?.toString())
        }
        _state.update {
            it.copy(
                connected = true,
                mediaId = item?.mediaId,
                title = item?.mediaMetadata?.title?.toString() ?: "",
                artist = item?.mediaMetadata?.artist?.toString(),
                artworkUri = item?.mediaMetadata?.artworkUri?.toString(),
                isPlaying = c.isPlaying,
                isBuffering = c.playbackState == Player.STATE_BUFFERING,
                positionMs = c.currentPosition.coerceAtLeast(0),
                durationMs = c.duration.takeIf { d -> d > 0 } ?: 0,
                shuffle = c.shuffleModeEnabled,
                repeatMode = c.repeatMode,
                speed = c.playbackParameters.speed,
                isVideo = item?.isVideo() == true,
                queue = queue,
                currentIndex = c.currentMediaItemIndex,
                error = c.playerError?.let { e -> friendlyError(e) },
                videoWidth = c.videoSize.width, videoHeight = c.videoSize.height,
                embedUri = null,
                hasPrevious = c.hasPreviousMediaItem() || nativeContextIndex(c) > 0,
                hasNext = c.hasNextMediaItem() || nativeContextIndex(c).let { i -> i >= 0 && i < contextItems.lastIndex },
            )
        }
        if (c.isPlaying && ticker?.isActive != true) {
            ticker = scope.launch(Dispatchers.Main) {
                while (isActive && controller?.isPlaying == true) {
                    _state.update { s -> s.copy(positionMs = controller?.currentPosition ?: 0) }
                    delay(500)
                }
            }
        }
    }
}

/** Short, plain-language playback errors (the technical code goes to logcat, not the screen). */
fun friendlyError(e: androidx.media3.common.PlaybackException): String {
    val n = e.errorCodeName
    return when {
        "BAD_HTTP_STATUS" in n || "FILE_NOT_FOUND" in n -> "This link isn't available (the server refused it)."
        "NETWORK" in n || "TIMEOUT" in n -> "No internet connection."
        "DECOD" in n || "FORMAT_UNSUPPORTED" in n -> "This device can't play this file's format."
        "AUDIO_TRACK" in n -> "Audio output isn't available right now."
        "PARSING" in n -> "This file looks damaged or isn't a media file."
        "NO_PERMISSION" in n -> "DIVIORA no longer has access to this file."
        else -> "Couldn't play this item."
    }.also { android.util.Log.w("Playback", "$n: ${e.message}") }
}
