package dev.chenwuyi.leaf.ui.essay

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.chenwuyi.leaf.R
import dev.chenwuyi.leaf.data.BlockOrder
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.Scribble
import dev.chenwuyi.leaf.data.WallRules
import dev.chenwuyi.leaf.data.sync.SyncStatus
import dev.chenwuyi.leaf.ui.component.BarShade
import dev.chenwuyi.leaf.ui.component.ClearOfBars
import dev.chenwuyi.leaf.ui.component.InputMode
import dev.chenwuyi.leaf.ui.component.PictureView
import dev.chenwuyi.leaf.ui.component.TagChip
import dev.chenwuyi.leaf.ui.component.inputMode
import dev.chenwuyi.leaf.ui.component.scribbleFill
import dev.chenwuyi.leaf.ui.component.scribbleShape
import dev.chenwuyi.leaf.ui.component.scrollEdgeFade
import dev.chenwuyi.leaf.ui.theme.EditorBodyStyle
import dev.chenwuyi.leaf.ui.theme.EditorTitleStyle
import dev.chenwuyi.leaf.ui.theme.EssayHeadlineStyle
import dev.chenwuyi.leaf.ui.theme.LeafMotion
import dev.chenwuyi.leaf.ui.theme.LocalNotionTones
import dev.chenwuyi.leaf.ui.theme.MenuShape
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What the editor needs to know about Notion: whether it is connected at all, the sync engine's state, and
 * whether this essay has changes that have not gone out ([unsent]; offline no run starts to say so).
 */
data class EditorSync(val connected: Boolean, val status: SyncStatus = SyncStatus.Idle, val unsent: Boolean = false)

