package enterprises.legitimate.rabbitears.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner

/** False within a kept tab while another tab or a screen is in its place, and under a player. */
val LocalTabShown = compositionLocalOf { true }

/**
 * Each of [tabs] is built the first time it is [current] and [shown], then kept, as a phone's tab
 * view keeps its tabs: its state and what it loaded outlive another tab or a screen in its place. A
 * kept tab out of view is neither laid out, drawn, read by a screen reader nor reached by focus or
 * Back; one no longer in [tabs] goes.
 */
@Composable
fun KeptTabs(current: Tab, shown: Boolean, tabs: List<Tab>, content: @Composable (Tab) -> Unit) {
    val built = remember { mutableStateListOf<Tab>() }
    val showing = current.takeIf { shown && it in tabs }
    val kept = built.filter { it in tabs } + listOfNotNull(showing?.takeIf { it !in built })
    SideEffect {
        built.retainAll(tabs)
        if (showing != null && showing !in built) built += showing
    }
    kept.forEach { tab -> key(tab) { Kept(tab == showing) { content(tab) } } }
}

/**
 * [content] kept while [covered], as the tabs and the screen they show are while a player is over
 * them: out of view as a kept tab is, and not shown, so what it reads waits; back in view, the
 * lifted control last focused in it takes focus again.
 */
@Composable
fun Covered(covered: Boolean, content: @Composable () -> Unit) {
    val memory = remember { FocusMemory() }
    // A frame first, so the control is laid out and focusable again.
    LaunchedEffect(covered) {
        if (covered) return@LaunchedEffect
        withFrameNanos {}
        memory.restore()
    }
    OutOfView(!covered) {
        CompositionLocalProvider(
            LocalFocusMemory provides memory,
            LocalTabShown provides (LocalTabShown.current && !covered),
            content = content,
        )
    }
}

@Composable
private fun Kept(inView: Boolean, content: @Composable () -> Unit) =
    OutOfView(inView) {
        CompositionLocalProvider(
            LocalTabShown provides (LocalTabShown.current && inView),
            content = content,
        )
    }

/**
 * [content] out of view unless [inView]: neither laid out, drawn, read by a screen reader nor
 * reached by focus or Back, its state kept.
 */
@Composable
private fun OutOfView(inView: Boolean, content: @Composable () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val outer = LocalOnBackPressedDispatcherOwner.current
    // Back reaches only what is in view; the rest's handlers wait on a dispatcher nothing calls.
    val unheard = remember {
        object : OnBackPressedDispatcherOwner {
            override val onBackPressedDispatcher = OnBackPressedDispatcher()
            override val lifecycle = lifecycle
        }
    }
    Box(
        if (inView) Modifier.fillMaxSize()
        else
            Modifier.clearAndSetSemantics {}
                .focusProperties { canFocus = false }
                .focusGroup()
                .layout { _, _ -> layout(0, 0) {} },
    ) {
        // One provider either way, so the content keeps its state as it comes and goes from view.
        // Back handlers listen on the navigation event dispatcher, one of its own here, which is
        // off while out of view.
        CompositionLocalProvider(
            LocalOnBackPressedDispatcherOwner provides (outer?.takeIf { inView } ?: unheard),
            LocalNavigationEventDispatcherOwner provides
                rememberNavigationEventDispatcherOwner(enabled = inView),
            content = content,
        )
    }
}
