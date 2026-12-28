package dev.chenwuyi.leaf.ui.wall

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chenwuyi.leaf.R
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Scribble
import dev.chenwuyi.leaf.data.WallRules
import dev.chenwuyi.leaf.data.WallSort
import dev.chenwuyi.leaf.ui.WallState
import dev.chenwuyi.leaf.ui.component.ChipMark
import dev.chenwuyi.leaf.ui.component.ColorDots
import dev.chenwuyi.leaf.ui.component.ScribbleChip
import dev.chenwuyi.leaf.ui.component.scrollEdgeFade
import dev.chenwuyi.leaf.ui.component.sharedKey
import dev.chenwuyi.leaf.ui.component.sharedScribble
import dev.chenwuyi.leaf.ui.theme.LeafMotion
import dev.chenwuyi.leaf.ui.theme.MenuShape

class WallActions(
    val close: () -> Unit,
    val setSort: (WallSort) -> Unit,
    val startSelecting: (String?) -> Unit,
    val stopSelecting: () -> Unit,
    val toggle: (String) -> Unit,
    val selectAll: () -> Unit,
    val recolor: (Set<String>, NotionColor) -> Unit,
    val delete: (Set<String>) -> Unit,
    val copyToEssay: (Set<String>, String?) -> Unit,
    val tapScribble: (String) -> Unit,
)

/**
 * The full scribble wall: everything grouped by day (or colour), with sort, select, recolour, delete and 复制到随笔.
 * One scribble recolours from its own long press; several go through 选择.
 */
