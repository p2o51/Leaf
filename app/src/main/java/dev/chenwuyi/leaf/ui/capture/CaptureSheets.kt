package dev.chenwuyi.leaf.ui.capture

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.chenwuyi.leaf.R
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.Scribble
import dev.chenwuyi.leaf.data.voice.joinTranscript
import dev.chenwuyi.leaf.ui.component.ColorDots
import dev.chenwuyi.leaf.ui.component.PictureView
import dev.chenwuyi.leaf.ui.theme.LeafMotion
import kotlinx.coroutines.delay

/**
 * What the bottom sheet is capturing. Voice is a scribble too: its words land in the same field, to edit
 * before saving. [initial] is text the field starts with, such as words shared from another app.
 */
sealed interface Capture {
    val initial: String get() = ""

    data class Text(override val initial: String = "") : Capture
    data object Voice : Capture
    data class Photo(val picture: Picture, override val initial: String = "") : Capture
}

/**
 * What the sheet holds when [next] arrives while this is still open and unsaved. Words sent to a photo
 * become its words; the sheet itself keeps what was written so far and adds [next]'s words under it. A
 * photo gives way to another photo or to speaking, so it is saved first ([givesWayTo], [CaptureHold]).
 */
fun Capture?.with(next: Capture): Capture = if (this is Capture.Photo && next is Capture.Text) copy(initial = next.initial) else next

/**
 * Whether [next] takes the place of the photo this holds: a scribble has room for one, and only words can join
 * it. An [unreadable] photo holds no place; its words are then like any others, and [next] joins them.
 */
internal fun Capture?.givesWayTo(next: Capture, unreadable: Picture? = null): Boolean =
    this is Capture.Photo && picture != unreadable && next !is Capture.Text && (next as? Capture.Photo)?.picture != picture

/** What the sheet says over a photo that cannot be read. */
internal const val UnreadableHint = "这张照片读不出来"

/** The same for [count] photos that were to go into an essay. */
internal fun unreadableMessage(count: Int): String = if (count == 1) UnreadableHint else "$count 张照片读不出来"

/** The same once the sheet is gone: what became of a scribble whose photo could not be read, [saved] without it or not at all. */
internal fun photoLostMessage(saved: Scribble?): String = if (saved == null) "照片读不出来，没记下来" else "照片读不出来，只记下了文字"

/**
 * What is open in the sheet while more can arrive from outside. A waiting photo that has to give way becomes
 * a scribble of its own, with what was written to it so far, through [keep].
 */
class CaptureHold(private val keep: (text: String, color: NotionColor, photo: Picture) -> Unit) {
    var capture by mutableStateOf<Capture?>(null)
        private set

    /** The sheet open now came over a photo that was saved for it. */
    var keptPhoto by mutableStateOf(false)
        private set

    /** The photo the sheet found it cannot read; it is not saved. */
    private var unreadable: Picture? = null
    private var text = ""
    private var color = NotionColor.Default

    fun open(first: Capture?) {
        capture = first
    }

    fun close() {
        capture = null
    }

    /** The sheet tells what its form holds, so it can be saved from here the moment something else arrives. */
    fun drafted(text: String, color: NotionColor) {
        this.text = text
        this.color = color
    }

    fun cannotRead(photo: Picture?) {
        unreadable = photo
    }

    /** The photo saved to make room turned out unreadable, so the sheet stops saying it was saved. */
    fun photoLost() {
        keptPhoto = false
    }

    fun arrive(next: Capture) {
        val waiting = capture
        val givesWay = waiting.givesWayTo(next, unreadable)
        if (givesWay) {
            keep(text, color, (waiting as Capture.Photo).picture)
            drafted("", NotionColor.Default)
        }
        keptPhoto = givesWay || (keptPhoto && waiting != null)
        capture = waiting.with(next)
    }
}

/** [more] on a line of its own under [draft]. */
internal fun addLine(draft: String, more: String): String = when {
    more.isBlank() -> draft
    draft.isBlank() -> more
    else -> draft.trimEnd() + "\n" + more
}

