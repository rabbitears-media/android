package enterprises.legitimate.rabbitears.kit

/**
 * When a screen reads again for the active profile's watch changes. A change to an item it [shows]
 * reads at once while visible. On an [aggregate], whose order, membership or counts derive from
 * watch state across many items, any other change reads at most once per [gapMs] after its last
 * read while visible. A change heard while hidden reads once on becoming visible.
 */
class Rereads(
    private val aggregate: Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val gapMs: Long = GAP_MS,
) {
    private var lastRead = now()
    private var stale = false
    private var missed = false
    private var visible = true

    /** True when [ids], null for every item, touches [shows] and the screen reads now. */
    fun heard(ids: Set<String>?, shows: Set<String>): Boolean {
        if (ids == null || ids.any(shows::contains)) {
            if (!visible) {
                missed = true
                return false
            }
            read()
            return true
        }
        if (aggregate) {
            stale = true
            if (!visible) missed = true
        }
        return false
    }

    fun shown(visible: Boolean) {
        this.visible = visible
    }

    fun read() {
        lastRead = now()
        stale = false
        missed = false
    }

    /** How long until an aggregate reads again; null while it need not. */
    fun due(): Long? =
        when {
            !visible -> null
            missed -> 0
            !stale -> null
            else -> maxOf(0, lastRead + gapMs - now())
        }

    companion object {
        const val GAP_MS = 60_000L

        /**
         * Whether a list read with [sort] and [filters] orders or keeps its rows by watch state.
         */
        fun watchDerived(sort: Enum<*>, filters: Set<ListFilter>): Boolean =
            sort in WATCH_SORTS || ListFilter.Unwatched in filters

        private val WATCH_SORTS: Set<Enum<*>> = setOf(VideoSort.Played, SongSort.Popular)
    }
}
