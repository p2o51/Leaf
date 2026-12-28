package dev.chenwuyi.leaf.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chenwuyi.leaf.ui.theme.LeafMotion

// Paperleaf's fades, the same as Sheaf's (its Fades.kt): scrolled content melts into whatever is pinned
// over it instead of being cut through mid-line, and never runs behind the clock.

private val FadeSteps = floatArrayOf(0f, .2f, .4f, .6f, .8f, 1f)

/** Gradient stops eased by smoothstep: a two-stop linear fade shows as a hazy band with an edge on light paper. */
private fun smoothFade(from: Color, to: Color, start: Float = 0f, end: Float = 1f): List<Pair<Float, Color>> =
    FadeSteps.map { t -> (start + (end - start) * t) to lerp(from, to, t * t * (3f - 2f * t)) }

/**
 * Fades the scrolled content itself out over [top] and [bottom], each only while there is more behind that
 * edge, so a list that fits shows no fade at all. Goes before the scroll modifier, so it fades the viewport.
 */
@Composable
fun Modifier.scrollEdgeFade(state: ScrollableState, top: Dp = 24.dp, bottom: Dp = 24.dp): Modifier {
    val topShown by animateFloatAsState(if (state.canScrollBackward) 1f else 0f, LeafMotion.effects(), label = "edge fade top")
    val bottomShown by animateFloatAsState(if (state.canScrollForward) 1f else 0f, LeafMotion.effects(), label = "edge fade bottom")
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val t = top.toPx().coerceAtMost(size.height / 2)
            if (t > 0f && topShown > 0f) {
                val stops = smoothFade(Color.Black.copy(alpha = 1f - topShown), Color.Black)
                drawRect(Brush.verticalGradient(*stops.toTypedArray(), startY = 0f, endY = t), size = Size(size.width, t), blendMode = BlendMode.DstIn)
            }
            val b = bottom.toPx().coerceAtMost(size.height / 2)
            if (b > 0f && bottomShown > 0f) {
                val stops = smoothFade(Color.Black, Color.Black.copy(alpha = 1f - bottomShown))
                val y = size.height - b
                drawRect(Brush.verticalGradient(*stops.toTypedArray(), startY = y, endY = size.height), topLeft = Offset(0f, y), size = Size(size.width, b), blendMode = BlendMode.DstIn)
            }
        }
}

/**
 * Keeps scrolled content off the clock: the page's own [color] over the status bar, then a short fade below
 * it. Only while [visible], so a page at rest keeps its own top.
 */
@Composable
fun StatusBarScrim(visible: Boolean, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surface) {
    val alpha by animateFloatAsState(if (visible) 1f else 0f, LeafMotion.effects(), label = "status scrim")
    val bar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    if (alpha == 0f || bar == 0.dp) return
    val fade = 16.dp
    val stops = listOf(0f to color) + smoothFade(color, color.copy(alpha = 0f), bar / (bar + fade), 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(bar + fade)
            .graphicsLayer { this.alpha = alpha }
            .background(Brush.verticalGradient(*stops.toTypedArray())),
    )
}

/** The same fade under a solid bar that lies over scrolling content, so lines melt into it instead of being cut. */
@Composable
fun BarShade(color: Color, modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(16.dp).background(Brush.verticalGradient(*smoothFade(color, color.copy(alpha = 0f)).toTypedArray())))

/** Lets a row that scrolls sideways run out to its card's edges, over the card's own [by] of padding on each side. */
fun Modifier.bleed(by: Dp): Modifier = layout { measurable, constraints ->
    val extra = (by * 2).roundToPx()
    val width = constraints.maxWidth + extra
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
}
