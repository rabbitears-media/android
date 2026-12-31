package enterprises.legitimate.rabbitears.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.Api
import enterprises.legitimate.rabbitears.kit.ArtworkSize
import enterprises.legitimate.rabbitears.kit.Fetched
import enterprises.legitimate.rabbitears.kit.PlaceholderKind
import enterprises.legitimate.rabbitears.kit.ProfileColors
import enterprises.legitimate.rabbitears.kit.remembersArtwork
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Artwork needs the device token, so it is fetched through the API's client and kept decoded in
 * memory by its address and the size it was decoded for, up to [ArtworkSize.cacheBytes], with the
 * client's disk cache beneath. An image the server does not have stays missing; one that failed to
 * arrive is asked for again the next time its tile appears. A changed image comes at a new address,
 * so nothing held is ever asked for again.
 *
 * A load belongs to the store, not to the tile that asked: it runs to the end and keeps its image
 * when the tile has left, and tiles asking for one image meanwhile share it. At most [LOADS] run at
 * once.
 */
class ArtworkStore(
    private val api: Api,
    /** The art kept with downloads, which stands in with the server out of reach. */
    private val kept: (path: String) -> File? = { null },
    /** With the server out of reach, artwork comes from downloads, else the disk cache. */
    private val unreachable: () -> Boolean = { false },
) {
    /** The bucket each address was last kept at, so a tile that has it needs no placeholder. */
    private val sizes = ConcurrentHashMap<String, Int>()

    private val cache =
        object :
            LruCache<String, ImageBitmap>(
                ArtworkSize.cacheBytes(Runtime.getRuntime().maxMemory()),
            ) {
            override fun sizeOf(key: String, value: ImageBitmap) =
                value.asAndroidBitmap().allocationByteCount

            override fun entryRemoved(
                evicted: Boolean,
                key: String,
                oldValue: ImageBitmap,
                newValue: ImageBitmap?,
            ) {
                if (evicted)
                    sizes.remove(key.substringBeforeLast('@'), key.substringAfterLast('@').toInt())
            }
        }

    /** Seek preview frames, at their own size and apart so a scrub cannot push artwork out. */
    private val previews =
        object : LruCache<String, ImageBitmap>(PREVIEW_BYTES) {
            override fun sizeOf(key: String, value: ImageBitmap) =
                value.asAndroidBitmap().allocationByteCount
        }

    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val loading = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()
    private val loads = Dispatchers.IO.limitedParallelism(LOADS)
    private val scope = CoroutineScope(SupervisorJob() + loads)

    /** Forgets every image held in memory and every miss, so each is fetched again. */
    fun clear() {
        cache.evictAll()
        previews.evictAll()
        sizes.clear()
        missing.clear()
    }

    /** The image at [path] in memory now, at any size, so a tile that has it needs no fade. */
    fun peek(path: String): ImageBitmap? = sizes[path]?.let { cache.get(key(path, it)) }

    /** The preview frame at [path] if it is in memory now. */
    fun peekPreview(path: String): ImageBitmap? = previews.get(path)

    /**
     * The image at [path] decoded for a slot [maxPixel] across; one an avatar-sized default covers
     * when the slot is not known.
     */
    suspend fun load(path: String, maxPixel: Int = DEFAULT_PIXELS): ImageBitmap? {
        val bucket = ArtworkSize.bucket(maxPixel)
        val key = key(path, bucket)
        cache.get(key)?.let {
            return it
        }
        if (path in missing) return null
        val shared =
            loading.computeIfAbsent(key) {
                scope.async(start = CoroutineStart.LAZY) {
                    try {
                        keep(path, read(path, bucket)) { image ->
                            cache.put(key, image)
                            sizes[path] = bucket
                        }
                    } finally {
                        loading.remove(key)
                    }
                }
            }
        shared.start()
        return shared.await()
    }

    /**
     * The preview frame at [path], whole. A frame whose tile has gone is dropped once fetched, so a
     * scrub leaves only the frames it stopped on.
     */
    suspend fun loadPreview(path: String): ImageBitmap? {
        previews.get(path)?.let {
            return it
        }
        if (path in missing) return null
        return withContext(loads) {
            val read = read(path, 0) { ensureActive() }
            ensureActive()
            keep(path, read) { previews.put(path, it) }
        }
    }

    private fun key(path: String, bucket: Int) = "$path@$bucket"

    /** [bucket] is 0 for the whole image; [betweenSteps] may throw to give up before the decode. */
    private fun read(
        path: String,
        bucket: Int,
        betweenSteps: () -> Unit = {},
    ): Pair<Fetched, Result<ImageBitmap?>> {
        val offline = unreachable()
        val fetched =
            kept(path)?.takeIf { offline && it.exists() }?.let { Fetched(200, it.readBytes()) }
                ?: api.bytes(path, kept = offline)
        betweenSteps()
        return fetched to runCatching { fetched.body?.let { decode(it, bucket) } }
    }

    private fun decode(bytes: ByteArray, bucket: Int): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options =
            BitmapFactory.Options().apply {
                inSampleSize = ArtworkSize.sampleSize(bounds.outWidth, bounds.outHeight, bucket)
            }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }

    private fun keep(
        path: String,
        read: Pair<Fetched, Result<ImageBitmap?>>,
        remember: (ImageBitmap) -> Unit,
    ): ImageBitmap? {
        val (fetched, image) = read
        val decoded = image.getOrNull()
        if (remembersArtwork(fetched.status, decoded != null)) {
            if (decoded != null) remember(decoded) else missing.add(path)
        }
        return decoded
    }

    companion object {
        /**
         * Concurrent fetch-and-decode runs, so a fling queues loads instead of flooding the pool.
         */
        const val LOADS = 4

        /** The slot size [load] decodes for when it is given none; avatars fit well within it. */
        const val DEFAULT_PIXELS = 512

        private const val PREVIEW_BYTES = 8 shl 20
    }
}