/**
 * The essay editor, after Craft, laid out like a magazine page: the cover runs edge to edge under the
 * status bar, then the title set large, then a quiet line with the day, the tags and a small sync mark.
 * The bar over it is clear until the title scrolls away, then fills in and takes the title over; it
 * says 同步中 / 已同步到 Notion for a moment after an edit and is otherwise quiet.
 *
 * Title and blocks are edited in place. Enter splits a block, Backspace at the start of one joins it to
 * the one before; BlockTyping keeps the keys and the cursor together over both. A block is moved by its
 * handle (the text block being edited shows one in the margin) or, for photos and rules, by a long press;
 * a long press on a photo that does not move opens its menu instead. On a phone a floating bar sits above
 * the keyboard; a wide pane keeps the same tools in a side panel.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun EssayEditor(
    essay: Essay,
    scribbles: List<Scribble>,
    sync: EditorSync,
    onBack: () -> Unit,
    onChange: (Essay) -> Unit,
    onRemoveBlock: (String) -> Unit,
    modifier: Modifier = Modifier,
    onMoveBlock: (blockId: String, toIndex: Int) -> Unit = { _, _ -> },
    onCover: (Picture?) -> Unit = {},
    // A photo is looked at before it becomes a block; [onUnreadable] hears how many were left out.
    canRead: suspend (Picture) -> Boolean = { true },
    onUnreadable: (Int) -> Unit = {},
    start: EditorStart = EditorStart(),
    onOpenFile: (EssayBlock.Attachment) -> Unit = {},
    onSavePhoto: (EssayBlock.Photo) -> Unit = {},
    // A photo's delete gets its own call: the app holds it back for an undo window, where a block removed
    // by Backspace is just gone.
    onRemovePhoto: (String) -> Unit = onRemoveBlock,
) {
    // 电脑模式 (a hardware keyboard attached) opens the 写作台; 平板模式 keeps the block editor, drag first.
    // 51 can still take one essay to the block editor from the desk's menu.
    var tabletHere by rememberSaveable(essay.id) { mutableStateOf(false) }
    if (inputMode == InputMode.Desktop && !tabletHere) {
        DeskEditor(
            essay = essay,
            scribbles = scribbles,
            sync = sync,
            onBack = onBack,
            onChange = onChange,
            onRemoveBlock = onRemoveBlock,
            onOpenFile = onOpenFile,
            onSavePhoto = onSavePhoto,
            onRemovePhoto = onRemovePhoto,
            onTabletMode = { tabletHere = true },
            modifier = modifier,
        )
        return
    }
    // Typing goes to a local draft first: waiting for Room's round trip would drop fast keystrokes.
    var draft by remember(essay.id) { mutableStateOf(essay) }
    var lastEdit by remember(essay.id) { mutableLongStateOf(0L) }
    val list = rememberLazyListState()
    val drag = remember(list) { BlockDrag(list) }
    var focused by remember(essay.id) { mutableStateOf(start.focus) }
    val newId = { UUID.randomUUID().toString() }
    val send by rememberUpdatedState(onChange)
    val drop by rememberUpdatedState(onRemoveBlock)
    val typing = remember(essay.id) {
        BlockTyping({ draft }, newId) { next, removed ->
            draft = next
            lastEdit = System.currentTimeMillis()
            send(next)
            removed.forEach(drop)
        }
    }
    val moving = typing.transit != null
    // The block being written, which the focus can be a pause behind.
    val writing by remember(typing) { derivedStateOf { typing.heading() ?: focused } }
    LaunchedEffect(essay, lastEdit, drag.draggingId, moving) {
        // Changes from elsewhere (a body loaded from Notion, a photo copied in) are taken once typing
        // pauses; each keystroke restarts the wait, so an update that arrived mid-typing is not lost. A
        // block being dragged keeps the draft's order until it is dropped.
        if (drag.draggingId != null || moving) return@LaunchedEffect
        val wait = AdoptAfterMillis - (System.currentTimeMillis() - lastEdit)
        if (wait > 0) delay(wait)
        if (!EditorEdits.sameContent(essay, draft)) {
            draft = essay
            typing.adopt(essay)
        }
    }
    val edit: (Essay) -> Unit = { next ->
        draft = next
        lastEdit = System.currentTimeMillis()
        onChange(next)
    }

    var focusNext by remember(essay.id) { mutableStateOf<String?>(null) }
    val requesters = remember(essay.id) { mutableStateMapOf<String, FocusRequester>() }
    var panel by remember { mutableStateOf(start.panel) }
    var tab by remember { mutableStateOf(if (start.styleTab) SideTab.Style else SideTab.Insert) }
    var picking by remember { mutableStateOf(false) }
    var outlineOpen by remember { mutableStateOf(start.outline) }
    var captioning by remember(essay.id) { mutableStateOf<String?>(null) }
    // The photo open full screen, by block id.
    var viewing by remember(essay.id) { mutableStateOf(start.photo) }
    val setCaption = { id: String, caption: String ->
        edit(draft.copy(blocks = draft.blocks.map { if (it.id == id && it is EssayBlock.Photo) it.copy(caption = caption.replace("\n", "")) else it }))
    }
    val removePhoto = { id: String ->
        if (viewing == id) viewing = null
        draft = EditorEdits.remove(draft, id)
        lastEdit = System.currentTimeMillis()
        onRemovePhoto(id)
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val keyboardUp = WindowInsets.isImeVisible
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    fun insert(blocks: List<EssayBlock>, focus: String?) {
        edit(EditorEdits.insertAfter(draft, writing, blocks))
        if (focus != null) focusNext = focus
        panel = ToolPanel.None
    }
    // Photos being looked at. Leaving the page meanwhile puts them in as they are, and the store looks at them
    // instead: a slow one is never lost.
    val looking = remember(essay.id) { mutableListOf<() -> Unit>() }
    DisposableEffect(essay.id) {
        onDispose {
            looking.toList().forEach { it() }
            looking.clear()
        }
    }
    fun insertPhotos(photos: List<EssayBlock.Photo>, color: NotionColor = NotionColor.Default) {
        val after = writing
        val putIn = { blocks: List<EssayBlock> -> if (blocks.isNotEmpty()) edit(EditorEdits.insertAfter(draft, after, blocks)) }
        val asTheyAre = { putIn(photos) }
        looking += asTheyAre
        panel = ToolPanel.None
        scope.launch {
            val good = photos.filter { canRead(it.picture) }
            // Not in the middle of a key's move to the next block, or of a drag.
            snapshotFlow { typing.transit == null && drag.draggingId == null }.first { it }
            if (!looking.remove(asTheyAre)) return@launch
            putIn(photos.mapNotNull { if (it in good) it else EditorEdits.withoutPicture(it, color) })
            if (good.size < photos.size) onUnreadable(photos.size - good.size)
        }
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) insertPhotos(listOf(EssayBlock.Photo(newId(), Picture.Local(uri.toString()))))
    }
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onCover(Picture.Local(uri.toString()))
    }
    val onPick: (InsertKind) -> Unit = { kind ->
        when (kind) {
            InsertKind.Photo -> {
                panel = ToolPanel.None
                pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            InsertKind.Scribble -> {
                panel = ToolPanel.None
                picking = true
            }
            InsertKind.Divider -> {
                // A rule, then a line to keep writing on, as Craft does.
                val line = EssayBlock.Paragraph(newId(), "")
                insert(listOf(EssayBlock.Other(newId(), EssayBlock.Divider), line), line.id)
            }
            else -> EditorEdits.blank(kind, newId).let { insert(listOf(it), it.id) }
        }
    }
    val onScribble: (Scribble) -> Unit = { s ->
        when (val block = EditorEdits.fromScribble(s, newId)) {
            null -> {}
            is EssayBlock.Photo -> insertPhotos(listOf(block), s.color)
            else -> insert(listOf(block), block.id)
        }
    }
    LaunchedEffect(focusNext, draft.blocks.size) {
        val id = focusNext ?: return@LaunchedEffect
        requesters[id]?.let {
            runCatching { it.requestFocus() }
            keyboard?.show()
            focusNext = null
        }
    }
    // The cover (or the space the bar takes without one), the title and the date line come before the blocks.
    val headerItems = 3
    val focusOn = { id: String -> runCatching { requesters[id]?.requestFocus(FocusDirection.Enter) }.getOrNull() == true }
    // The block Backspace joins to can lie above the page, without a field: the list is taken there at once,
    // which composes it, rather than leaving the next key nowhere to go.
    val focusNow = { id: String ->
        focusOn(id) || run {
            val at = if (id == BlockTyping.Title) 1 else headerItems + draft.blocks.indexOfFirst { it.id == id }
            scope.launch(start = CoroutineStart.UNDISPATCHED) { list.scrollToItem(at, -with(density) { TopRoom.roundToPx() }) }
            focusOn(id)
        }
    }
    // After Enter the focus follows at the first pause; until then BlockTyping keeps the keys.
    LaunchedEffect(moving) {
        var beat = typing.beat
        var since = 0L
        while (typing.transit != null) {
            val now = withFrameNanos { it } / 1_000_000
            if (since == 0L || beat != typing.beat) {
                since = now
                beat = typing.beat
            }
            if (now - since < BlockTyping.PauseMillis || typing.composing()) continue
            if (typing.land(focusNow)) keyboard?.show() else typing.settle()
        }
    }
    val view = LocalView.current
    // Letters, Enter and Backspace go on where they are; any other key (arrows, shortcuts) is about the field
    // the cursor is seen in, so the focus goes there first.
    val landFirst = { key: KeyEvent ->
        val lands = typing.transit != null && key.type == KeyEventType.KeyDown && !android.view.KeyEvent.isModifierKey(key.nativeKeyEvent.keyCode) &&
            key.key != Key.Enter && key.key != Key.NumPadEnter && key.key != Key.Backspace &&
            (key.isCtrlPressed || key.isMetaPressed || key.isAltPressed || key.utf16CodePoint == 0)
        lands && typing.land(focusNow) && view.dispatchKeyEvent(key.nativeKeyEvent)
    }
    // The insert grid stands in for the keyboard: tapping back into the text brings the keyboard and drops the grid.
    LaunchedEffect(keyboardUp) { if (keyboardUp && panel == ToolPanel.Insert) panel = ToolPanel.None }
    // Back closes what lies over the page before it leaves the essay.
    BackHandler(panel != ToolPanel.None) { panel = ToolPanel.None }
    BackHandler(picking) { picking = false }
    BackHandler(outlineOpen) { outlineOpen = false }

    val flash = rememberSyncFlash(sync, lastEdit)
    val styling = draft.blocks.firstOrNull { it.id == writing?.takeIf { w -> w != BlockTyping.Title } } as? EssayBlock.Paragraph
    val restyle: (String) -> Unit = { type -> styling?.let { edit(EditorEdits.restyle(draft, it.id, type)) } }
    val recolor: (NotionColor) -> Unit = { color -> styling?.let { edit(EditorEdits.recolor(draft, it.id, color)) } }
    val pickable = EditorEdits.pickable(scribbles)
    val byId = scribbles.associateBy { it.id }
    val headings = EditorEdits.headings(draft)
    val cover = essay.cover

    // Drag to reorder: the draft moves live under the finger; Room and Notion hear of it once, on the drop.
    val blockIds = draft.blocks.map { it.id }
    val dragBy by rememberUpdatedState<(Float) -> Unit> { dy ->
        drag.drag(dy, blockIds) { to ->
            val id = drag.draggingId ?: return@drag
            draft = draft.copy(blocks = BlockOrder.move(draft.blocks, id, to))
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    val startDrag by rememberUpdatedState<(String) -> Unit> { id ->
        drag.start(id, draft.blocks.indexOfFirst { it.id == id })
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    val endDrag by rememberUpdatedState<() -> Boolean> {
        // True when the block really moved.
        val id = drag.draggingId
        val to = draft.blocks.indexOfFirst { it.id == id }
        val moved = id != null && to >= 0 && to != drag.startIndex
        if (moved) {
            lastEdit = System.currentTimeMillis()
            onMoveBlock(id!!, to)
        }
        drag.end()
        moved
    }
    val focusManager = LocalFocusManager.current
    val barHeight = 64.dp
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val barPx = with(density) { (barHeight + statusTop).toPx() }
    LaunchedEffect(drag.draggingId) {
        if (drag.draggingId == null) return@LaunchedEffect
        val edge = with(density) { 72.dp.toPx() }
        val speed = with(density) { 14.dp.toPx() }
        while (drag.draggingId != null) {
            withFrameNanos { }
            val step = drag.edgeSpeed(edge, barPx, speed)
            if (step != 0f) {
                val moved = list.scrollBy(step)
                if (moved != 0f) dragBy(moved)
            }
        }
    }

    // The bar fills in once the cover (or, without one, the first lines) has gone under it, and takes
    // the title over once the page's own title has scrolled away.
    val coverUnderBar = with(density) { CoverHeight.toPx() } - barPx + with(density) { statusTop.toPx() }
    val solid by remember(cover != null, coverUnderBar) {
        derivedStateOf {
            // With a cover, from the moment its lower edge reaches the bar: later, and the title is behind the keys.
            val pastTop = if (cover != null) list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > coverUnderBar else list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 8
            if (pastTop) 1f else 0f
        }
    }
    val showTitle by remember { derivedStateOf { list.firstVisibleItemIndex >= 2 } }
    val fill by animateFloatAsState(solid, LeafMotion.effects(), label = "bar")

    // The floating tools' height, card and all: the line being written stays above them, and the last block
    // can always be scrolled clear of them.
    var toolsPx by remember { mutableIntStateOf(0) }

    val keys = Modifier
        .onPreInterceptKeyBeforeSoftKeyboard { key ->
            // The keyboard gets a hardware key before the field does. Just after the focus moved it would still
            // answer for the field before, and Android drops that: such a key goes straight to the new field.
            // So does undo: Gboard's own puts back what it remembers, which can be the words of another block.
            typing.touch()
            val undo = (key.isCtrlPressed || key.isMetaPressed) && (key.key == Key.Z || key.key == Key.Y)
            (undo || typing.justMoved()) && view.dispatchKeyEvent(key.nativeKeyEvent)
        }
        .onPreviewKeyEvent(landFirst)
    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest).then(keys)) {
        // A wide editor pane (a tablet's, beside the list) keeps Craft's side panel instead of the floating bar.
        val wide = maxWidth >= SidePanelFrom
        Row(Modifier.fillMaxSize()) {
            // Edge to edge: only the keyboard pushes the page up; the status and navigation bars lie over it.
            Column(Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(WindowInsets.ime)) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val navBottom = if (keyboardUp) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    val tools = with(density) { toolsPx.toDp() }
                    val clearOfBars = remember(barPx, wide) { ClearOfBars({ barPx }, { if (wide) 0f else toolsPx.toFloat() }) }
                    // The style card opens over the lower half of the page; the paragraph it is for moves up from under it.
                    LaunchedEffect(panel, toolsPx) {
                        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == writing }
                        if (wide || panel != ToolPanel.Style || item == null) return@LaunchedEffect
                        val under = item.offset + item.size - (list.layoutInfo.viewportSize.height - toolsPx)
                        val room = item.offset - barPx
                        if (under > 0 && room > 0) list.animateScrollBy(minOf(under.toFloat(), room), LeafMotion.still())
                    }
                    CompositionLocalProvider(LocalBringIntoViewSpec provides clearOfBars) {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            state = list,
                            contentPadding = PaddingValues(bottom = if (wide) navBottom + 40.dp else maxOf(navBottom + 120.dp, tools + 16.dp)),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (cover != null) {
                                item(key = "cover") {
                                    CoverImage(cover, statusTop + CoverHeight, onPick = { pickCover.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, onRemove = { onCover(null) })
                                }
                            } else {
                                item(key = "top") { Spacer(Modifier.height(statusTop + barHeight - 10.dp)) }
                            }
                            item(key = "title") {
                                Readable(Modifier.padding(top = if (cover != null) 14.dp else 0.dp)) {
                                    val requester = remember(requesters) { FocusRequester().also { requesters[BlockTyping.Title] = it } }
                                    BlockField(
                                        typing,
                                        BlockTyping.Title,
                                        draft.title,
                                        "标题",
                                        EssayHeadlineStyle,
                                        Modifier.focusRequester(requester).onFocusChanged {
                                            if (it.isFocused) focused = null else if (typing.transit?.source == BlockTyping.Title) typing.settle()
                                        }.onPreviewKeyEvent { key ->
                                            key.type == KeyEventType.KeyDown && key.key == Key.Backspace && typing.transit?.source == BlockTyping.Title &&
                                                typing.atStart(BlockTyping.Title) && typing.backspace(BlockTyping.Title, focusNow)
                                        },
                                    )
                                }
                            }
                            item(key = "meta") {
                                Readable(Modifier.padding(bottom = 14.dp)) {
                                    MetaLine(essay, sync, flash)
                                }
                            }
                            items(draft.blocks, key = { it.id }) { block ->
                                val requester = remember(requesters, block.id) { FocusRequester().also { requesters[block.id] = it } }
                                val track = Modifier.focusRequester(requester).onFocusChanged {
                                    // A field reports "not focused" once as it appears; only a caption that had the cursor and
                                    // lost it closes again, or asking for one shut it before a word was written.
                                    val left = !it.isFocused && focused == block.id
                                    if (it.isFocused) focused = block.id else if (typing.transit?.source == block.id) typing.settle()
                                    if (left && captioning == block.id && (block as? EssayBlock.Photo)?.caption.isNullOrEmpty()) captioning = null
                                }
                                val dragging = drag.draggingId == block.id
                                val lift = if (dragging) {
                                    Modifier.zIndex(1f).graphicsLayer {
                                        translationY = drag.offset
                                        scaleX = 1.02f
                                        scaleY = 1.02f
                                    }
                                } else {
                                    // Blocks re-flow (Enter splitting a paragraph, a neighbour swapping under a drag) in the
                                    // still tempo: no bounce under the text while writing.
                                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = LeafMotion.still())
                                }
                                // Photos and rules move on a long press; text keeps its long press for selecting words.
                                val letGo = { if (!endDrag() && block is EssayBlock.Photo) captioning = MenuFor + block.id }
                            val longPressDrag = if (block is EssayBlock.Photo || (block is EssayBlock.Other && BlockOrder.movable(block))) {
                                    Modifier.pointerInput(block.id) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { startDrag(block.id) },
                                            onDragEnd = letGo,
                                            // Let go without moving, the lift is taken by the tap handler on the same picture, and
                                            // Compose reports that as a cancel; the menu never opened.
                                            onDragCancel = letGo,
                                        ) { change, amount ->
                                            change.consume()
                                            dragBy(amount.y)
                                        }
                                    }
                                } else {
                                    Modifier
                                }
                                Readable(lift) {
                                    if (dragging) DragPaper(block, byId)
                                    when (block) {
                                        is EssayBlock.Paragraph -> TextBlock(
                                            block,
                                            if (block.type == "numbered_list_item") EditorEdits.numberOf(draft, block.id) else 0,
                                            typing,
                                            track.onPreviewKeyEvent { key ->
                                                // Backspace at the start joins the block to the one before, or removes it when
                                                // it is empty, as in Craft.
                                                key.type == KeyEventType.KeyDown && key.key == Key.Backspace && typing.atStart(block.id) && typing.backspace(block.id, focusNow)
                                            },
                                            // A page with nothing on it yet says where the words go, as the 写作台 does.
                                            opening = draft.blocks.size == 1,
                                        )
                                        is EssayBlock.Photo -> PhotoBlock(
                                            block,
                                            captionOpen = captioning == block.id || block.caption.isNotEmpty(),
                                            menuOpen = captioning == MenuFor + block.id,
                                            pictureModifier = longPressDrag.pointerInput(block.id) {
                                                // Only a short tap opens it: a held press belongs to the drag and the menu.
                                                detectTapGestures(onPress = {
                                                    val at = System.currentTimeMillis()
                                                    if (tryAwaitRelease() && System.currentTimeMillis() - at < viewConfiguration.longPressTimeoutMillis) {
                                                        // As with the outline: the cursor's handle would float over the photo.
                                                        focusManager.clearFocus()
                                                        viewing = block.id
                                                    }
                                                })
                                            },
                                            captionModifier = track,
                                            onMenuDismiss = { captioning = null },
                                            onCaptionStart = {
                                                captioning = block.id
                                                focusNext = block.id
                                            },
                                            onCaption = { caption -> setCaption(block.id, caption) },
                                            onSave = {
                                                captioning = null
                                                onSavePhoto(block)
                                            },
                                            onRemove = {
                                                captioning = null
                                                removePhoto(block.id)
                                            },
                                        )
                                        is EssayBlock.SyncedScribble -> SyncedScribbleBlock(byId[block.scribbleId])
                                        is EssayBlock.Attachment -> AttachmentBlock(block) { onOpenFile(block) }
                                        is EssayBlock.Other -> when (block.type) {
                                            EssayBlock.Divider -> HorizontalDivider(
                                                longPressDrag.fillMaxWidth().padding(vertical = 14.dp),
                                                thickness = 1.dp,
                                                // Paperleaf's rule token, the one hairline it keeps.
                                                color = MaterialTheme.colorScheme.outlineVariant,
                                            )
                                            // The bar's 目录 key is the one way to the outline; a second key in the text
                                            // only made two of them. The block stays in Notion, untouched.
                                            EssayBlock.TableOfContents -> Unit
                                            else -> Text(
                                                "Notion 里的「${block.type}」块，Leaf 先不改它",
                                                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(14.dp),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    // The text block being edited shows its handle in the margin; dragging it moves the block.
                                    // One holding more in Notion than Leaf can write back (children, formatting) has none.
                                    if (block is EssayBlock.Paragraph && BlockOrder.movable(block)) {
                                        val handle by animateFloatAsState(if (writing == block.id || dragging) 1f else 0f, LeafMotion.effects(), label = "handle")
                                        if (handle > 0f) {
                                            // Centred on the first line, whatever the block's size, tint and text scale. A line's own
                                            // height is about 1.2 of its type size once the leading outside it is trimmed.
                                            val lineMiddle = with(density) { (styleFor(block.type).fontSize * 0.6f).toDp() } +
                                                (if (block.type.startsWith("heading")) 8.dp else 0.dp) + (if (block.color != NotionColor.Default) 8.dp else 0.dp)
                                            Box(
                                                Modifier
                                                    .align(Alignment.TopStart)
                                                    .offset(x = (-26).dp, y = lineMiddle - 14.dp)
                                                    // Takes no room of its own: it is taller than a line, and a one-line block
                                                    // grew by it, pushing the page down each time it got the cursor.
                                                    .layout { measurable, constraints ->
                                                        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity))
                                                        layout(0, 0) { placeable.place(0, 0) }
                                                    }
                                                    .size(24.dp, 28.dp)
                                                    .graphicsLayer { alpha = handle }
                                                    .pointerInput(block.id) {
                                                        detectDragGestures(
                                                            onDragStart = { startDrag(block.id) },
                                                            onDragEnd = { endDrag() },
                                                            onDragCancel = { endDrag() },
                                                        ) { change, amount ->
                                                            change.consume()
                                                            dragBy(amount.y)
                                                        }
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(painterResource(R.drawable.ic_sym_drag_indicator), "拖动这一段", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    EditorTopBar(
                        title = draft.title,
                        flash = flash,
                        showTitle = showTitle,
                        fill = fill,
                        overCover = cover != null,
                        hasOutline = headings.isNotEmpty(),
                        hasCover = cover != null,
                        onBack = onBack,
                        onOutline = {
                            // The cursor's handle is drawn over everything, so it goes before the outline comes.
                            focusManager.clearFocus()
                            outlineOpen = true
                        },
                        onPickCover = { pickCover.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onRemoveCover = { onCover(null) },
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                    if (!wide) {
                        // With the insert grid up, the grid covers the navigation bar, so the bar drops its own
                        // inset; it moves on the grid's spring rather than jumping.
                        val barNav by animateDpAsState(if (panel == ToolPanel.Insert) 0.dp else navBottom, LeafMotion.tool(), label = "barNav")
                        Column(
                            Modifier.align(Alignment.BottomCenter).onSizeChanged { toolsPx = it.height }.padding(bottom = barNav).padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AnimatedVisibility(
                                panel == ToolPanel.Style,
                                // Still zone: the card settles without overshoot, its alpha on effects.
                                enter = fadeIn(LeafMotion.effects()) + scaleIn(LeafMotion.still(), initialScale = 0.9f, transformOrigin = TransformOrigin(0.5f, 1f)),
                                exit = fadeOut(LeafMotion.effects()) + scaleOut(LeafMotion.still(), targetScale = 0.9f, transformOrigin = TransformOrigin(0.5f, 1f)),
                            ) {
                                StyleControls(
                                    styling,
                                    restyle,
                                    recolor,
                                    Modifier
                                        .widthIn(max = 460.dp)
                                        .clip(RoundedCornerShape(28.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .padding(16.dp),
                                )
                            }
                            EditorToolbar(
                                panel = panel,
                                keyboardUp = keyboardUp,
                                onPanel = { next ->
                                    if (next == ToolPanel.Insert) keyboard?.hide()
                                    panel = next
                                },
                                onPhoto = { onPick(InsertKind.Photo) },
                                onScribble = { onPick(InsertKind.Scribble) },
                                onHideKeyboard = {
                                    panel = ToolPanel.None
                                    keyboard?.hide()
                                },
                            )
                        }
                    }
                }
                if (!wide) {
                    AnimatedVisibility(
                        panel == ToolPanel.Insert,
                        enter = expandVertically(LeafMotion.still(), expandFrom = Alignment.Top),
                        exit = shrinkVertically(LeafMotion.still(), shrinkTowards = Alignment.Top),
                    ) {
                        // Edge to edge: the sheet and its scrolling rows run under the gesture bar; only the end of
                        // the rows is padded clear of it (51, 2026-11-02: the rows used to stop short above it).
                        val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                        val rows = rememberScrollState()
                        InsertGrid(
                            pickable,
                            onPick,
                            onScribble,
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .heightIn(max = 340.dp + navInset)
                                .scrollEdgeFade(rows, bottom = 0.dp)
                                .verticalScroll(rows)
                                .padding(20.dp)
                                .padding(bottom = navInset),
                        )
                    }
                }
            }
            if (wide) {
                SidePanel(tab, { tab = it }, Modifier.width(300.dp).fillMaxHeight()) { shown ->
                    when (shown) {
                        SideTab.Insert -> InsertGrid(pickable, onPick, onScribble, scribblesStacked = true)
                        SideTab.Style -> StyleControls(styling, restyle, recolor)
                    }
                }
            }
        }
        PhotoViewer(
            photo = viewing?.let { id -> draft.blocks.firstOrNull { it.id == id } as? EssayBlock.Photo },
            onDismiss = { viewing = null },
            onCaption = { caption -> viewing?.let { setCaption(it, caption) } },
            onSave = { (draft.blocks.firstOrNull { it.id == viewing } as? EssayBlock.Photo)?.let(onSavePhoto) },
            onDelete = { viewing?.let(removePhoto) },
        )
        OutlinePanel(
            open = outlineOpen,
            headings = headings,
            onDismiss = { outlineOpen = false },
            onPick = { id ->
                outlineOpen = false
                val at = draft.blocks.indexOfFirst { it.id == id }
                if (at >= 0) {
                    scope.launch {
                        list.animateScrollToItem(headerItems + at)
                        // Clear of the bar lying over the top of the list.
                        list.animateScrollBy(-barPx, LeafMotion.still())
                    }
                }
            },
        )
        ScribblePicker(
            open = picking,
            scribbles = pickable,
            onDismiss = { picking = false },
            onPick = { s ->
                picking = false
                onScribble(s)
            },
        )
    }
}

/** Where the editor's tools start. Always closed in the app; the screenshot tests open a panel straight away. */
data class EditorStart(val panel: ToolPanel = ToolPanel.None, val focus: String? = null, val styleTab: Boolean = false, val outline: Boolean = false, val photo: String? = null)

