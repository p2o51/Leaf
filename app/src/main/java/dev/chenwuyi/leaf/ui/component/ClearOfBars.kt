package dev.chenwuyi.leaf.ui.component

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import kotlin.math.abs

/**
 * How far a list scrolls to show what was just focused or typed, when bars lie over its two ends. Compose's
 * own rule stops at the list's edge, which is behind the bar: the line being written went under the tools.
 * The insets are read on each call, since the tools grow and shrink.
 */
@OptIn(ExperimentalFoundationApi::class)
class ClearOfBars(private val top: () -> Float, private val bottom: () -> Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val above = offset - top()
        val below = offset + size - (containerSize - bottom())
        return when {
            above >= 0f && below <= 0f -> 0f
            // Taller than the room between the bars and reaching past both: nothing better to show.
            above < 0f && below > 0f -> 0f
            abs(above) < abs(below) -> above
            else -> below
        }
    }
}
