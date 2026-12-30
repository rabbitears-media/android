package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.Me
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

@Serializable
enum class TitleState {
    Pending,
    WaitingForWifi,
    WaitingForDataSaver,
    WaitingForSpace,
    Downloading,
    OnDevice,
    Failed,
}

/**
 * What one profile asked to keep. A [container] stands: refreshed, it covers what the container
 * holds then. [titles] are the item ids it covers now, after the keep-after-watched policy.
 */
@Serializable
data class DownloadRequest(
    val id: Long,
    val profileId: String,
    val target: DownloadTarget,
    val name: String,
    val container: Boolean,
    val titles: List<String>,
)

@Serializable
data class StoredSubtitle(
    val trackId: String,
    val language: String? = null,
    val title: String? = null,
    val forced: Boolean,
    val file: String,
)

/** The server's claim on a title's file, made as [profileId], the only profile that may use it. */
@Serializable data class Claim(val id: String, val profileId: String)

/**
 * The one copy of a title on this device, whichever requests and profiles cover it. [file] is the
 * name of the media under the store's directory, set once the transfer starts. [claim] is held from
 * when the title is claimed until it is fetched, fails or goes.
 */
@Serializable
data class StoredTitle(
    val itemId: String,
    val kind: DownloadTitle.Kind,
    val libraryId: String,
    val quality: DownloadQuality,
    val editionId: String? = null,
    val runtimeMs: Long? = null,
    val sizeBytes: Long = 0,
    val receivedBytes: Long = 0,
    val state: TitleState = TitleState.Pending,
    val error: String? = null,
    val file: String? = null,
    val etag: String? = null,
    val subtitles: List<StoredSubtitle> = emptyList(),
    val claim: Claim? = null,
)

/**
 * One profile's downloads settings on this device; [keep] is keep-after-watched and [qualities] the
 * quality downloads are kept at, each by library.
 */
@Serializable
data class ProfileDownloadSettings(
    val preferLocal: Boolean = true,
    val keep: Map<String, Boolean> = emptyMap(),
    val dontAskBig: Boolean = false,
    val qualities: Map<String, DownloadQuality> = emptyMap(),
)

/**
 * [keepsWatched] is whether a library no profile set keep-after-watched for keeps watched titles,
 * whatever its kind. A state written before it existed reads false, under which only movies keep.
 */
@Serializable
data class DeviceDownloadSettings(
    val wifiOnly: Boolean = true,
    val keepsWatched: Boolean = false,
)

@Serializable
data class DownloadState(
    val requests: List<DownloadRequest> = emptyList(),
    val titles: Map<String, StoredTitle> = emptyMap(),
    val profiles: Map<String, ProfileDownloadSettings> = emptyMap(),
    val device: DeviceDownloadSettings = DeviceDownloadSettings(),
    /** The signed-in household as last read, for browsing with no server; JSON of a Me. */
    val me: String? = null,
    val nextId: Long = 1,
    /** Claims of titles that went unfetched, for the server to let go of. */
    val releases: List<Claim> = emptyList(),
)

/**
 * This device's downloads under [dir]. A title is stored once and goes, file and all, with the last
 * request covering it. The state is read by [loader], so building the store never waits on the
 * disk; the first reader of [state] waits for it. [writer] writes the whole state off the caller's
 * thread, replacing the last whole file. A change reaches the file within [debounceMs], sharing one
 * write with those made meanwhile, unless it is urgent, which writes at once: a process killed in
 * between loses at most the debounced changes (a title's moves between waiting, downloading and
 * failed, which the next run redoes, and the release of a claim, which is let go of again), while a
 * request, a setting, a claim and a title landing on the device are written when they happen.
 * [free] is the bytes the disk under [dir] can give, which only the system knows: unlimited unless
 * told.
 */