private enum class SideTab(val label: String) { Insert("插入"), Style("样式") }

// The photo whose menu is open is kept in the same slot as the one being captioned, marked with this.
private const val MenuFor = "menu:"

private val CoverHeight = 248.dp

/** One reading column: full width on a phone, a centred 720dp measure on a tablet, the page's side margins. */
@Composable
private fun Readable(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
    Box(modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 28.dp), content = content)
}

/**
 * 同步中 after an edit, then 已同步到 Notion for three seconds once a sync run has finished, then
 * nothing. A run that never starts (offline with nothing to say) clears it too. Null when quiet.
 */
@Composable
internal fun rememberSyncFlash(sync: EditorSync, lastEdit: Long): String? {
    var flash by remember { mutableStateOf<String?>(null) }
    var sawRun by remember { mutableStateOf(false) }
    val status by rememberUpdatedState(sync.status)
    LaunchedEffect(lastEdit) {
        if (lastEdit == 0L || !sync.connected) return@LaunchedEffect
        flash = Syncing
        delay(SyncStartsWithinMillis)
        if (!sawRun && status !is SyncStatus.Running) flash = null
    }
    LaunchedEffect(sync.status) {
        if (flash == null && !sawRun) return@LaunchedEffect
        when (val s = sync.status) {
            SyncStatus.Running -> {
                sawRun = true
                flash = Syncing
            }
            SyncStatus.Idle -> if (sawRun) {
                sawRun = false
                flash = Synced
                delay(FlashMillis)
                flash = null
            }
            is SyncStatus.Waiting, is SyncStatus.NeedsAttention -> {
                sawRun = false
                flash = if (s is SyncStatus.Waiting) "稍后再同步" else "同步出了问题，去设置看看"
                delay(FlashMillis)
                flash = null
            }
        }
    }
    // A run can end with this essay's newest words still waiting: typed meanwhile, or stepped over.
    return if (flash == Synced && sync.unsent) Unsent else flash
}