// Only a picked local photo is worth keeping across recreation; sample and remote pictures never open a sheet.
internal fun Capture?.saved(): String = when (this) {
    // A shared or selected text arrives as the sheet's starting line; keep it too.
    is Capture.Text -> "text:$initial"
    Capture.Voice -> "voice"
    is Capture.Photo -> (picture as? Picture.Local)?.let { "photo:${it.uri}\n$initial" } ?: ""
    null -> ""
}

internal fun captureFrom(saved: String): Capture? = when {
    saved.startsWith("text:") -> Capture.Text(saved.removePrefix("text:"))
    saved == "voice" -> Capture.Voice
    saved.startsWith("photo:") -> saved.removePrefix("photo:").let { Capture.Photo(Picture.Local(it.substringBefore('\n')), it.substringAfter('\n', "")) }
    else -> null
}

internal val CaptureSaver = Saver<Capture?, String>(save = { it.saved() }, restore = ::captureFrom)

/** Paperleaf's PaperSheet: radius-xl on top, on paper-container, flat. */
private val SheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

/**
 * One sheet for every way of adding a scribble: a line of text, a colour, and for photos the picture and a
 * caption. [hint] is a quiet line under the sheet's title (VoiceHint, a photo saved to make room), null
 * almost always. [onDraft] hears what the form holds as it changes. A photo [canRead] turns down is left out,
 * and the sheet says so and goes on as a text one; [onUnreadable] hears which, null for one that
 * can be read.
 */
