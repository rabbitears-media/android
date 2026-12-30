package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.delay

/**
 * The position and length a player's views draw, read from [position] and [length] when [refresh]
 * or [tick] says. A view that reads [now] or [duration] runs again as they change; a screen that
 * only holds the clock does not.
 */
class PlayerClock(
    private val position: () -> Long,
    private val length: () -> Long = { 0L },
) {
    var now by mutableLongStateOf(0L)
        private set

    var duration by mutableLongStateOf(0L)
        private set

    init {
        // Built while composing, which must not come to depend on what it reads here.
        Snapshot.withoutReadObservation { refresh() }
    }

    fun refresh() {
        now = position()
        duration = length()
    }

    /** Shows [ms] now, as a seek the player has not yet answered. */
    fun jump(ms: Long) {
        now = ms
    }

    /** Reads again each [POSITION_POLL_MS] until cancelled. */
    suspend fun tick() {
        while (true) {
            refresh()
            delay(POSITION_POLL_MS)
        }
    }
}