/** The small mark under the title: its icon and its word. */
internal fun syncMark(sync: EditorSync, flash: String?): Pair<Int, String> = when {
    !sync.connected -> R.drawable.ic_sym_cloud_off to "示例数据"
    sync.status is SyncStatus.NeedsAttention -> R.drawable.ic_sym_error to "需要处理"
    sync.status is SyncStatus.Running || flash == Syncing -> R.drawable.ic_sym_sync to "同步中"
    sync.unsent -> R.drawable.ic_sym_sync to Unsent
    sync.status is SyncStatus.Waiting -> R.drawable.ic_sym_sync to "稍后同步"
    else -> R.drawable.ic_sym_cloud_done to Synced
}

/** The 写作台's one word about sync: silent when there is nothing to say. */
internal fun deskSyncWord(sync: EditorSync, flash: String?): String = when {
    flash != null -> flash
    !sync.connected -> "只存在本机"
    sync.unsent -> Unsent
    else -> ""
}

internal const val Syncing = "同步中…"
private const val Synced = "已同步到 Notion"
private const val Unsent = "等待同步"
private const val FlashMillis = 3_000L
private const val SyncStartsWithinMillis = 15_000L

/** Clear over the cover, filling in with the page's colour as [fill] goes to 1; back, then a quiet middle, then 目录 and ⋮. */
@Composable
private fun EditorTopBar(
    title: String,
    flash: String?,
    showTitle: Boolean,
    fill: Float,
    overCover: Boolean,
    hasOutline: Boolean,
    hasCover: Boolean,
    onBack: () -> Unit,
    onOutline: () -> Unit,
    onPickCover: () -> Unit,
    onRemoveCover: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val surface = MaterialTheme.colorScheme.surfaceContainerLowest
    // Over a picture the keys sit on small discs so they read on any cover; the discs fade as the bar fills.
    val disc = if (overCover) surface.copy(alpha = 0.78f * (1f - fill)) else Color.Transparent
    Column(modifier) {
        Row(Modifier.fillMaxWidth().drawBehind { drawRect(surface.copy(alpha = fill)) }.statusBarsPadding().height(64.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BarKey(disc, onBack) { Icon(painterResource(R.drawable.ic_sym_back), "返回") }
            Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                val line = flash ?: if (showTitle) title.ifBlank { "无标题" } else ""
                AnimatedContent(
                    targetState = line to (flash != null),
                    transitionSpec = {
                        (fadeIn(LeafMotion.effects()) + slideInVertically(LeafMotion.still()) { it / 2 }) togetherWith
                            (fadeOut(LeafMotion.effects()) + slideOutVertically(LeafMotion.still()) { -it / 2 })
                    },
                    contentAlignment = Alignment.Center,
                    label = "bar line",
                ) { (text, isFlash) ->
                    if (isFlash) {
                        Text(
                            text,
                            Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)).padding(horizontal = 12.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    } else if (text.isNotEmpty()) {
                        Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (hasOutline) BarKey(disc, onOutline) { Icon(painterResource(R.drawable.ic_sym_list), "目录") }
            Box {
                var menu by remember { mutableStateOf(false) }
                BarKey(disc, { menu = true }) { Icon(painterResource(R.drawable.ic_sym_more_vertical), "更多") }
                DropdownMenu(menu, onDismissRequest = { menu = false }, shape = MenuShape) {
                    DropdownMenuItem(
                        text = { Text(if (hasCover) "换封面" else "添加封面") },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_sym_image), null) },
                        onClick = {
                            menu = false
                            onPickCover()
                        },
                    )
                    if (hasCover) {
                        DropdownMenuItem(
                            text = { Text("移除封面") },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_sym_image_off), null) },
                            onClick = {
                                menu = false
                                onRemoveCover()
                            },
                        )
                    }
                }
            }
        }
        BarShade(surface, Modifier.graphicsLayer { alpha = fill })
    }
}

