package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * This device's copy of what the server lets its household see: a SQLite file the server builds and
 * sends whole, replaced whole by the next snapshot. The actions not yet sent live in a file apart,
 * attached to every connection as `queue`, so they outlive each replacement.
 *
 * Every connection is used by one thread at a time: the engine is built without SQLite's own
 * locking, so the writer is held under [writing] and each reader is lent out by its pool.
 *
 * [ReplicaPeople] keeps each table that names a person behind a view that shows [profile] only the
 * people account_visible lets it see.
 */
class Replica(val directory: File) {
    /** What a view reads again when its tables change. */
    enum class Group {
        Library,

        /**
         * The files, tracks and chapters behind the titles, which only a title's own page shows.
         */
        Files,
        Watched,
        Playlists,
        Stations,
        Household,
        Favorites,
        Progress,
    }

    sealed class Failure(message: String) : Exception(message) {
        /** No replica yet; one comes with a snapshot. */
        data object Empty : Failure("There is no replica yet.")

        data object Damaged : Failure("The replica is damaged.")

        /** A sync schema this build does not read. */
        data class Unsupported(val schema: Long) : Failure("Sync schema $schema is not read here.")
    }

    /**
     * What a write changed: rows by table and primary key, each key's parts in key order with an id
     * as its canonical string, or everything.
     */
    sealed interface Changed {
        data object Everything : Changed

        data class Rows(val keys: Map<String, Set<List<Any>>>) : Changed

        companion object {
            val NONE = Rows(emptyMap())
        }
    }

    /** What a write's body returns: its result, and what it changed, which every write states. */
    class Written<out T>(val value: T, val changed: Changed)

    /**
     * A committed change to [group]: every row when [rows] is null, else these rows by table. A
     * [clock] one is only the passing of time, as [elapsed] says.
     */
    data class Change(
        val group: Group,
        val rows: Map<String, Set<List<Any>>>? = null,
        val clock: Boolean = false,
    )

    /** Each change once committed, and every group on each new or reopened replica. */
    val changes: SharedFlow<Change>
        get() = changed

    private val changed = MutableSharedFlow<Change>(extraBufferCapacity = Channel.UNLIMITED)

    /**
     * What [group] shows changed with the clock, as a program starting, though nothing was
     * committed.
     */
    fun elapsed(group: Group) {
        changed.tryEmit(Change(group, clock = true))
    }

    private fun emit(report: Changed) {
        when (report) {
            Changed.Everything -> Group.entries.forEach { changed.tryEmit(Change(it)) }
            is Changed.Rows ->
                for ((group, tables) in GROUPS) {
                    val rows =
                        report.keys.filter { (table, keys) -> table in tables && keys.isNotEmpty() }
                    if (rows.isNotEmpty()) changed.tryEmit(Change(group, rows))
                }
        }
    }

    private val writing = Mutex()
    private val lock = Any()
    private var store: Store? = null

    /**
     * The active profile's id, whom the people views show; null at Who's watching, where they show
     * only the household's own profiles. A read or write begun after it is set sees it, and another
     * one changes every row of the groups those views are in.
     */
    @Volatile
    var profile: String? = null
        set(value) {
            if (field == value) return
            field = value
            for ((group, tables) in GROUPS) if (tables.any { it in ReplicaPeople.filters })
                changed.tryEmit(Change(group))
        }

    /** The queue was damaged at open and replaced by an empty one. */
    @Volatile
    var lostActions = false
        private set

    /**
     * Why the replica `current` named failed to open at the last open, when it did; it was deleted.
     */
    @Volatile
    var unopened: String? = null
        private set

    private val pointer
        get() = File(directory, POINTER)

    private val queueFile
        get() = File(directory, QUEUE)

    val isEmpty: Boolean
        get() = synchronized(lock) { store == null }

    /** A file to download a snapshot into; one left behind is deleted at the next open. */
    fun partFile() = File(directory, "${UUID.randomUUID()}.part")

