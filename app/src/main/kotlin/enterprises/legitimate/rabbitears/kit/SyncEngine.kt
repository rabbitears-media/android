package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import enterprises.legitimate.rabbitears.api.models.SyncChanges
import enterprises.legitimate.rabbitears.api.models.SyncRanges
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Keeps the replica at the server's version. Every trigger, from a cold start, a return to the
 * foreground, a reconnection or the doorbell, runs the one [catchUp]: it sends the queue, then
 * reads the server's changes as diff pages, or takes a whole snapshot when there is no replica or
 * the server asks for one.
 *
 * [flush] sends the action queue and throws when it leaves an action unsent, so a pass never waits
 * on a queue that cannot empty. [signOut] runs when the server no longer knows the device.
 */
class SyncEngine(
    private val replica: Replica,
    private val api: Api,
    private val flush: suspend () -> Unit,
    private val signOut: suspend () -> Unit,
    /** The time [LAST_SYNC] keeps. */
    keptSyncMs: Long? = null,
) {
    /** A page that names what the replica lacks, or keys of another shape. */
    class Failure(message: String) : Exception(message)

    /**
     * The server does not sync with this build: its ranges leave out the replica's schema or start
     * past [ActionQueue.REPLAY_VERSION]. A server whose ranges end before this build's API version
     * still serves its replica. The replica stays readable; nothing is sent or read again by this
     * engine.
     */
    @Volatile
    var unsupported = false
        private set

    /** The server's ranges from the last answer to a read of changes, none before one. */
    @Volatile
    var ranges: SyncRanges? = null
        private set

    /**
     * Whether [ranges] end below [ActionQueue.REPLAY_VERSION], so the server refuses the queue and
     * is the one to update.
     */
    val serverOlder: Boolean
        get() {
            val max = ranges?.apiMax ?: return false
            return VersionMismatch.precedes(max, ActionQueue.REPLAY_VERSION)
        }

    /**
     * When a pass last caught up, an earlier launch's included, as epoch milliseconds; null when
     * none is known, as on a replica synced before the time was kept.
     */
    @Volatile
    var lastSyncMs: Long? = keptSyncMs
        private set

    /** Whether a pass is running now. */
    val syncing: Boolean
        get() = synchronized(this) { pass != null }

    /** A pass outlives the call that started it, for every call that joined it. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pass: Deferred<Unit>? = null
    private val adopting = Mutex()
    private val wakers = ConcurrentHashMap.newKeySet<Channel<Unit>>()

    /**
     * One pass: flush, then pull until caught up. Calls made while a pass runs wait for that pass.
     */
    suspend fun catchUp() {
        val task =
            synchronized(this) {
                pass
                    ?: scope
                        .async {
                            // Cleared by the pass itself, so no call made after it ends joins it.
                            try {
                                run()
                            } finally {
                                synchronized(this@SyncEngine) { pass = null }
                            }
                        }
                        .also { pass = it }
            }
        task.await()
    }

    /**
     * Replaces the replica with a new snapshot; the queue is kept. Until one is adopted the old
     * replica is read, and every catch-up takes one.
     */
    suspend fun reset() {
        if (!replica.isEmpty)
            replica.write {
                it.execute("DELETE FROM sync_state")
                Replica.Written(Unit, Replica.Changed.NONE)
            }
        catchUp()
    }

    /**
     * Ends every pass for good, waiting out a snapshot's adoption already begun but not a request:
     * once it returns, nothing more is written to the replica's directory.
     */
    suspend fun stop() {
        scope.cancel()
        adopting.withLock {}
    }

    /** Ends a failure's wait at once, as when the network returns. */
    fun wake() {
        wakers.forEach { it.trySend(Unit) }
    }

    /**
     * Catches up, then again on each ring of the server's doorbell, until cancelled or unsupported,
     * no pass beginning within [Backoff.FIRST] of the last. A failure is tried again after a wait
     * that doubles up to [Backoff.LONGEST], cut short by [wake], except a 401, which stops, signing
     * the device out first when it is the server's unauthorized. `device_locked` is tried again
     * too: a pass begun at Who's watching brings it after a profile is picked, and a device locked
     * again leaves the views that follow.
     */
    suspend fun follow(
        sleep: suspend (Long) -> Unit = { delay(it) },
        space: suspend (Long) -> Unit = { delay(it) },
    ) {
        var wait = Backoff.FIRST
        var passedAt: Long? = null
        while (currentCoroutineContext().isActive) {
            try {
                // A burst of changes costs one pass per [Backoff.FIRST], not one per ring.
                passedAt?.let { at ->
                    val left = at + Backoff.FIRST - System.nanoTime() / 1_000_000
                    if (left > 0) space(left)
                }
                passedAt = System.nanoTime() / 1_000_000
                catchUp()
                if (unsupported) return
                // Only an answer of the doorbell says the failures are over, not a pass.
                do {
                    val rung = rang()
                    wait = Backoff.FIRST
                } while (!rung)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = ApiError.from(e)
                if (error != null && error.status == 401) {
                    if (error.code == "unauthorized") signOut()
                    return
                }
                // Its wait is the pause between passes.
                passedAt = null
                pause(wait, sleep)
                wait = Backoff.next(wait)
            }
        }
    }

    private suspend fun run() {
        while (!unsupported) {
            flush()
            if (pull()) return
        }
    }

    /** True once caught up or unsupported; false when a page met unsent actions. */
    private suspend fun pull(): Boolean {
        while (true) {
            val held = held()
            val page = api.call {
                sync.getSyncChanges(
                    schema = held.schema.toInt(),
                    afterVersion = held.version,
                    after = held.cursor,
                    limit = null,
                )
            }
            ranges = page.ranges
            if (
                page.mode == SyncChanges.Mode.unsupported ||
                    page.mode == SyncChanges.Mode.unknown_default_open_api ||
                    !supports(page.ranges, held.schema)
            ) {
                unsupported = true
                return true
            }
            if (page.mode == SyncChanges.Mode.snapshot) {
                adopt(held.schema)
                continue
            }
            val version = page.version ?: throw Failure("a diff without a version")
            val now = System.currentTimeMillis()
            if (!replica.write { apply(page, version, it, now) }) return false
            if (page.cursor == null) {
                lastSyncMs = now
                return true
            }
        }
    }

    /**
     * The schema to ask in, and the version and cursor the replica holds; no version once reset,
     * and none without a replica.
     */
    private data class Held(
        val schema: Long = Replica.SCHEMAS.last,
        val version: Long? = null,
        val cursor: String? = null,
    )

    private suspend fun held(): Held {
        if (replica.isEmpty) return Held()
        return replica.read { db ->
            val schema =
                db.rows("SELECT schema FROM replica_meta") { it.getLong(0) }.firstOrNull()
                    ?: Replica.SCHEMAS.last
            db.rows("SELECT version, cursor FROM sync_state") {
                    Held(schema, it.getLong(0), if (it.isNull(1)) null else it.getText(1))
                }
                .firstOrNull() ?: Held(schema)
        }
    }

    private suspend fun rang(): Boolean {
        val version = held().version ?: return true
        return api.call { sync.waitSyncVersion(afterVersion = version) }.changed
    }

    private suspend fun pause(wait: Long, sleep: suspend (Long) -> Unit) {
        val woken = Channel<Unit>(Channel.CONFLATED)
        wakers += woken
        try {
            coroutineScope {
                val sleeping = launch {
                    sleep(wait)
                    woken.trySend(Unit)
                }
                woken.receive()
                sleeping.cancel()
            }
        } finally {
            wakers -= woken
        }
    }

    /** Downloads a snapshot into the replica's directory and adopts it, its search index built. */
    private suspend fun adopt(schema: Long) {
        val file = replica.partFile()
        replica.directory.mkdirs()
        api.call { download(sync.getSyncSnapshotRequestConfig(schema.toInt()), file) }
        adopting.withLock {
            try {
                currentCoroutineContext().ensureActive()
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            replica.adopt(file, ReplicaSearch::build)
        }
    }

    /**
     * Whether actions wait unsent whose writes a page would overwrite: the page is then dropped and
     * the pass flushes again. Any change queued may be one.
     */
    private fun changesQueued(db: SQLiteConnection): Boolean =
        db.rows(ActionQueue.CHANGES_QUEUED) { it.getLong(0) }.single() > 0

    /**
     * Applies a diff page whole with the sync state it leads to, or nothing: false, writing
     * nothing, while changes wait in the queue. The last page keeps [now] under [LAST_SYNC].
     */
    private fun apply(
        page: SyncChanges,
        version: Long,
        db: SQLiteConnection,
        now: Long,
    ): Replica.Written<Boolean> {
        if (changesQueued(db)) return Replica.Written(false, Replica.Changed.NONE)
        val changed = mutableMapOf<String, MutableList<Any?>>()
        val keys = mutableMapOf<String, MutableSet<List<Any>>>()
        db.prepare("SELECT changes()").use { count ->
            fun run(statement: SQLiteStatement, values: List<Any?>): Boolean {
                statement.reset()
                statement.clearBindings()
                statement.bindAll(values)
                while (statement.step()) {}
                count.reset()
                count.step()
                return count.getLong(0) > 0
            }
            fun report(table: String, key: List<Any?>) {
                changed.getOrPut(table) { mutableListOf() } += key[0]
                keys.getOrPut(table) { mutableSetOf() } += Replica.key(key)
            }
            for (table in page.tables.orEmpty()) {
                if (table.name in Replica.RETIRED) continue
                val stored = ReplicaPeople.stored(table.name)
                val (columns, key) = shape(stored, db)
                if (
                    !columns.keys.containsAll(table.columns) ||
                        key[0] !in table.columns ||
                        !table.columns.containsAll(key)
                )
                    throw Failure("columns ${table.columns} of ${table.name}")
                val at = key.map(table.columns::indexOf)
                val declared = table.columns.map { columns.getValue(it) }
                val rest = table.columns.filter { it !in key }
                // A row equal to the one held is left unwritten, so it changes nothing.
                val update =
                    if (rest.isEmpty()) "NOTHING"
                    else
                        "UPDATE SET " +
                            rest.joinToString(", ") { "${quote(it)} = excluded.${quote(it)}" } +
                            " WHERE (${rest.joinToString(", ", transform = ::quote)}) IS NOT " +
                            "(${rest.joinToString(", ") { "excluded.${quote(it)}" }})"
                db.prepare(
                        "INSERT INTO ${quote(stored)} (${table.columns.joinToString(", ", transform = ::quote)}) " +
                            "VALUES (${table.columns.joinToString(", ") { "?" }}) " +
                            "ON CONFLICT (${key.joinToString(", ", transform = ::quote)}) DO $update",
                    )
                    .use { statement ->
                        for (row in table.rows) {
                            if (row.size != table.columns.size)
                                throw Failure("a row of ${table.name}")
                            val values = row.zip(declared).map { (cell, type) -> value(cell, type) }
                            if (run(statement, values)) report(table.name, at.map(values::get))
                        }
                    }
            }
            for (tombstones in page.tombstones.orEmpty()) {
                if (tombstones.table in Replica.RETIRED) continue
                val stored = ReplicaPeople.stored(tombstones.table)
                val (columns, key) = shape(stored, db)
                val declared = key.map { columns.getValue(it) }
                db.prepare(
                        "DELETE FROM ${quote(stored)} WHERE " +
                            key.joinToString(" AND ") { "${quote(it)} = ?" },
                    )
                    .use { statement ->
                        for (parts in tombstones.propertyKeys) {
                            if (parts.size != key.size)
                                throw Failure("a key of ${tombstones.table}")
                            val values =
                                parts.zip(declared).map { (cell, type) -> value(cell, type) }
                            if (run(statement, values)) report(tombstones.table, values)
                        }
                    }
            }
        }
        ReplicaSearch.update(db, changed)
        db.execute("UPDATE sync_state SET version = ?, cursor = ?", version, page.cursor)
        if (page.cursor == null)
            db.execute(
                "INSERT INTO queue.meta VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value",
                LAST_SYNC,
                now.toString().toByteArray(),
            )
        return Replica.Written(true, Replica.Changed.Rows(keys))
    }

    companion object {
        /** What [Replica.kept] holds [lastSyncMs] under, from sign-in to sign-out. */
        const val LAST_SYNC = "last sync"

        private fun supports(ranges: SyncRanges, schema: Long): Boolean =
            ranges.schemaMin <= schema &&
                schema <= ranges.schemaMax &&
                !VersionMismatch.precedes(ActionQueue.REPLAY_VERSION, ranges.apiMin)

        /**
         * A synced table's columns with their declared types, and its primary key in key order, as
         * the replica file declares them. Views, the queue's tables and the replica's own
         * bookkeeping have no key here, so a page cannot write them.
         */
        private fun shape(
            table: String,
            db: SQLiteConnection,
        ): Pair<Map<String, String>, List<String>> {
            val columns =
                db.rows("SELECT name, pk, type FROM pragma_table_info(?, 'main')", table) {
                    Triple(it.getText(0), it.getLong(1), it.getText(2))
                }
            val key = columns.filter { it.second > 0 }.sortedBy { it.second }.map { it.first }
            if (key.isEmpty()) throw Failure("table $table")
            return columns.associate { it.first to it.third } to key
        }

        private fun quote(name: String) = "\"${name.replace("\"", "\"\"")}\""

        /**
         * The SQLite value of a cell of a column declared [declared]. Every BLOB column holds an
         * id, which arrives as its string and is stored as its 16 bytes: a text id there would
         * match no join. Otherwise an integer, a real, text or null; a boolean or a nested value is
         * refused.
         */
        private fun value(cell: JsonElement, declared: String): Any? {
            if (cell is JsonNull) return null
            val scalar = cell as? JsonPrimitive ?: throw Failure("a cell that is not a scalar")
            if (declared.equals("BLOB", ignoreCase = true)) {
                if (!scalar.isString) throw Failure("an id that is not a string")
                return Uid.bytes(scalar.content) ?: throw Failure("an id ${scalar.content}")
            }
            return when {
                scalar.isString -> scalar.content
                scalar.booleanOrNull != null -> throw Failure("a cell that is not a scalar")
                else ->
                    scalar.longOrNull
                        ?: scalar.doubleOrNull
                        ?: throw Failure("a cell ${scalar.content}")
            }
        }
    }
}