class DownloadStore(
    val dir: File,
    private val free: () -> Long = { Long.MAX_VALUE },
    private val writer: Executor = WRITER,
    loader: Executor = LOADER,
    private val debounceMs: Long = DEBOUNCE_MS,
) {
    private val stateFile = File(dir, "state.json")
    private val dirty = AtomicBoolean()
    private val loaded = CountDownLatch(1)

    /** What [loader] read, kept apart for a reader whose snapshot began before it was set. */
    @Volatile private var first: DownloadState? = null
    private var current by mutableStateOf<DownloadState?>(null)
    private var due: ScheduledFuture<*>? = null

    val state: DownloadState
        get() =
            current
                ?: run {
                    loaded.await()
                    first!!
                }

    /**
     * The bytes received so far of the titles being fetched, apart from [state] so that a report of
     * progress recomposes only what shows it, and is not written. A resume reads the partial file.
     */
    var inFlight by mutableStateOf<Map<String, Long>>(emptyMap())
        private set

    init {
        loader.execute(::load)
    }

    private fun load() {
        val text = runCatching { stateFile.readText() }.getOrNull()
        val read = text?.let {
            runCatching { json.decodeFromString(DownloadState.serializer(), it) }.getOrNull()
        }
        val fixed = resumed(read ?: DownloadState(device = FRESH_DEVICE))
        first = fixed
        current = fixed
        loaded.countDown()
        // What no release reads goes: the metadata folder, and stale fields by writing over them.
        if (File(dir, "meta").exists()) writer.execute { File(dir, "meta").deleteRecursively() }
        if (text != null && json.encodeToString(DownloadState.serializer(), fixed) != text)
            persist(urgent = true)
    }

    /**
     * Made once per process, before any transfer, so a title still Downloading was cut off by the
     * process dying; it goes back to Pending to resume from its partial file.
     */
    private fun resumed(s: DownloadState) =
        s.copy(
            titles =
                s.titles.mapValues { (_, t) ->
                    if (t.state == TitleState.Downloading) t.copy(state = TitleState.Pending) else t
                },
        )

    /**
     * Applies [change] and writes the result; titles left uncovered are deleted with it, after the
     * write that no longer lists them, and their claims are kept to be let go of. A change that
     * leaves the state as it was writes nothing.
     */
    @Synchronized
    private fun update(urgent: Boolean = false, change: (DownloadState) -> DownloadState) {
        val before = state
        val after =
            change(before).let { s ->
                val covered = s.requests.flatMap { it.titles }.toSet()
                val (kept, uncovered) = s.titles.values.partition { it.itemId in covered }
                s.copy(
                    titles = kept.associateBy { it.itemId },
                    releases = s.releases + uncovered.mapNotNull { it.claim },
                )
            }
        if (after == before) return
        current = after
        if (inFlight.isNotEmpty())
            inFlight = inFlight.filterKeys { after.titles[it]?.state == TitleState.Downloading }
        val gone = (before.titles.keys - after.titles.keys).map { before.titles.getValue(it) }
        persist(urgent || gone.isNotEmpty())
        if (gone.isNotEmpty()) writer.execute { gone.forEach(::deleteFiles) }
    }

    /** Writes the latest state: at once when [urgent], else within [debounceMs]. */
    @Synchronized
    private fun persist(urgent: Boolean) {
        if (urgent) {
            due?.cancel(false)
            due = null
            write()
        } else if (due == null)
            due =
                TIMER.schedule(
                    {
                        synchronized(this) {
                            due = null
                            write()
                        }
                    },
                    debounceMs,
                    TimeUnit.MILLISECONDS,
                )
    }

    private fun write() {
        if (dirty.compareAndSet(false, true))
            writer.execute {
                dirty.set(false)
                // A write that fails leaves the last whole file, and the next change writes again.
                runCatching {
                    dir.mkdirs()
                    val tmp = File(dir, "state.json.tmp")
                    tmp.writeText(json.encodeToString(DownloadState.serializer(), state))
                    tmp.renameTo(stateFile)
                }
            }
    }

    /** Starts the write of what a debounced change left unwritten, without waiting for it. */
    @Synchronized
    fun save() {
        if (due != null) persist(urgent = true)
    }

    /** Waits for the changes made so far to be on disk. */
    fun flush() {
        save()
        val done = CountDownLatch(1)
        writer.execute { done.countDown() }
        done.await()
    }

    /** Whether a title waits or is being fetched, or a claim waits to be let go of. */
    val hasWork: Boolean
        get() =
            state.releases.isNotEmpty() ||
                state.titles.values.any {
                    it.state in WAITING || it.state == TitleState.Downloading
                }

    /** What the downloads notification shows; it is posted again only when this changes. */
    data class Notice(val waiting: Int, val percent: Int?)

    fun notice(): Notice {
        val titles = state.titles.values
        val current = titles.firstOrNull { it.state == TitleState.Downloading }
        return Notice(
            titles.count { it.state in WAITING },
            current?.takeIf { it.sizeBytes > 0 }?.let { (progressOf(it) * PERCENT).toInt() },
        )
    }

    val device: DeviceDownloadSettings
        get() = state.device

    fun settings(profileId: String) = state.profiles[profileId] ?: ProfileDownloadSettings()

    /**
     * The quality [profileId] keeps a library's downloads at; unset, its kind's default; null for a
     * kind this app does not know, which is not downloaded.
     */
    fun quality(profileId: String, libraryId: String, kind: DownloadTitle.Kind): DownloadQuality? =
        settings(profileId).qualities[libraryId]?.takeIf {
            it != DownloadQuality.unknown_default_open_api
        }
            ?: when (kind) {
                DownloadTitle.Kind.movie -> DownloadQuality._1080p
                DownloadTitle.Kind.song -> DownloadQuality.aac256
                DownloadTitle.Kind.episode,
                DownloadTitle.Kind.video -> DownloadQuality._720p
                DownloadTitle.Kind.unknown_default_open_api -> null
            }

    fun setDevice(settings: DeviceDownloadSettings) =
        update(urgent = true) { it.copy(device = settings) }

    fun setSettings(profileId: String, settings: ProfileDownloadSettings) =
        update(urgent = true) { it.copy(profiles = it.profiles + (profileId to settings)) }

    fun requests(profileId: String) = state.requests.filter { it.profileId == profileId }

    fun request(profileId: String, target: DownloadTarget) =
        state.requests.firstOrNull { it.profileId == profileId && it.target == target }

    fun title(itemId: String) = state.titles[itemId]

    fun titles(profileId: String): List<StoredTitle> =
        requests(profileId).flatMap { it.titles }.distinct().mapNotNull { state.titles[it] }

    /** The profile's copy of the title, when it is on the device. */
    fun onDevice(profileId: String, itemId: String): StoredTitle? =
        state.titles[itemId]?.takeIf {
            it.state == TitleState.OnDevice && requests(profileId).any { r -> itemId in r.titles }
        }

    /** The quality of the copy of [itemId] the profile has on the device. */
    fun qualityOf(profileId: String, itemId: String): DownloadQuality? =
        onDevice(profileId, itemId)?.quality

    /**
     * For the artwork badge: a title the profile has on the device, or the profile's request for
     * exactly [target] with every one of its titles on the device.
     */
    fun badged(profileId: String, target: DownloadTarget): Boolean {
        if (target.itemId?.let { onDevice(profileId, it) } != null) return true
        val titles = request(profileId, target)?.titles.orEmpty()
        return titles.isNotEmpty() && titles.all { state.titles[it]?.state == TitleState.OnDevice }
    }

    /** Whether a library's watched titles stay; music always does. */
    fun keeps(profileId: String, libraryId: String, kind: DownloadTitle.Kind): Boolean =
        kind == DownloadTitle.Kind.song ||
            settings(profileId).keep[libraryId]
                ?: (device.keepsWatched || kind == DownloadTitle.Kind.movie)

    /** Whether a request of [count] titles taking [bytes] more is asked about first. */
    fun isBig(profileId: String, count: Int, bytes: Long): Boolean =
        !settings(profileId).dontAskBig && (count > BIG_COUNT || bytes * BIG_SHARE_DIVISOR > disk())

    /** What of [resolved] a request keeps: a container leaves out what its policy removes. */
    fun kept(profileId: String, container: Boolean, resolved: List<DownloadTitle>) =
        resolved.filter {
            it.kind != DownloadTitle.Kind.unknown_default_open_api &&
                it.available &&
                !(container && it.watched && !keeps(profileId, it.libraryId, it.kind))
        }

    fun newBytes(titles: List<DownloadTitle>) =
        titles.filter { it.itemId !in state.titles }.sumOf { it.sizeBytes ?: 0 }

    /**
     * Files the request, or replaces the titles of the profile's request for the same target, with
     * what [resolved] holds now. Titles not yet stored wait as pending.
     */
    fun put(
        profileId: String,
        target: DownloadTarget,
        name: String,
        resolved: List<DownloadTitle>,
    ): DownloadRequest {
        var made: DownloadRequest? = null
        update(urgent = true) { s ->
            val existing =
                s.requests.firstOrNull { it.profileId == profileId && it.target == target }
            val container = target.itemId == null || resolved.none { it.itemId == target.itemId }
            val keep = kept(profileId, container, resolved)
            val request =
                existing?.copy(titles = keep.map { it.itemId }, container = container)
                    ?: DownloadRequest(
                        s.nextId,
                        profileId,
                        target,
                        name,
                        container,
                        keep.map { it.itemId },
                    )
            made = request
            val added =
                keep
                    .filter { it.itemId !in s.titles }
                    .mapNotNull { title -> stored(profileId, title)?.let { title.itemId to it } }
                    .toMap()
            s.copy(
                requests =
                    if (existing == null) s.requests + request
                    else s.requests.map { if (it.id == existing.id) request else it },
                titles = s.titles + added,
                nextId = if (existing == null) s.nextId + 1 else s.nextId,
            )
        }
        return made!!
    }

    fun remove(requestId: Long) =
        update(urgent = true) { s -> s.copy(requests = s.requests.filter { it.id != requestId }) }

    /** Takes titles the profile may no longer see out of every request of its. */
    fun drop(profileId: String, itemIds: Collection<String>) =
        update(urgent = true) { s ->
            val gone = itemIds.toSet()
            s.copy(
                requests =
                    s.requests.map {
                        if (it.profileId == profileId) it.copy(titles = it.titles - gone) else it
                    },
            )
        }

    /**
     * Deletes everything, as on sign-out or a revoked device; the device's settings stay unless
     * [settings] resets them too. The files go on the writer, after the emptied state is on disk,
     * so nothing may bring the old state back once they are gone.
     */
    fun wipe(settings: Boolean = false) {
        update(urgent = true) { DownloadState(device = if (settings) FRESH_DEVICE else it.device) }
        writer.execute {
            dir.listFiles()?.filter { it.isDirectory }?.forEach { it.deleteRecursively() }
        }
    }

    /**
     * Deletes every download, as removing each request would, keeping what each profile and the
     * device chose and the household as last read.
     */
    fun removeAll() = update(urgent = true) { it.copy(requests = emptyList()) }

    /** Deletes what one profile keeps, as when the server no longer knows it. */
    fun wipe(profileId: String) =
        update(urgent = true) { s ->
            s.copy(
                requests = s.requests.filter { it.profileId != profileId },
                profiles = s.profiles - profileId,
            )
        }

    /** [urgent] for a change that must survive the process dying, as a title landing. */
    fun setTitle(itemId: String, urgent: Boolean = false, change: (StoredTitle) -> StoredTitle) =
        update(urgent) { s ->
            val title = s.titles[itemId] ?: return@update s
            s.copy(titles = s.titles + (itemId to change(title)))
        }

    /**
     * Keeps the title's claim. One the title held before, or one for a title gone meanwhile, is
     * kept to be let go of.
     */
    fun claimed(itemId: String, claim: Claim) = claimed(mapOf(itemId to claim))

    /**
     * Keeps the claims of a batch, and the error of each title it refused, as one change; each as
     * [claimed] says. Written at once: a claim lost to a crash is a conversion the server keeps.
     */
    fun claimed(claims: Map<String, Claim>, refused: Map<String, String> = emptyMap()) =
        update(urgent = true) { s ->
            val titles = s.titles.toMutableMap()
            var releases = s.releases
            for ((id, claim) in claims) {
                val title = titles[id]
                if (title == null) releases = releases + claim
                else {
                    titles[id] = title.copy(claim = claim)
                    releases = releases + listOfNotNull(title.claim?.takeIf { it != claim })
                }
            }
            for ((id, error) in refused) titles[id]?.let {
                titles[id] = it.copy(state = TitleState.Failed, error = error)
            }
            s.copy(titles = titles, releases = releases)
        }

    /** The server let go of the claim, or no longer has it. */
    fun released(claim: Claim) = released(listOf(claim))

    fun released(claims: Collection<Claim>) = update { s ->
        val gone = claims.toSet()
        s.copy(
            titles =
                s.titles.mapValues { (_, t) -> if (t.claim in gone) t.copy(claim = null) else t },
            releases = s.releases.filter { it !in gone },
        )
    }

    /**
     * Notes how much of a title has arrived, in [inFlight] only. A new ETag is written at once, as
     * a resume needs it to know the partial file is still the one asked for.
     */
    @Synchronized
    fun progress(itemId: String, receivedBytes: Long, etag: String?) {
        val title = state.titles[itemId] ?: return
        if (title.etag != etag)
            setTitle(itemId, urgent = true) { it.copy(receivedBytes = receivedBytes, etag = etag) }
        inFlight = inFlight + (itemId to receivedBytes)
    }

    /** The share of [title] on the device; for one being fetched, what [inFlight] says. */
    fun progressOf(title: StoredTitle): Double {
        val got =
            if (title.state == TitleState.Downloading) inFlight[title.itemId] ?: title.receivedBytes
            else title.receivedBytes
        return if (title.sizeBytes <= 0) 0.0 else minOf(1.0, got.toDouble() / title.sizeBytes)
    }

    fun setMe(me: String?) = update { it.copy(me = me) }

    /**
     * Deletes what each profile the household no longer has keeps. Only the owner's answer lists
     * pending adults, so only it names every profile the household has.
     */
    fun prune(me: Me) {
        if (me.household?.adultId != me.activeProfileId) return
        val known = state.requests.map { it.profileId } + state.profiles.keys
        (known.toSet() - me.profiles.map { it.id }.toSet()).forEach(::wipe)
    }

    /** Bytes the device holds or has set aside for titles under way. */
    val usedBytes: Long
        get() =
            state.titles.values
                .filter { it.state == TitleState.OnDevice || it.state == TitleState.Downloading }
                .sumOf { maxOf(it.sizeBytes, it.receivedBytes) }

    /** The bytes free on the disk under [dir]. */
    private fun disk(): Long {
        // A disk with no directory yet has none to give.
        dir.mkdirs()
        return free()
    }

    /** Bytes the disk can still give a download, beyond what it leaves free. */
    val freeBytes: Long
        get() = disk() - RESERVE_BYTES

    /**
     * The next title to fetch, in request order. Titles that would fill the disk wait for space and
     * are passed over for one that fits; a failed one waits to be retried, and [skip] names titles
     * to pass over.
     */
    fun next(skip: Set<String> = emptySet()): StoredTitle? {
        var disk = freeBytes
        var found: StoredTitle? = null
        for (title in queue()) {
            if (title.state !in WAITING || title.itemId in skip) continue
            val left = left(title)
            val fits = left <= disk
            if (!fits || found != null) {
                if (!fits && title.state != TitleState.WaitingForSpace)
                    setTitle(title.itemId) { it.copy(state = TitleState.WaitingForSpace) }
                continue
            }
            found = title
            disk -= left
        }
        return found
    }

    /** The waiting titles, in request order, that fit the disk all together. */
    fun fitting(): List<StoredTitle> {
        var disk = freeBytes
        return queue().filter { title ->
            if (title.state !in WAITING) return@filter false
            val left = left(title)
            (left <= disk).also { if (it) disk -= left }
        }
    }

    private fun queue() =
        state.requests.flatMap { it.titles }.distinct().mapNotNull { state.titles[it] }

    /** The bytes a title still needs on the disk; a partial file already holds its own. */
    private fun left(title: StoredTitle): Long {
        val have = title.file?.let { media("$it.part").length() } ?: 0
        return maxOf(0, title.sizeBytes - have)
    }

    /**
     * Marks every title waiting to start, or waiting on the network, as [waiting]: for Wi-Fi, for
     * Data Saver, or Pending once nothing holds it back.
     */
    fun awaitNetwork(waiting: TitleState) = update { s ->
        s.copy(
            titles =
                s.titles.mapValues { (_, t) ->
                    if (t.state in NETWORK) t.copy(state = waiting) else t
                },
        )
    }

    /** Back to pending after a failure, each of the failed [itemIds], in one change. */
    fun retry(itemIds: Collection<String>) =
        update(urgent = true) { s ->
            val ids = itemIds.toSet()
            s.copy(
                titles =
                    s.titles.mapValues { (id, t) ->
                        if (id in ids && t.state == TitleState.Failed)
                            t.copy(state = TitleState.Pending, error = null)
                        else t
                    },
            )
        }

    /**
     * A title the profile finished playing from the device leaves each container of a library that
     * does not keep watched titles.
     */
    fun finished(profileId: String, itemId: String) =
        update(urgent = true) { s -> s.copy(requests = policed(s, profileId, itemId, true)) }

    private fun policed(s: DownloadState, profileId: String, itemId: String, watched: Boolean) =
        if (!watched) s.requests
        else {
            val title = s.titles[itemId]
            if (title == null || keeps(profileId, title.libraryId, title.kind)) s.requests
            else
                s.requests.map {
                    if (it.profileId == profileId && it.container)
                        it.copy(titles = it.titles - itemId)
                    else it
                }
        }

    private fun stored(profileId: String, title: DownloadTitle): StoredTitle? =
        StoredTitle(
            title.itemId,
            title.kind,
            title.libraryId,
            title.quality?.takeIf { it != DownloadQuality.unknown_default_open_api }
                ?: quality(profileId, title.libraryId, title.kind)
                ?: return null,
            title.editionId,
            title.runtimeMs,
            title.sizeBytes ?: 0,
        )

    fun media(name: String) = File(dir, "media/$name")

    /** Where the image at the server path is kept, for a download shown offline. */
    fun art(path: String) = File(dir, "art/" + path.trim('/').replace(Regex("[^A-Za-z0-9]+"), "-"))

    private fun deleteFiles(title: StoredTitle) {
        title.file?.let {
            media(it).delete()
            media("$it.part").delete()
        }
        title.subtitles.forEach { media(it.file).delete() }
    }

    companion object {
        /** A device that chose nothing, which keeps watched downloads. */
        private val FRESH_DEVICE = DeviceDownloadSettings(keepsWatched = true)

        /** What a download leaves free on the disk, for the system and the phone's other uses. */
        const val RESERVE_BYTES = 2L * 1024 * 1024 * 1024
        const val BIG_COUNT = 50
        const val DEBOUNCE_MS = 2_000L
        private const val PERCENT = 100
        /** A request is a lot past a fifth of the disk's free bytes. */
        const val BIG_SHARE_DIVISOR = 5
        private val NETWORK =
            setOf(TitleState.Pending, TitleState.WaitingForWifi, TitleState.WaitingForDataSaver)
        val WAITING = NETWORK + TitleState.WaitingForSpace
        val json = Serializer.kotlinxSerializationJson

        /**
         * A Me this device kept. One kept before server 0.58.0 made requests and gravatar required
         * lacks both, and one kept before 0.60.0 lacks skipSegments; each reads as false until the
         * server answers.
         */
        fun decodeMe(text: String): Me {
            val kept = json.parseToJsonElement(text).jsonObject
            val before =
                mapOf(
                    "requests" to JsonPrimitive(false),
                    "gravatar" to JsonPrimitive(false),
                    "skipSegments" to JsonPrimitive(false),
                )
            return json.decodeFromJsonElement(Me.serializer(), JsonObject(before + kept))
        }

        /** One thread for every store's writes, which wait their turn. */
        private val WRITER = Executors.newSingleThreadExecutor {
            Thread(it, "downloads-state").apply { isDaemon = true }
        }

        /** Waits out each debounced change, then hands its write to the writer. */
        private val TIMER = Executors.newSingleThreadScheduledExecutor {
            Thread(it, "downloads-debounce").apply { isDaemon = true }
        }

        private val LOADER = Executor {
            Thread(it, "downloads-load").apply { isDaemon = true }.start()
        }
    }
}
