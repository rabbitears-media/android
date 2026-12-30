package enterprises.legitimate.rabbitears.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import enterprises.legitimate.rabbitears.kit.PlayerClock
import kotlinx.coroutines.flow.collectLatest

/**
 * The clock of a player's views, which every video, station and music screen shares the making of.
 * It ticks only while [playing], the app is started and the screen is in view. A pause, a seek or
 * an end reads it once and it is then silent: it reads once more as [beat], which the output raises
 * for a seek, changes, and as [refreshOn], whatever else [position] or [length] depend on, does.
 * [beat] is read here and not while composing, so the screen holding the clock does not run again.
 */
@Composable
fun rememberPlayerClock(
    playing: Boolean,
    beat: () -> Int,
    refreshOn: Any? = null,
    length: () -> Long = { 0L },
    position: () -> Long,
): PlayerClock {
    val readBeat by rememberUpdatedState(beat)
    val readPosition by rememberUpdatedState(position)
    val readLength by rememberUpdatedState(length)
    val clock = remember { PlayerClock({ readPosition() }, { readLength() }) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val inView = LocalTabShown.current
    LaunchedEffect(clock, playing && inView, refreshOn) {
        snapshotFlow { readBeat() }
            .collectLatest {
                if (playing && inView)
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { clock.tick() }
                else clock.refresh()
            }
    }
    return clock
}