@Composable
fun CaptureSheet(
    capture: Capture?,
    voice: VoiceSession,
    onDismiss: () -> Unit,
    onSave: (text: String, color: NotionColor, photo: Picture?) -> Unit,
    hint: String? = null,
    onDraft: (text: String, color: NotionColor) -> Unit = { _, _ -> },
    canRead: suspend (Picture) -> Boolean = { true },
    onUnreadable: (Picture?) -> Unit = {},
) {
    val picture = (capture as? Capture.Photo)?.picture
    var unreadable by remember { mutableStateOf<Picture?>(null) }
    LaunchedEffect(picture) {
        if (picture != null) {
            unreadable = picture.takeIf { !canRead(it) }
            onUnreadable(unreadable)
        }
    }
    // After 完成 the sheet stays a moment with a tick and 记下了, then slides away (Paw's SheetFinisher),
    // instead of vanishing the instant the scribble is saved. The scribble itself is saved at once.
    // [finishing] holds the sheet up for the pause; [done] keeps the tick shown through the slide away
    // too, so the form (which would take focus and bring the keyboard back) never returns as it leaves.
    var finishing by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(finishing) {
        if (finishing) {
            delay(LeafMotion.SheetFinishMillis)
            finishing = false
        }
    }
    // One opening of the sheet is one draft. What arrives while it is open (a second share, over an unsaved
    // first) joins the draft; what arrives after it was saved or closed, or in place of a photo that was
    // saved to make room, starts an empty one.
    var draft by rememberSaveable { mutableIntStateOf(0) }
    var last by remember { mutableStateOf<Capture?>(null) }
    if (capture != last) {
        if (last == null || done || (capture != null && last.givesWayTo(capture, unreadable))) draft++
        last = capture
    }
    // A new capture opens on the form, also when it comes during the pause.
    if (capture != null && (done || finishing)) {
        done = false
        finishing = false
    }
    val visible = capture != null || finishing
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(LeafMotion.effects()), exit = fadeOut(LeafMotion.effects())) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim).clickable(interactionSource = null, indication = null, onClick = onDismiss))
        }
        AnimatedVisibility(
            visible,
            // Tablet windows keep the sheet at a writing width instead of stretching it edge to edge.
            Modifier.align(Alignment.BottomCenter).statusBarsPadding().widthIn(max = 640.dp),
            enter = slideInVertically(LeafMotion.expressive()) { it },
            exit = slideOutVertically(LeafMotion.tool()) { it },
        ) {
            // Keep the last capture while the sheet slides away.
            var shown by remember { mutableStateOf<Capture>(Capture.Text()) }
            if (capture != null) shown = capture
            AnimatedContent(
                targetState = done,
                // The form goes at once and the tick settles in as the sheet shrinks to it, so the two never overlap.
                transitionSpec = { fadeIn(LeafMotion.tool()) togetherWith ExitTransition.None using SizeTransform { _, _ -> LeafMotion.expressive() } },
                label = "sheet finish",
            ) { finished ->
                if (finished) {
                    SheetDone()
                } else {
                    SheetBody(shown, draft, voice, hint, unreadable, onDraft) { text, color, photo ->
                        finishing = true
                        done = true
                        onSave(text, color, photo)
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetDone() {
    val keyboard = LocalSoftwareKeyboardController.current
    val pop = remember { Animatable(0.6f) }
    LaunchedEffect(Unit) {
        keyboard?.hide()
        pop.animateTo(1f, LeafMotion.fast())
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(SheetShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }.clip(CircleShape).background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_sym_check), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
        }
        Text("记下了", style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SheetBody(capture: Capture, draft: Int, voice: VoiceSession, hint: String?, unreadable: Picture?, onDraft: (String, NotionColor) -> Unit, onSave: (String, NotionColor, Picture?) -> Unit) {
    // Words that were put in (shared, spoken) leave the cursor after them, where writing goes on.
    fun ending(words: String) = TextFieldValue(words, TextRange(words.length))
    var field by rememberSaveable(draft, stateSaver = TextFieldValue.Saver) { mutableStateOf(ending(capture.initial)) }
    val text = field.text
    var color by rememberSaveable(draft) { mutableStateOf(NotionColor.Default) }
    // Saved with the text, so a rotation does not add the same words again.
    var taken by rememberSaveable(draft) { mutableStateOf(capture.saved()) }
    if (taken != capture.saved()) {
        taken = capture.saved()
        field = ending(addLine(text, capture.initial))
    }
    SideEffect { onDraft(field.text, color) }
    val focus = remember { FocusRequester() }
    val photo = (capture as? Capture.Photo)?.picture?.takeIf { it != unreadable }
    val photoLost = capture is Capture.Photo && photo == null
    val canSave = text.isNotBlank() || photo != null
    val save = { if (canSave) onSave(text, color, photo) }
    val isVoice = capture == Capture.Voice
    // Voice keeps the keyboard down: the hands are on the mic, and the field is only for fixing words.
    LaunchedEffect(capture, photoLost) { if (photo == null && !isVoice) focus.requestFocus() }
    val heard = voice.state as? VoiceState.Heard
    LaunchedEffect(heard?.take) {
        if (heard != null) {
            field = ending(joinTranscript(field.text, heard.text))
            voice.taken()
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(SheetShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .navigationBarsPadding()
            .imePadding()
            // A phone on its side has little left above the keyboard: the rest of the form is scrolled to.
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            when {
                isVoice -> "说一句"
                photo != null -> "这张照片记成涂鸦"
                else -> "写一句"
            },
            style = MaterialTheme.typography.titleMedium,
        )
        val said = listOfNotNull(hint, UnreadableHint.takeIf { photoLost })
        if (said.isNotEmpty()) {
            Text(said.joinToString("，"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (photo != null) {
            PictureView(photo, Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(24.dp)))
        }
        Box(
            // Paperleaf's filled field: paper-high, radius-s.
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            val live = (voice.state as? VoiceState.Listening)?.text ?: (voice.state as? VoiceState.Finishing)?.text
            if (isVoice && !live.isNullOrEmpty()) {
                // What the system recognizer hears while held, after anything already in the field.
                Text(joinTranscript(text, live), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (text.isEmpty() && photo == null) {
                // A photo needs no words: its field stays blank rather than asking for a caption.
                Text(
                    when {
                        isVoice -> "说的话会出现在这里，可以改"
                        else -> "想到什么写什么"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!(isVoice && !live.isNullOrEmpty())) BasicTextField(
                field,
                {
                    field = it
                    // At once, not with the next frame: a share can come in between.
                    onDraft(it.text, color)
                },
                Modifier.fillMaxWidth().focusRequester(focus),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
        }
        // A dot's ring sits 4dp inside its touch target; pulled out, it stands on the field's left edge.
        if (photo == null) ColorDots(color, { color = it }, Modifier.offset(x = (-4).dp))
        if (isVoice) {
            VoiceControls(voice, canSave, save)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = save, enabled = canSave) { Text(ConfirmLabel) }
            }
        }
    }
}