@Composable
fun WallScreen(state: WallState, scribbles: List<Scribble>, essays: List<Essay>, actions: WallActions, modifier: Modifier = Modifier, title: String = "涂鸦墙") {
    val groups = remember(scribbles, state.sort) { WallRules.groups(scribbles, state.sort) }
    // Start with the tapped scribble's group in view, so its chip lands near the middle of the screen.
    val focusGroup = state.focusId?.let { id -> groups.indexOfFirst { g -> g.scribbles.any { it.id == id } } } ?: -1
    val listState = rememberLazyGridState(initialFirstVisibleItemIndex = (focusGroup - 1).coerceAtLeast(0))

    Box(modifier.fillMaxSize().sharedKey("wall-surface").background(MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            TopBar(state, title, actions)
            // One column on a phone; on wide windows the days sit side by side instead of one thin
            // column with most of the screen empty. A plain grid, not a staggered one: days fill row by
            // row, so they read left to right in date order rather than jumping between lanes.
            LazyVerticalGrid(
                columns = GridCells.Adaptive(340.dp),
                state = listState,
                modifier = Modifier.weight(1f).scrollEdgeFade(listState, bottom = 0.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                // Reached by deleting the last scribble of a colour: say so, in the words the home page uses.
                if (groups.isEmpty()) {
                    item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                        Text("这里现在是空的", Modifier.padding(start = 4.dp, top = 24.dp).animateItem(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(groups, key = { it.key }) { g ->
                    // Paperleaf grouping: 24 and a title-s label between days, 8 between the scribbles of one.
                    Column(Modifier.padding(top = 24.dp)) {
                        Text(g.label, Modifier.padding(start = 4.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            g.scribbles.forEach { s ->
                                val mark = when {
                                    state.selecting && s.id in state.selected -> ChipMark.Selected
                                    state.selecting -> ChipMark.None
                                    s.id == state.focusId -> ChipMark.Focus
                                    s.id in state.nearIds -> ChipMark.Near
                                    else -> ChipMark.None
                                }
                                WallScribble(s, mark, state.selecting, actions)
                            }
                        }
                    }
                }
            }
        }
        AnimatedVisibility(
            state.selecting,
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 18.dp),
            enter = slideInVertically(LeafMotion.expressive()) { it * 2 },
            exit = slideOutVertically(LeafMotion.tool()) { it * 2 },
        ) {
            SelectionBar(state.selected, essays, actions)
        }
    }
}

/**
 * One scribble on the wall. A long press lifts it and opens the menu an essay card's long press does: the
 * colour dots recolour this one at once (it took four steps through selection), 选择 starts picking several
 * from it, and 删除 comes last. While picking, a tap or a long press toggles it, as before.
 */
@Composable
private fun WallScribble(s: Scribble, mark: ChipMark, selecting: Boolean, actions: WallActions) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val lift by animateFloatAsState(if (menu) 1.03f else 1f, LeafMotion.fast(), label = "scribble lift")
    Box {
        ScribbleChip(
            s,
            Modifier.sharedScribble(s.id).graphicsLayer { scaleX = lift; scaleY = lift },
            large = true,
            mark = mark,
            onClick = { if (selecting) actions.toggle(s.id) else actions.tapScribble(s.id) },
            onLongClick = {
                if (selecting) {
                    actions.toggle(s.id)
                } else {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    menu = true
                }
            },
        )
        DropdownMenu(menu && !selecting, onDismissRequest = { menu = false }, shape = MenuShape) {
            ScribbleMenu(
                s,
                onRecolor = { c ->
                    menu = false
                    if (c != s.color) actions.recolor(setOf(s.id), c)
                },
                onSelect = {
                    menu = false
                    actions.startSelecting(s.id)
                },
                onDelete = {
                    menu = false
                    actions.delete(setOf(s.id))
                },
            )
        }
    }
}

/**
 * What a scribble's long press offers, in the essay card menu's order: the colour dots (not for a photo,
 * which has no paper to colour), 选择, and 删除 last.
 */
@Composable
internal fun ScribbleMenu(s: Scribble, onRecolor: (NotionColor) -> Unit, onSelect: () -> Unit, onDelete: () -> Unit) {
    // Two rows of five 48dp dots; the menu takes their width.
    if (s.photo == null) ColorDots(s.color, onRecolor, Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    DropdownMenuItem(
        text = { Text("选择") },
        leadingIcon = { Icon(painterResource(R.drawable.ic_sym_check_circle), null) },
        onClick = onSelect,
    )
    DropdownMenuItem(
        text = { Text("删除", color = MaterialTheme.colorScheme.error) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_sym_delete), null, tint = MaterialTheme.colorScheme.error) },
        onClick = onDelete,
    )
}

@Composable
private fun TopBar(state: WallState, title: String, actions: WallActions) {
    // Entering and leaving selection changes the bar in place: the new row settles in from the start edge
    // while the old one goes at once, so the two bars are never on screen together.
    AnimatedContent(
        targetState = state.selecting,
        transitionSpec = { (fadeIn(LeafMotion.tool()) + slideInHorizontally(LeafMotion.expressive()) { -it / 8 }) togetherWith ExitTransition.None },
        label = "wall bar",
    ) { selecting ->
        TopBarRow(state, title, selecting, actions)
    }
}

@Composable
private fun TopBarRow(state: WallState, title: String, selecting: Boolean, actions: WallActions) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (selecting) {
            IconButton(onClick = actions.stopSelecting) { Icon(painterResource(R.drawable.ic_sym_close), "退出选择") }
            Text("已选 ${state.selected.size} 条", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Pill("全选", null, actions.selectAll)
        } else {
            IconButton(onClick = actions.close) { Icon(painterResource(R.drawable.ic_sym_back), "返回") }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            var sortOpen by remember { mutableStateOf(false) }
            Box {
                Pill(state.sort.label, R.drawable.ic_sym_sort) { sortOpen = true }
                DropdownMenu(sortOpen, { sortOpen = false }, shape = MenuShape) {
                    WallSort.entries.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.label) },
                            onClick = { sortOpen = false; actions.setSort(s) },
                            trailingIcon = { if (s == state.sort) Icon(painterResource(R.drawable.ic_sym_check), null) },
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Pill("选择", R.drawable.ic_sym_check_circle) { actions.startSelecting(null) }
        }
    }
}

@Composable
private fun Pill(label: String, @DrawableRes icon: Int?, onClick: () -> Unit) {
    Row(
        Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.height(18.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun SelectionBar(selected: Set<String>, essays: List<Essay>, actions: WallActions) {
    val enabled = selected.isNotEmpty()
    Row(
        Modifier.clip(RoundedCornerShape(30.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        var colorOpen by remember { mutableStateOf(false) }
        var copyOpen by remember { mutableStateOf(false) }
        Box {
            BarButton("颜色", R.drawable.ic_sym_color, enabled) { colorOpen = true }
            DropdownMenu(colorOpen, { colorOpen = false }, shape = MenuShape) {
                ColorDots(null, { actions.recolor(selected, it); colorOpen = false }, Modifier.padding(8.dp))
            }
        }
        Box {
            BarButton("复制到随笔", R.drawable.ic_sym_copy, enabled) { copyOpen = true }
            // Second-level menu: a new essay, or one of the existing ones (appended at the end as synced blocks).
            DropdownMenu(copyOpen, { copyOpen = false }, shape = MenuShape) {
                Text("复制 ${selected.size} 条到", Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DropdownMenuItem(text = { Text("新建一篇随笔") }, onClick = { copyOpen = false; actions.copyToEssay(selected, null) })
                if (essays.isNotEmpty()) HorizontalDivider()
                essays.sortedByDescending { it.editedAt }.take(8).forEach { e ->
                    DropdownMenuItem(
                        text = { Text(e.title.ifBlank { "无标题" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        onClick = { copyOpen = false; actions.copyToEssay(selected, e.id) },
                    )
                }
            }
        }
        BarButton("删除", R.drawable.ic_sym_delete, enabled) { actions.delete(selected) }
    }
}

@Composable
private fun BarButton(label: String, @DrawableRes icon: Int, enabled: Boolean, onClick: () -> Unit) {
    // Paperleaf greys nothing with alpha: an unavailable action drops to ink-muted.
    val ink by animateColorAsState(if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, LeafMotion.effects(), label = "bar ink")
    Row(
        Modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(painterResource(icon), null, tint = ink)
        Text(label, style = MaterialTheme.typography.labelLarge, color = ink)
    }
}
