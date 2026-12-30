package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Runs [tick] each [everyMs] from [start] until [cancel]. When [quiet] holds after a tick, nothing
 * more is due until [wake], so it waits rather than waking to find that so. Used on the main
 * thread, where [quiet] and [wake] cannot race the loop between its test and its wait.
 */
internal class Reporter(
    private val scope: CoroutineScope,
    private val everyMs: Long,
    private val quiet: () -> Boolean,
    private val tick: suspend () -> Unit,
) {
    private var job: Job? = null
    private val woken = Channel<Unit>(Channel.CONFLATED)

    fun start() {
        job?.cancel()
        job = scope.launch {
            while (isActive) {
                delay(everyMs)
                tick()
                if (quiet()) {
                    // A wake from before this wait is no news.
                    woken.tryReceive()
                    woken.receive()
                }
            }
        }
    }

    fun wake() {
        woken.trySend(Unit)
    }

    fun cancel() {
        job?.cancel()
    }
}