@Composable
private fun BarKey(disc: Color, onClick: () -> Unit, icon: @Composable () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.padding(2.dp).clip(CircleShape).background(disc)) { icon() }
}

/** The cover, edge to edge and under the status bar; a tap offers to change or remove it. */
@Composable
private fun CoverImage(cover: Picture, height: androidx.compose.ui.unit.Dp, onPick: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        PictureView(cover, Modifier.fillMaxWidth().height(height).clickable(onClickLabel = "封面") { menu = true })
        DropdownMenu(menu, onDismissRequest = { menu = false }, shape = MenuShape) {
            DropdownMenuItem(text = { Text("换封面") }, leadingIcon = { Icon(painterResource(R.drawable.ic_sym_image), null) }, onClick = { menu = false; onPick() })
            DropdownMenuItem(text = { Text("移除封面") }, leadingIcon = { Icon(painterResource(R.drawable.ic_sym_image_off), null) }, onClick = { menu = false; onRemove() })
        }
    }
}

/** Under the title: the day it was written, its tags, and a small mark for where it stands with Notion. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetaLine(essay: Essay, sync: EditorSync, flash: String?) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val day = (essay.createdAt ?: essay.editedAt).atZone(ZoneId.systemDefault()).toLocalDate()
        Text(fullDay(day), Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelMedium, color = quiet)
        essay.tags.forEach { TagChip(it, Modifier.align(Alignment.CenterVertically)) }
        val (icon, label) = syncMark(sync, flash)
        Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
            // Ink-muted as it is: Paperleaf greys no text with alpha.
            Icon(painterResource(icon), null, Modifier.size(13.dp), tint = quiet)
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = quiet)
        }
    }
}

private fun fullDay(day: LocalDate): String =
    if (day.year == LocalDate.now().year) WallRules.dayLabel(day) else "${day.year}年${WallRules.dayLabel(day)}"

/** The outline, a sheet pulled in from the right edge over a scrim; a heading takes the page to it. */
@Composable
private fun OutlinePanel(open: Boolean, headings: List<EssayBlock.Paragraph>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(open, enter = fadeIn(LeafMotion.effects()), exit = fadeOut(LeafMotion.effects())) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim).clickable(interactionSource = null, indication = null, onClick = onDismiss))
        }
        AnimatedVisibility(
            open,
            Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally(LeafMotion.still()) { it },
            exit = slideOutHorizontally(LeafMotion.still()) { it },
        ) {
            Column(
                Modifier
                    .fillMaxHeight()
                    // fillMaxWidth fixes the width, so a cap after it does nothing until the content is let loose again.
                    .fillMaxWidth(0.8f)
                    .wrapContentWidth(Alignment.End)
                    .widthIn(max = 340.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .statusBarsPadding()
                    .padding(top = 16.dp),
            ) {
                Text("目录", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                if (headings.isEmpty()) {
                    Text("这篇还没有标题", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // The list scrolls under the gesture bar; its end is padded clear of it.
                val rows = rememberLazyListState()
                LazyColumn(Modifier.scrollEdgeFade(rows, bottom = 0.dp), state = rows, contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())) {
                    items(headings, key = { it.id }) { h ->
                        val level = when (h.type) { "heading_1" -> 0; "heading_2" -> 1; else -> 2 }
                        Text(
                            h.text,
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onPick(h.id) }
                                .padding(start = 16.dp + 16.dp * level, end = 16.dp, top = 11.dp, bottom = 11.dp),
                            style = if (level == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                            color = if (level == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** The tablet's right-hand panel, Craft's Insert and Format tabs: always there, so nothing covers the page. */
@Composable
private fun SidePanel(tab: SideTab, onTab: (SideTab) -> Unit, modifier: Modifier, content: @Composable (SideTab) -> Unit) {
    Column(
        modifier.background(MaterialTheme.colorScheme.surfaceContainer).statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SideTab.entries.forEach { t ->
                val on = t == tab
                val fill by animateColorAsState(if (on) MaterialTheme.colorScheme.surfaceContainerLowest else Color.Transparent, LeafMotion.effects(), label = "side tab")
                Text(
                    t.label,
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(fill)
                        .clickable(role = Role.Tab) { onTab(t) }
                        .semantics { selected = on }
                        .padding(vertical = 10.dp),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                )
            }
        }
        // The tiles scroll under the gesture bar; their end is padded clear of it.
        val scroll = rememberScrollState()
        Box(Modifier.weight(1f).fillMaxWidth().scrollEdgeFade(scroll, bottom = 0.dp).verticalScroll(scroll).navigationBarsPadding().padding(bottom = 12.dp)) {
            AnimatedContent(tab, transitionSpec = { fadeIn(LeafMotion.effects()) togetherWith fadeOut(LeafMotion.effects()) }, label = "side") { content(it) }
        }
    }
}

private val SidePanelFrom = 760.dp

private const val AdoptAfterMillis = 1_500L

// How far down the page a block is put when the cursor has to be taken to it: clear of the bar over the list.
private val TopRoom = 160.dp

/**
 * The paper a dragged block is lifted on: its own shape, and for bare text a sheet a little larger than the
 * words. The shadow used to be cast by the whole row, page margins and all, and showed through as a grey frame.
 */
@Composable
private fun BoxScope.DragPaper(block: EssayBlock, scribbles: Map<String, Scribble>) {
    val bare = block is EssayBlock.Other || (block is EssayBlock.Paragraph && block.color == NotionColor.Default)
    val shape = when (block) {
        is EssayBlock.Photo -> RoundedCornerShape(24.dp)
        is EssayBlock.SyncedScribble -> scribbles[block.scribbleId]?.let { scribbleShape(it) } ?: RoundedCornerShape(16.dp)
        is EssayBlock.Attachment -> RoundedCornerShape(20.dp)
        else -> RoundedCornerShape(18.dp)
    }
    val grow = if (bare) 10.dp else 0.dp
    Box(
        Modifier
            .matchParentSize()
            .layout { measurable, constraints ->
                val by = grow.roundToPx()
                val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth + by * 2, constraints.maxHeight + by * 2))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(-by, -by) }
            }
            .shadow(8.dp, shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest, shape),
    )
}

@Composable
private fun TextBlock(block: EssayBlock.Paragraph, number: Int, typing: BlockTyping, modifier: Modifier, opening: Boolean = false) {
    val tones = LocalNotionTones.current
    val tinted = block.color != NotionColor.Default
    val style = styleFor(block.type)
    val frame = if (tinted) Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(tones.fill(block.color)).padding(horizontal = 14.dp, vertical = 8.dp) else Modifier.fillMaxWidth()
    val bar = MaterialTheme.colorScheme.primary
    Row(frame.padding(top = if (block.type.startsWith("heading")) 8.dp else 0.dp), verticalAlignment = Alignment.Top) {
        when (block.type) {
            "bulleted_list_item" -> Text("•", style = style, modifier = Modifier.width(24.dp), textAlign = TextAlign.Center)
            "numbered_list_item" -> Text("$number.", style = style, modifier = Modifier.width(28.dp))
        }
        val quote = if (block.type == "quote") {
            // Drawn rather than laid out, so the bar is exactly as tall as the quote however many lines it runs.
            Modifier.drawBehind { drawRoundRect(bar, size = Size(3.dp.toPx(), size.height), cornerRadius = CornerRadius(2.dp.toPx())) }.padding(start = 16.dp)
        } else {
            Modifier
        }
        Box(Modifier.weight(1f).then(quote)) {
            BlockField(typing, block.id, block.text, if (opening && block.type == "paragraph") "开始写…" else placeholderFor(block.type), style, modifier)
        }
    }
}

/** Heading sizes step down from the essay title, so a 大标题 inside the essay never reads as its title. */
@Composable
private fun styleFor(type: String): TextStyle = when (type) {
    "heading_1" -> EditorTitleStyle.copy(fontSize = 25.sp, lineHeight = 34.sp)
    "heading_2" -> EditorTitleStyle.copy(fontSize = 22.sp, lineHeight = 30.sp)
    "heading_3" -> EditorTitleStyle.copy(fontSize = 19.sp, lineHeight = 28.sp)
    "quote" -> EditorBodyStyle.copy(fontStyle = FontStyle.Italic)
    else -> EditorBodyStyle
}

private fun placeholderFor(type: String): String = when (type) {
    "heading_1" -> "大标题"
    "heading_2" -> "标题"
    "heading_3" -> "小标题"
    "bulleted_list_item", "numbered_list_item" -> "列表"
    "quote" -> "引用"
    else -> ""
}

/**
 * Holds back a field's wish to scroll the page to its cursor while [still]: after Enter the focused field is
 * the one above the writing, and its wish would take the page away from the line being written.
 */
private data class KeepPageStill(private val still: () -> Boolean) : ModifierNodeElement<KeepPageStill.Node>() {
    class Node(var still: () -> Boolean) : Modifier.Node(), BringIntoViewModifierNode {
        override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
            if (still()) return
            val at = requireLayoutCoordinates().localPositionOf(childCoordinates, Offset.Zero)
            bringIntoView { boundsProvider()?.translate(at) }
        }
    }

    override fun create() = Node(still)

    override fun update(node: Node) {
        node.still = still
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "keepPageStill"
    }
}

/** The title or a text block. Its text is [BlockTyping]'s, which also decides what an edit does to the essay. */
@Composable
private fun BlockField(typing: BlockTyping, id: String, value: String, placeholder: String, style: TextStyle, modifier: Modifier = Modifier) {
    val state = remember(typing, id) { typing.stateOf(id, value) }
    val rules = remember(typing, id) { typing.rules(id) }
    LaunchedEffect(state) { snapshotFlow { state.text.toString() }.collect { typing.follow(id, it) } }
    var height by remember { mutableIntStateOf(0) }
    var lines by remember { mutableStateOf<() -> TextLayoutResult?>({ null }) }
    // The caret while the keys are already for this block and the focus is not here yet.
    val caret = { typing.caretIn(id)?.let { at -> lines()?.let { it.getCursorRect(at.coerceAtMost(it.layoutInput.text.length)) } } }
    val inView = remember { BringIntoViewRequester() }
    LaunchedEffect(typing) { snapshotFlow { caret() }.collect { if (it != null) inView.bringIntoView(it) } }
    val ink = MaterialTheme.colorScheme.primary
    // The block with the focus stays composed however far the page is scrolled: without its field, the next
    // keys would go to whatever the system focuses instead.
    var focused by remember { mutableStateOf(false) }
    val row = LocalPinnableContainer.current
    if (focused) {
        DisposableEffect(row) {
            val pin = row?.pin()
            onDispose { pin?.release() }
        }
    }
    Box {
        if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(
            state,
            // While it holds the lines of the blocks after it, it does not show them: they are drawn below already.
            Modifier.onFocusChanged { focused = it.isFocused }.then(KeepPageStill { typing.transit?.source == id }).drawWithContent { if (typing.transit?.source == id) clipRect { this@drawWithContent.drawContent() } else drawContent() }.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                if (typing.transit?.source != id || height == 0) height = placeable.height
                layout(placeable.width, minOf(height, placeable.height)) { placeable.place(0, 0) }
            }.then(modifier).fillMaxWidth().bringIntoViewRequester(inView).drawWithContent {
                drawContent()
                caret()?.let { drawLine(ink, it.topCenter, it.bottomCenter, 2.dp.toPx()) }
            },
            inputTransformation = rules,
            textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(ink),
            onTextLayout = { lines = it },
        )
    }
}

@Composable
private fun PlainField(value: String, placeholder: String, style: TextStyle, modifier: Modifier = Modifier, onValue: (String) -> Unit) {
    Box {
        if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(
            value,
            onValue,
            modifier.fillMaxWidth(),
            textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        )
    }
}

/**
 * A photo as it reads: just the picture, and its caption under it when it has one. A long press either
 * drags it ([pictureModifier]) or, let go in place, opens its menu (PhotoMenuItems); a tap opens it full screen.
 */
@Composable
private fun PhotoBlock(
    block: EssayBlock.Photo,
    captionOpen: Boolean,
    menuOpen: Boolean,
    pictureModifier: Modifier,
    captionModifier: Modifier,
    onMenuDismiss: () -> Unit,
    onCaptionStart: () -> Unit,
    onCaption: (String) -> Unit,
    onSave: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            PictureView(block.picture, pictureModifier.fillMaxWidth().heightIn(min = 160.dp).height(220.dp).clip(RoundedCornerShape(24.dp)))
            DropdownMenu(menuOpen, onDismissRequest = onMenuDismiss, shape = MenuShape) {
                PhotoMenuItems(block.caption.isNotEmpty(), onCaption = onCaptionStart, onSave = onSave, onDelete = onRemove)
            }
        }
        AnimatedVisibility(captionOpen, enter = fadeIn(LeafMotion.effects()) + expandVertically(LeafMotion.still()), exit = fadeOut(LeafMotion.effects()) + shrinkVertically(LeafMotion.still())) {
            PlainField(block.caption, "写一句标注", MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant), captionModifier, onCaption)
        }
    }
}