val LocalArtwork = compositionLocalOf<ArtworkStore?> { null }

/** The tile palette, stable per id, so a title keeps its color until its artwork arrives. */
private val ART =
    longArrayOf(
        0x2E6B8A,
        0x6B3A2E,
        0x5B6B3F,
        0x4A3F5B,
        0x3F5B8A,
        0x5A2B2B,
        0x2B5A4A,
        0x8A5A2B,
        0x3B3F55,
        0x4C4A48,
    )
/** Cast and crew placeholders; the server's profile colors, which profiles take from it alone. */
private val AVATARS = ProfileColors.PALETTE.map { it.removePrefix("#").toLong(16) }

fun artColor(id: String) = Color(0xFF000000 or ART[Math.floorMod(id.hashCode(), ART.size)])

fun avatarColor(id: String) =
    Color(0xFF000000 or AVATARS[Math.floorMod(id.hashCode(), AVATARS.size)])

/** A colored box that paints the image at [path] over itself once it loads. */
@Composable
fun Art(
    path: String?,
    color: Color,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {},
) = Art(path, color, modifier, null, content = content)

/**
 * As above, with [kind]'s placeholder over the color until the image has loaded, and for good when
 * there is none. The image fades in over it, unless it was already in memory. The image is decoded
 * for the size the box is laid out at; a [preview] is a seek preview frame, kept apart and whole.
 */
@Composable
fun Art(
    path: String?,
    color: Color,
    modifier: Modifier,
    kind: PlaceholderKind?,
    preview: Boolean = false,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val store = LocalArtwork.current
    var slot by remember { mutableIntStateOf(0) }
    val held =
        remember(path, store, preview) {
            path?.let { if (preview) store?.peekPreview(it) else store?.peek(it) }
        }
    // produceState keeps its value across a key change, so each is tagged with its path.
    val loaded by
        produceState(path to held, path, store, preview, ArtworkSize.bucket(slot)) {
            val bucket = ArtworkSize.bucket(slot)
            if (path != null && store != null && (preview || bucket > 0))
                (if (preview) store.loadPreview(path) else store.load(path, bucket))?.let {
                    value = path to it
                }
        }
    val image = if (loaded.first == path) loaded.second else held
    // The system's animation scale applies, so a phone set to remove animations shows it at once.
    val shown = remember(path, store) { Animatable(if (held != null) 1f else 0f) }
    LaunchedEffect(image) { if (image != null) shown.animateTo(1f, tween(IMAGE_FADE_MS)) }
    Box(modifier.background(color).onSizeChanged { slot = maxOf(it.width, it.height) }) {
        if (kind != null)
            Image(
                painterResource(kind.icon),
                null,
                Modifier.align(Alignment.Center).fillMaxSize(0.4f).graphicsLayer {
                    alpha = 0.6f * (1f - shown.value)
                },
            )
        image?.let {
            Image(
                it,
                null,
                Modifier.matchParentSize().graphicsLayer { alpha = shown.value },
                contentScale = ContentScale.Crop,
            )
        }
        content()
    }
}

internal const val IMAGE_FADE_MS = 200

private val PlaceholderKind.icon: Int
    get() =
        when (this) {
            PlaceholderKind.Movie -> R.drawable.ic_lucide_film
            PlaceholderKind.Show -> R.drawable.ic_lucide_tv
            PlaceholderKind.Album -> R.drawable.ic_lucide_disc
            PlaceholderKind.Artist -> R.drawable.ic_lucide_mic_vocal
            PlaceholderKind.Song -> R.drawable.ic_lucide_eighth_note
            PlaceholderKind.Channel -> R.drawable.ic_lucide_tv_minimal_play
            PlaceholderKind.Video -> R.drawable.ic_lucide_square_play
            PlaceholderKind.Playlist -> R.drawable.ic_lucide_list_music
            PlaceholderKind.Station -> R.drawable.ic_lucide_radio
            PlaceholderKind.Collection -> R.drawable.ic_lucide_layers
            PlaceholderKind.Person -> R.drawable.ic_lucide_user
        }