    /**
     * Opens the replica `current` names. Every other file but the queue is deleted, and so is a
     * replica that is missing, unreadable or fails its check, leaving the store empty until a
     * snapshot.
     */
    suspend fun open() =
        withContext(Dispatchers.IO) {
            directory.mkdirs()
            var lost = false
            try {
                openQueue()
            } catch (e: Exception) {
                if (!isCorrupt(e)) throw e
                remove { it.startsWith(QUEUE) }
                openQueue()
                lost = true
            }
            val named = runCatching { pointer.readText() }.getOrNull()
            var failure: Exception? = null
            val opened = named?.let {
                try {
                    checkedStore(it)
                } catch (e: Exception) {
                    failure = e
                    null
                }
            }
            val name = opened?.name
            val kept = listOfNotNull(QUEUE, name)
            remove { file -> kept.none(file::startsWith) && (name == null || file != POINTER) }
            install(opened)
            lostActions = lost
            unopened = failure?.toString()
            if (opened != null) emit(Changed.Everything)
        }

    /**
     * Closes and deletes a replica that lacks a table or view of [shipped] but the [RETIRED], or a
     * column of one, keeping the queue, so the store is empty until a snapshot; a view that no
     * longer prepares counts as lacking. True when it did. For between [open] and the first read.
     */
    suspend fun dropOutdated(): Boolean {
        if (isEmpty) return false
        val holds = suspendRunCatching {
            read(views = false) { db ->
                (shipped - RETIRED).all { (name, columns) ->
                    val held =
                        db.rows("SELECT name FROM pragma_table_info(?, 'main')", name) {
                            it.getText(0)
                        }
                    held.containsAll(columns)
                }
            }
        }
            .getOrNull()
        if (holds == true) return false
        withContext(Dispatchers.IO) {
            install(null)?.let { old -> remove { it.startsWith(old) } }
            pointer.delete()
        }
        emit(Changed.Everything)
        return true
    }

