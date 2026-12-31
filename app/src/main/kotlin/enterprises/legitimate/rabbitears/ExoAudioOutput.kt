package enterprises.legitimate.rabbitears

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.kit.AudioOutput

/**
 * The music's ExoPlayer, one per process, which the media session in [PlaybackService] publishes to
 * the notification and the lock screen. It holds only the song playing; the queue is the music
 * player's. [onPlay] runs before each play so the service is up to keep it going in the background.
 * The player is built when first asked for: a song loads, or the service takes it.
 */
@OptIn(UnstableApi::class)
class ExoAudioOutput(private val context: Context, private val onPlay: () -> Unit) : AudioOutput {
    private val lazyPlayer = lazy {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(serverMedia(context))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { it.addListener(listener) }
    }

    val player: ExoPlayer by lazyPlayer

    override var onFailure: ((String) -> Unit)? = null
    override var onEnd: (() -> Unit)? = null

    override var isPaused by mutableStateOf(true)
        private set

    override var beat by mutableIntStateOf(0)
        private set

    override var onPausedChanged: (() -> Unit)? = null

    private val listener =
        object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isPaused = !playWhenReady
                onPausedChanged?.invoke()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                beat++
            }

            override fun onPlayerError(error: PlaybackException) {
                onFailure?.invoke("${error.errorCodeName}: ${error.message}")
            }

            override fun onPlaybackStateChanged(state: Int) {
                beat++
                if (state == Player.STATE_ENDED) onEnd?.invoke()
            }
        }

    override fun load(url: String, hls: Boolean, song: MusicSong, artUrl: String?) {
        val metadata =
            MediaMetadata.Builder()
                .setTitle(song.title)
                .setArtist(song.artistName)
                .setAlbumTitle(song.albumTitle)
                .setArtworkUri(artUrl?.toUri())
                .setDurationMs(song.durationMs)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .build()
        val item =
            MediaItem.Builder()
                .setUri(url)
                .setMediaId(song.id)
                .setMediaMetadata(metadata)
                .apply { if (hls) setMimeType(MimeTypes.APPLICATION_M3U8) }
                .build()
        player.setWakeMode(wakeMode(url))
        player.setMediaItem(item)
        player.prepare()
    }

    override fun play() {
        onPlay()
        player.playWhenReady = true
    }

    override fun pause() {
        built()?.playWhenReady = false
    }

    override fun seek(ms: Long) {
        built()?.seekTo(maxOf(0, ms))
    }

    override fun stop() {
        val player = built() ?: return
        player.playWhenReady = false
        player.stop()
        player.clearMediaItems()
    }

    override val positionMs: Long
        get() = built()?.currentPosition ?: 0

    /** The player if it has been built; what has no song to act on does not build one. */
    internal fun built(): ExoPlayer? = if (lazyPlayer.isInitialized()) lazyPlayer.value else null

    companion object {
        /** A song on the device's own files needs no Wi-Fi lock to play through. */
        fun wakeMode(url: String): Int =
            if (url.startsWith("file:")) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
    }
}
