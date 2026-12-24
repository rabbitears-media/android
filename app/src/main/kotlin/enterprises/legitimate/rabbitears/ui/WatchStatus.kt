package enterprises.legitimate.rabbitears.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.R
import enterprises.legitimate.rabbitears.kit.WatchStep
import enterprises.legitimate.rabbitears.ui.theme.Palette

/** The ring with a wedge for the share left of each step from 5 to 95, by step / 5 - 1. */
private val PIES =
    listOf(
        R.drawable.ic_lucide_circle_pie_5,
        R.drawable.ic_lucide_circle_pie_10,
        R.drawable.ic_lucide_circle_pie_15,
        R.drawable.ic_lucide_circle_pie_20,
        R.drawable.ic_lucide_circle_pie_25,
        R.drawable.ic_lucide_circle_pie_30,
        R.drawable.ic_lucide_circle_pie_35,
        R.drawable.ic_lucide_circle_pie_40,
        R.drawable.ic_lucide_circle_pie_45,
        R.drawable.ic_lucide_circle_pie_50,
        R.drawable.ic_lucide_circle_pie_55,
        R.drawable.ic_lucide_circle_pie_60,
        R.drawable.ic_lucide_circle_pie_65,
        R.drawable.ic_lucide_circle_pie_70,
        R.drawable.ic_lucide_circle_pie_75,
        R.drawable.ic_lucide_circle_pie_80,
        R.drawable.ic_lucide_circle_pie_85,
        R.drawable.ic_lucide_circle_pie_90,
        R.drawable.ic_lucide_circle_pie_95,
    )

/**
 * Unwatched is a full dot, partly watched a ring with a wedge for the share left, watched a bare
 * ring. Amber until watched; watched takes [watchedTint], the color around it as an unset star
 * does.
 */
@Composable
fun StatusGlyph(
    step: WatchStep,
    size: Dp,
    modifier: Modifier = Modifier,
    watchedTint: Color = LocalContentColor.current,
) {
    val glyph =
        when (step.percent) {
            0 -> R.drawable.ic_lucide_circle_filled
            100 -> R.drawable.ic_lucide_circle
            else -> PIES[step.percent / 5 - 1]
        }
    Icon(
        painterResource(glyph),
        null,
        modifier.size(size),
        tint = if (step.watched) watchedTint else Palette.accent,
    )
}

/** The mark in a tile's or row's top corner: nothing once watched. */
@Composable
fun BoxScope.StatusDot(step: WatchStep, inset: Dp = 8.dp, size: Dp = 14.dp) {
    if (step.watched) return
    Box(
        Modifier.align(Alignment.TopEnd)
            .padding(inset)
            .size(size)
            .background(Color.Black.copy(alpha = 0.4f), CircleShape)
            .padding(2.dp)
            .semantics { contentDescription = step.label },
        contentAlignment = Alignment.Center,
    ) {
        StatusGlyph(step, size - 4.dp)
    }
}

/** A page's watched button, beside its star: a tap marks the whole title watched, or unwatched. */
@Composable
fun WatchedButton(step: WatchStep, mark: (watched: Boolean) -> Unit) {
    val watched = step.watched
    val label = if (watched) "Mark as unwatched" else "Mark as watched"
    if (LocalTv.current)
        return TvButton(
            { mark(!watched) },
            Modifier.semantics { contentDescription = label },
            padding = 10.dp,
        ) {
            StatusGlyph(step, 18.dp)
        }
    Tip(label) {
        IconButton({ mark(!watched) }, Modifier.semantics { contentDescription = label }) {
            StatusGlyph(step, 22.dp, watchedTint = Palette.text)
        }
    }
}

/** [content] with [label] as a tooltip, on a long press or a mouse hover. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        TooltipDefaults.rememberPlainTooltipPositionProvider(),
        { PlainTooltip { Text(label) } },
        rememberTooltipState(),
        content = content,
    )
}