    /**
     * Makes the snapshot at [file] current once it passes its check and [prepare] has run inside
     * it; the file is taken either way. A snapshot that fails leaves the current replica as it was.
     */
    suspend fun adopt(file: File, prepare: (SQLiteConnection) -> Unit = {}) =
        // Begun, it runs to its end: a cancel between the rename and the install would leave a
        // file no store reads, and connections no one closes.
        withContext(Dispatchers.IO + NonCancellable) {
            try {
                val version = driver.open(file.path, SQLITE_OPEN_READONLY).use(::check)
                driver.open(file.path).use { db ->
                    db.transaction {
                        db.execute(
                            "CREATE TABLE sync_state (version INTEGER NOT NULL, cursor TEXT)",
                        )
                        db.execute("INSERT INTO sync_state VALUES (?, NULL)", version)
                        ReplicaSegments.install(db)
                        ReplicaPeople.install(db)
                        ReplicaShown.install(db)
                        prepare(db)
                    }
                }
                directory.mkdirs()
                openQueue()
                // Unique, so a snapshot at the current version never lands on the open file.
                val name = "replica-$version-${UUID.randomUUID()}.sqlite"
                Files.move(file.toPath(), File(directory, name).toPath())
                var made: Store? = null
                try {
                    made = store(name)
                    // The rename and this write are the commit: a crash before it keeps the old
                    // replica.
                    val written = File(directory, "$POINTER.${UUID.randomUUID()}")
                    written.writeText(name)
                    Files.move(
                        written.toPath(),
                        pointer.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (e: Exception) {
                    made?.let { close(it) }
                    remove { it.startsWith(name) }
                    throw e
                }
                install(made)?.let { old -> remove { it.startsWith(old) } }
                emit(Changed.Everything)
            } finally {
                file.delete()
            }
        }

    /**
     * Off the caller's thread. A read that meets a swap runs again on the new replica. A read of
     * tables alone, [views] false, leaves the profile the views show as it is.
     */
    suspend fun <T> read(views: Boolean = true, body: (SQLiteConnection) -> T): T =
        withContext(Dispatchers.IO) {
            val (current, db) = lend(views)
            val read =
                try {
                    runCatching { db.transaction("BEGIN") { body(db) } }
                } finally {
                    current.readers.trySend(db)
                }
            // After the reader is back, which closing the store waits for.
            read.onFailure { if (isCorrupt(it)) drop(current) }.getOrThrow()
        }

    /**
     * A reader of the current replica, whose views show [profile]; a pool closed by a swap lends
     * none, so the next is asked.
     */
    private suspend fun lend(views: Boolean): Pair<Store, SQLiteConnection> {
        while (true) {
            val current = current()
            val wanted = profile
            // Before a reader is taken: a swap closes the writer only once every reader is back.
            if (views && current.shown != wanted) {
                writing.withLock { withContext(NonCancellable) { show(current, wanted) } }
                continue
            }
            try {
                return current to current.readers.receive()
            } catch (e: ClosedReceiveChannelException) {
                continue
            }
        }
    }

    /**
     * Writes [wanted] as the profile [store]'s views show, under [writing]; a store a swap already
     * replaced is left alone.
     */
    private fun show(store: Store, wanted: String?) {
        if (store.shown == wanted || synchronized(lock) { this.store } !== store) return
        val id = wanted?.let { Uid.bytes(it) ?: throw IllegalArgumentException("A profile id $it") }
        store.writer.transaction { ReplicaPeople.show(store.writer, id) }
        store.shown = wanted
    }

    /**
     * The one writer, for applying the server's changes and this device's actions alike; [body]
     * runs in one `BEGIN IMMEDIATE` transaction, rolled back when it throws. What it reports
     * changed is emitted once committed, and nothing when it throws.
     */
    suspend fun <T> write(body: (SQLiteConnection) -> Written<T>): T {
        var current: Store? = null
        try {
            return writing.withLock {
                withContext(Dispatchers.IO) {
                    val store = current().also { current = it }
                    val db = store.writer
                    show(store, profile)
                    val written = db.transaction { body(db) }
                    emit(written.changed)
                    written.value
                }
            }
        } catch (e: Exception) {
            // After the lock is released, which closing the store takes.
            current?.takeIf { isCorrupt(e) }?.let { drop(it) }
            throw e
        }
    }

    /**
     * A value kept in the queue's `meta` by key, which outlives every snapshot, for reading before
     * there is one; null when none or unreadable.
     */
    fun kept(key: String): ByteArray? = runCatching {
        driver.open(queueFile.path, SQLITE_OPEN_READONLY).use { db ->
            db.execute("PRAGMA busy_timeout = $BUSY_MS")
            db.rows("SELECT value FROM meta WHERE key = ?", key) { it.getBlob(0) }.firstOrNull()
        }
    }
        .getOrNull()

    /** Best effort, once opened; whether it was written. */
    fun keep(value: ByteArray, key: String): Boolean = runCatching {
        driver.open(queueFile.path).use { db ->
            db.execute("PRAGMA busy_timeout = $BUSY_MS")
            db.execute(
                "INSERT INTO meta VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value",
                key,
                value,
            )
        }
    }
        .isSuccess

    /**
     * What the replica holds: its sync schema and version, none while empty, and the directory's
     * bytes.
     */
    data class Stats(val schema: Long?, val version: Long?, val bytes: Long)

    suspend fun stats(): Stats =
        withContext(Dispatchers.IO) {
            val bytes = directory.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
            val held =
                if (isEmpty) null
                else
                    suspendRunCatching {
                        read { db ->
                            db.rows(
                                    "SELECT schema, COALESCE((SELECT version FROM sync_state), " +
                                        "version) FROM replica_meta",
                                ) {
                                    it.getLong(0) to it.getLong(1)
                                }
                                .firstOrNull()
                        }
                    }
                        .getOrNull()
            Stats(held?.first, held?.second, bytes)
        }

    /** Signed out, or on another server: the replica and the unsent actions go. */
    suspend fun wipe() {
        close()
        withContext(Dispatchers.IO) { directory.deleteRecursively() }
    }

    /**
     * Lets go of the files, keeping them, for another [Replica] to open; this one reads as empty.
     */
    suspend fun close() {
        install(null)
    }

    private fun current(): Store = synchronized(lock) { store } ?: throw Failure.Empty

    /**
     * Makes [new] current and closes the one it replaces once the reads and the write in flight on
     * it end. Returns the replaced file's name.
     */
    private suspend fun install(new: Store?): String? {
        val old = synchronized(lock) { store.also { store = new } } ?: return null
        close(old)
        return old.name
    }

    /**
     * Deletes [corrupt] when it is still the current replica and a read or write met damage in it,
     * leaving the store empty until the next snapshot, and the queue as it was.
     */
    private suspend fun drop(corrupt: Store) {
        val old = synchronized(lock) { corrupt.takeIf { store === it }?.also { store = null } }
        if (old == null) return
        close(old)
        withContext(Dispatchers.IO) {
            remove { it.startsWith(old.name) }
            pointer.delete()
        }
        emit(Changed.Everything)
    }

    private suspend fun close(old: Store) {
        writing.withLock { old.writer.close() }
        repeat(READERS) { old.readers.receive().close() }
        old.readers.close()
    }

    private fun checkedStore(name: String): Store {
        if (!File(directory, name).exists()) throw Failure.Empty
        val opened = store(name)
        try {
            check(opened.writer, thorough = false)
            checkApplied(opened.writer)
        } catch (e: Exception) {
            runCatching { opened.writer.close() }
            repeat(READERS) { opened.readers.tryReceive().getOrNull()?.close() }
            throw e
        }
        return opened
    }

    /** The writer and the readers of the replica file [name], each with the queue attached. */
    private fun store(name: String): Store {
        val path = File(directory, name).path
        val writer = connect(path)
        try {
            writer.rows("PRAGMA journal_mode = WAL") {}
            // A replica adopted before its people were filtered moves them now, one of an older
            // server adopted before it was read through the shown names gets them now, and one
            // whose search index predates its keys is indexed again.
            writer.transaction {
                ReplicaPeople.install(writer)
                ReplicaShown.install(writer)
                ReplicaSearch.install(writer)
            }
        } catch (e: Exception) {
            writer.close()
            throw e
        }
        // The views already show whom the file last named, so the first read writes nothing.
        val shown =
            writer
                .rows("SELECT id FROM ${ReplicaPeople.ACTIVE_TABLE}") { Uid.text(it.getBlob(0)) }
                .firstOrNull()
        val readers = Channel<SQLiteConnection>(READERS)
        repeat(READERS) {
            val reader = connect(path)
            try {
                reader.execute("PRAGMA query_only = ON")
            } catch (e: Exception) {
                reader.close()
                throw e
            }
            readers.trySend(reader)
        }
        return Store(name, writer, readers, shown)
    }

    private fun connect(path: String): SQLiteConnection =
        driver.open(path).also { db ->
            try {
                // The projection leaves out rows that the rows it carries point at.
                db.execute("PRAGMA foreign_keys = OFF")
                // Every connection to the queue waits out another's write.
                db.execute("PRAGMA busy_timeout = $BUSY_MS")
                db.execute("ATTACH DATABASE ? AS queue", queueFile.path)
                db.execute("PRAGMA main.journal_size_limit = $WAL_LIMIT")
                db.execute("PRAGMA queue.journal_size_limit = $WAL_LIMIT")
            } catch (e: Exception) {
                db.close()
                throw e
            }
        }

    /** Creates the queue's tables where missing; throws when the file is damaged. */
    private fun openQueue() {
        driver.open(queueFile.path).use { db ->
            db.execute("PRAGMA busy_timeout = $BUSY_MS")
            db.rows("PRAGMA journal_mode = WAL") {}
            db.execute("PRAGMA journal_size_limit = $WAL_LIMIT")
            db.transaction {
                if (db.rows("PRAGMA quick_check") { it.getText(0) }.firstOrNull() != "ok")
                    throw Failure.Damaged
                // A queue of integer profile ids holds actions no server replays: they go.
                val profile =
                    db.rows(
                            "SELECT type FROM pragma_table_info('action') WHERE name = 'profile_id'",
                        ) {
                            it.getText(0)
                        }
                        .firstOrNull()
                if (profile != null && profile != "BLOB") {
                    db.execute("DROP TABLE IF EXISTS action")
                    db.execute("DROP TABLE IF EXISTS action_touch")
                }
                QUEUE_SCHEMA.forEach(db::execute)
            }
        }
    }

    private fun remove(doomed: (String) -> Boolean) {
        directory.listFiles().orEmpty().filter { doomed(it.name) }.forEach { it.delete() }
    }

    private class Store(
        val name: String,
        val writer: SQLiteConnection,
        val readers: Channel<SQLiteConnection>,
        /** The profile its views show, as last written; null for none. */
        @Volatile var shown: String?,
    )

    companion object {
        /** The sync schemas this build reads. */
        val SCHEMAS = 1L..1L

        /**
         * The replica's tables by the group a change to them names; a table the replica lacks is
         * passed over.
         */
        val GROUPS: Map<Group, List<String>> =
            mapOf(
                Group.Library to
                    listOf(
                        "library",
                        "item",
                        "item_metadata",
                        "shown_metadata",
                        "shown_genre",
                        "shown_keyword",
                        "item_genre",
                        "genre",
                        "person",
                        "credit",
                        "item_keyword",
                        "edition",
                        "edition_file",
                        "media_file",
                        "occasion",
                        "occasion_keyword",
                        "occasion_item",
                        "occasion_exclusion",
                        "occasion_phrase",
                        "server_info",
                        "collection",
                        "collection_movie",
                        "account_allow",
                        "holiday",
                        "holiday_date",
                        "holiday_color",
                        "smart_list",
                    ),
                Group.Files to listOf("track", "chapter"),
                Group.Watched to listOf("watch_state"),
                Group.Playlists to
                    listOf(
                        "playlist",
                        "playlist_entry",
                        "playlist_share",
                        "playlist_household_share",
                        "cover",
                        "smart_list",
                    ),
                Group.Stations to
                    listOf(
                        "station",
                        "station_day",
                        "station_time",
                        "station_program",
                        "station_loop",
                        "cover",
                    ),
                Group.Household to
                    listOf(
                        "household",
                        "account",
                        "home_row",
                        "account_card",
                        "household_member",
                        "adult_link",
                        "profile_offer",
                        "friendship",
                        "friend_card",
                        "friend_request",
                        "friend_request_in",
                        "friend_request_decline",
                        "profile_offer_in",
                        "profile_offer_decline",
                    ),
                Group.Favorites to listOf("favorite", "favorite_playlist", "favorite_collection"),
                Group.Progress to listOf("playlist_progress", "collection_progress"),
            )

        /** A row's key parts as a change reports them: an id as its canonical string. */
        fun key(parts: List<Any?>): List<Any> = parts.map {
            when (it) {
                null -> throw IllegalArgumentException("A key part is never null.")
                is ByteArray -> Uid.text(it)
                else -> it
            }
        }

        /** The tables and views of [SHIPPED_SCHEMA] by name, each with its columns. */
        val shipped: Map<String, Set<String>> =
            SHIPPED_SCHEMA.lines()
                .filter { it.isNotBlank() }
                .associate { line ->
                    val words = line.trim().split(" ")
                    words.first() to words.drop(1).toSet()
                }

        /**
         * What a server may ship as a table, as a view or not at all, by its version, and the kit
         * never reads; a change page's rows for it are passed over.
         */
        val RETIRED = setOf("shown_credit")

        /**
         * Foreign keys are off on every connection, so an action's touched keys are deleted with it
         * by hand. `at` is a UTC instant in Unix milliseconds; key parts keep the type each was
         * stored with.
         */
        private val QUEUE_SCHEMA =
            listOf(
                "CREATE TABLE IF NOT EXISTS action (seq INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "uuid TEXT NOT NULL UNIQUE, operation_id TEXT NOT NULL, method TEXT NOT NULL, " +
                    "path TEXT NOT NULL, body BLOB, profile_id BLOB NOT NULL, at INTEGER NOT NULL)",
                "CREATE TABLE IF NOT EXISTS action_touch (action INTEGER NOT NULL, " +
                    "table_name TEXT NOT NULL, key1 NOT NULL, key2, key3)",
                "CREATE INDEX IF NOT EXISTS action_touch_action ON action_touch(action)",
                "CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value)",
            )

        /**
         * The replica's record of the last action applied to it, written in the action's
         * transaction. The replica and the queue commit apart, so a crash can keep a change whose
         * action the queue lost; such a replica fails its check at open, for a fresh snapshot. An
         * action kept without its change is sent, and catch-up brings the change.
         */
        const val APPLIED_TABLE = "action_applied"

        private const val POINTER = "current"
        private const val QUEUE = "queue.sqlite"
        private const val READERS = 4
        private const val BUSY_MS = 2_000

        /**
         * The bytes a write-ahead log is cut back to once checkpointed; it never shrinks without.
         */
        private const val WAL_LIMIT = 4 shl 20

        /** SQLITE_CORRUPT and SQLITE_NOTADB, as the driver's message names them. */
        private val CORRUPT = setOf(11, 26)

        private val driver = BundledSQLiteDriver()

        /**
         * The replica's version, when it is sound and in a schema this build reads. Only a
         * [thorough] check reads every page, which grows with the library: a snapshot gets it, an
         * open replica does not, and one a read finds damaged is dropped.
         */
        private fun check(db: SQLiteConnection, thorough: Boolean = true): Long {
            val sound =
                !thorough ||
                    db.rows("PRAGMA main.quick_check") { it.getText(0) }.firstOrNull() == "ok"
            val meta =
                db.rows(
                        "SELECT schema, version FROM replica_meta WHERE typeof(schema) = 'integer' " +
                            "AND typeof(version) = 'integer' AND typeof(household_id) = 'blob'",
                    ) {
                        it.getLong(0) to it.getLong(1)
                    }
                    .firstOrNull()
            if (!sound || meta == null) throw Failure.Damaged
            if (meta.first !in SCHEMAS) throw Failure.Unsupported(meta.first)
            return meta.second
        }

        /**
         * Seqs are never reused, so a replica that applied one past the last the queue issued holds
         * a change the queue lost.
         */
        private fun checkApplied(db: SQLiteConnection) {
            val table = APPLIED_TABLE
            val exists =
                db.rows(
                    "SELECT 1 FROM main.sqlite_schema WHERE type = 'table' AND name = ?",
                    table,
                ) {}
            if (exists.isEmpty()) return
            val applied =
                db.rows("SELECT max(seq) FROM main.$table") {
                    if (it.isNull(0)) 0 else it.getLong(0)
                }
            val issued =
                db.rows("SELECT seq FROM queue.sqlite_sequence WHERE name = 'action'") {
                    it.getLong(0)
                }
            if (applied.single() > (issued.firstOrNull() ?: 0)) throw Failure.Damaged
        }

        private fun isCorrupt(e: Throwable): Boolean =
            e is Failure.Damaged ||
                Regex("Error code: (\\d+)")
                    .find(e.message.orEmpty())
                    ?.groupValues
                    ?.get(1)
                    ?.toInt()
                    ?.let { it and 0xff in CORRUPT } == true
    }
}

/** Ids are stored as their 16 bytes and sent as their canonical strings. */
internal object Uid {
    /**
     * Only the spec's pattern: lowercase hex, dashes at 8, 13, 18 and 23, version 7, variant 10xx.
     */
    fun bytes(text: String): ByteArray? {
        if (text.length != 36) return null
        for ((i, c) in text.withIndex()) {
            val ok =
                when (i) {
                    8,
                    13,
                    18,
                    23 -> c == '-'
                    14 -> c == '7'
                    19 -> c in "89ab"
                    else -> c in "0123456789abcdef"
                }
            if (!ok) return null
        }
        val id = UUID.fromString(text)
        return ByteBuffer.allocate(16)
            .putLong(id.mostSignificantBits)
            .putLong(id.leastSignificantBits)
            .array()
    }

    fun text(bytes: ByteArray): String {
        val buffer = ByteBuffer.wrap(bytes)
        return UUID(buffer.getLong(), buffer.getLong()).toString()
    }
}

/** Binds [args] in order: null, a ByteArray, a Long or Int, a Double, a String or a Boolean. */
internal fun SQLiteStatement.bindAll(args: List<Any?>) {
    args.forEachIndexed { i, value ->
        when (value) {
            null -> bindNull(i + 1)
            is ByteArray -> bindBlob(i + 1, value)
            is Long -> bindLong(i + 1, value)
            is Int -> bindLong(i + 1, value.toLong())
            is Double -> bindDouble(i + 1, value)
            is String -> bindText(i + 1, value)
            is Boolean -> bindLong(i + 1, if (value) 1 else 0)
            else -> throw IllegalArgumentException("Cannot bind ${value::class}")
        }
    }
}

internal fun SQLiteConnection.execute(sql: String, vararg args: Any?) =
    prepare(sql).use { s ->
        s.bindAll(args.toList())
        while (s.step()) {}
    }

internal fun <T> SQLiteConnection.rows(
    sql: String,
    vararg args: Any?,
    row: (SQLiteStatement) -> T,
): List<T> =
    prepare(sql).use { s ->
        s.bindAll(args.toList())
        buildList { while (s.step()) add(row(s)) }
    }

/** The value of column [i] in the class SQLite stores it in. */
internal fun SQLiteStatement.value(i: Int): Any? =
    when (getColumnType(i)) {
        SQLITE_DATA_NULL -> null
        SQLITE_DATA_INTEGER -> getLong(i)
        SQLITE_DATA_FLOAT -> getDouble(i)
        SQLITE_DATA_BLOB -> getBlob(i)
        else -> getText(i)
    }

/**
 * [body] in one transaction begun by [begin], committed when it returns and rolled back when it
 * throws.
 */
internal fun <T> SQLiteConnection.transaction(begin: String = "BEGIN IMMEDIATE", body: () -> T): T {
    execute(begin)
    val result =
        try {
            body()
        } catch (e: Throwable) {
            if (inTransaction()) execute("ROLLBACK")
            throw e
        }
    execute("COMMIT")
    return result
}
