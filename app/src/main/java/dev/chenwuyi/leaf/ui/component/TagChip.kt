package dev.chenwuyi.leaf.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One tag, on an essay card or under an essay's title: a chip, so full round. Its height comes from the
 * type scale and not from the word, since Chinese falls back to a font with a taller line than Latin's and
 * two tags side by side stood at two heights.
 */
@Composable
fun TagChip(tag: String, modifier: Modifier = Modifier, container: Color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    val height = with(LocalDensity.current) { 16.sp.toDp() } + 8.dp
    Box(
        modifier.height(height).clip(CircleShape).background(container).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(tag, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}