/** The wall's scribbles to drop into the essay, newest first; tapping one inserts a copy in its colour. */
@Composable
private fun ScribblePicker(open: Boolean, scribbles: List<Scribble>, onDismiss: () -> Unit, onPick: (Scribble) -> Unit) {
    val tones = LocalNotionTones.current
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(open, enter = fadeIn(LeafMotion.effects()), exit = fadeOut(LeafMotion.effects())) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim).clickable(interactionSource = null, indication = null, onClick = onDismiss))
        }
        AnimatedVisibility(
            open,
            // A writing width on tablets, as the capture sheet has, instead of edge to edge.
            Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp),
            // The sheet slides as one piece: unrolled from its bottom edge it had a square top and no title until the end.
            enter = slideInVertically(LeafMotion.still()) { it },
            exit = slideOutVertically(LeafMotion.still()) { it },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp + navInset)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(start = 20.dp, top = 20.dp, end = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("插入涂鸦", style = MaterialTheme.typography.titleMedium)
                if (scribbles.isEmpty()) {
                    Text("涂鸦墙还是空的", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // The rows scroll under the gesture bar; the list's end is padded clear of it.
                val rows = rememberLazyListState()
                LazyColumn(Modifier.scrollEdgeFade(rows, bottom = 0.dp), state = rows, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 20.dp + navInset)) {
                    items(scribbles, key = { it.id }) { s ->
                        Row(
                            Modifier.fillMaxWidth().clip(scribbleShape(s)).background(tones.fill(s.color)).clickable { onPick(s) }.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            s.photo?.let { PictureView(it, Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))) }
                            Text(s.text.ifBlank { "照片" }, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}

/** A synced block renders from the live scribble: recolour or edit it on the wall and it changes here too. */
/** A Notion file, PDF, video or audio block: its name and kind; a tap opens it in whatever app handles it. */
@Composable
internal fun AttachmentBlock(block: EssayBlock.Attachment, onOpen: () -> Unit) {
    val icon = when (block.type) {
        "pdf" -> R.drawable.ic_sym_pdf
        "video" -> R.drawable.ic_sym_movie
        "audio" -> R.drawable.ic_sym_audiotrack
        else -> R.drawable.ic_sym_article
    }
    val kind = when (block.type) {
        "pdf" -> "PDF"
        "video" -> "视频"
        "audio" -> "音频"
        else -> block.name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 5 && it != block.name }?.uppercase() ?: "文件"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Column(Modifier.weight(1f)) {
            Text(block.name.ifBlank { "附件" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(kind, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(painterResource(R.drawable.ic_sym_open_in_new), "打开", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SyncedScribbleBlock(scribble: Scribble?) {
    if (scribble == null) {
        Text(
            "原涂鸦已删除",
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(14.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(
        // On the page a scribble is the same paper-container leaf as on the wall.
        Modifier.fillMaxWidth().clip(scribbleShape(scribble)).background(scribbleFill(scribble)).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        scribble.photo?.let { PictureView(it, Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(16.dp))) }
        if (scribble.text.isNotBlank()) Text(scribble.text, style = EditorBodyStyle.copy(fontSize = EditorBodyStyle.fontSize * 0.9f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_sym_sync), null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                " 同步块 · 涂鸦墙 " + WallRules.dayLabel(scribble.createdAt.atZone(ZoneId.systemDefault()).toLocalDate()),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
