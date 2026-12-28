package dev.chenwuyi.leaf.ui.essay

import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.delete
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock

/**
 * Where the block editor's keystrokes go.
 *
 * Every block is a text field of its own, so the cursor moves from field to field, and two things can take a
 * letter typed around such a move. A block made by Enter has no field until it has been composed, a frame or
 * two later. And the keyboard, which sees a hardware key before the app does, is connected to one field at a
 * time: what it is still working on when the focus moves is thrown away by Android.
 *
 * So Enter does not leave the field it was typed in: that field keeps the newline and whatever is typed after
 * it, and its lines stand for the block and the ones split off it ([Transit]). The essay is right after every
 * key, and the page draws the caret where it belongs ([caretIn]). The focus follows at the first pause ([land]).
 *
 * The fields hold their text themselves ([TextFieldState]), so a second key in the same frame acts on what
 * the first one left, not on the text last drawn.
 */
internal class BlockTyping(
    private val essay: () -> Essay,
    private val newId: () -> String,
    private val commit: (next: Essay, removed: List<String>) -> Unit,
) {
    /**
     * The field [source] is ahead of the cursor's move: after its first [head] characters, its lines are the
     * blocks [ids]. [after] is what the last of them held already (Enter in the title goes on in front of the
     * first paragraph's words).
     */
    data class Transit(val source: String, val ids: List<String>, val head: Int = 0, val after: String = "")

    var transit by mutableStateOf<Transit?>(null)
        private set

    /** Counts keys and edits, to tell a pause. */
    var beat = 0
        private set

    private var movedAt = 0L

    private val states = HashMap<String, TextFieldState>()

    fun stateOf(id: String, text: String): TextFieldState = states.getOrPut(id) { TextFieldState(text) }

    /** The block the next key lands in, while that is not the focused one. */
    fun heading(): String? = transit?.let { t -> t.ids.getOrNull(lineAt(t).first) }

    /** Where to draw the caret in [id]: only while the keys are for it and the focus is still elsewhere. */
    fun caretIn(id: String): Int? = transit?.takeIf { it.source != id }?.let(::lineAt)?.takeIf { (line, _) -> transit?.ids?.getOrNull(line) == id }?.second

    /** A key is on its way through the keyboard; what it does comes later, to the field that has the focus now. */
    fun touch() {
        beat++
    }

    /** Words an input method is still putting together stay with the field it is putting them in. */
    fun composing(): Boolean = transit?.let { states[it.source]?.composition } != null

    /** Whether the focus moved just now, so that the keyboard may not know the new field yet. */
    fun justMoved(): Boolean = SystemClock.uptimeMillis() - movedAt < KeyboardCatchesUpMillis

    /** The rules a block's field runs its edits through; [id] is [Title] for the title. */
    @OptIn(ExperimentalFoundationApi::class)
    fun rules(id: String): InputTransformation = InputTransformation {
        beat++
        if (changes.changeCount == 0) return@InputTransformation
        val from = (0 until changes.changeCount).minOf { changes.getOriginalRange(it).min }
        val to = (0 until changes.changeCount).maxOf { changes.getOriginalRange(it).max }
        val enter = changes.changeCount == 1 && from == to && changes.getRange(0).let { asCharSequence().substring(it.min, it.max) } == "\n"
        if (id == Title && transit?.source != Title) title() else body(id, from, to, enter)
    }

    private fun TextFieldBuffer.title() {
        val typed = asCharSequence().toString()
        val title = typed.replace("\n", "")
        val next = essay().blocks.firstOrNull { it is EssayBlock.Paragraph } as? EssayBlock.Paragraph
        if (title != typed) {
            // Enter goes on to the page rather than doing nothing: a title is one line.
            val goesOn = if (next != null) "\n" else ""
            replace(0, length, title + goesOn)
            selection = TextRange(length)
            if (next != null) transit = Transit(Title, listOf(next.id), head = title.length + 1, after = next.text)
        }
        if (title != essay().title) commit(essay().copy(title = title), emptyList())
    }

    private fun TextFieldBuffer.body(id: String, from: Int, to: Int, enter: Boolean) {
        val now = essay()
        val open = transit?.takeIf { it.source == id } ?: Transit(id, listOf(id))
        // The title itself is done with once the page is being written; what the key handler lets through is dropped.
        if (from < open.head) return revertAllChanges()
        if (now.blocks.none { it.id == open.ids.first() }) return
        val old = originalText.substring(open.head)
        // A paragraph can hold line breaks of its own (Notion's soft ones): typing into it makes blocks of them.
        val ids = open.ids + List(old.count { it == '\n' } + 1 - open.ids.size) { newId() }
        val at = old.substring(0, from - open.head).count { it == '\n' }
        if (enter && old.split('\n')[at].isEmpty() && open.after.isEmpty() && EditorEdits.continues(now, ids[at])) {
            revertAllChanges()
            return commit(EditorEdits.restyle(now, ids[at], "paragraph"), emptyList())
        }
        val gone = old.substring(from - open.head, to - open.head).count { it == '\n' }
        val lines = asCharSequence().substring(open.head).split('\n').toMutableList()
        lines[lines.lastIndex] += open.after
        val (next, nextIds) = EditorEdits.lines(now, ids, lines, at, gone, newId)
        transit = if (nextIds.size > 1 || open.head > 0) open.copy(ids = nextIds) else null
        nextIds.forEachIndexed { i, line -> if (line != id) show(line, lines[i]) }
        commit(next, ids - nextIds.toSet())
    }

    /** The line the cursor is on in the source field, and how far into it. */
    private fun lineAt(t: Transit): Pair<Int, Int> {
        val state = states[t.source] ?: return 0 to 0
        val before = state.text.substring(t.head, state.selection.end.coerceAtLeast(t.head))
        return before.count { it == '\n' } to before.length - (before.lastIndexOf('\n') + 1)
    }

    /** Moves the cursor to the block it belongs in; [focus] says whether that block's field could take it. */
    fun land(focus: (String) -> Boolean): Boolean {
        val t = transit ?: return true
        val (line, caret) = lineAt(t)
        val to = t.ids[line]
        if (to != t.source) {
            val text = (essay().blocks.firstOrNull { it.id == to } as? EssayBlock.Paragraph)?.text ?: return true.also { settle() }
            show(to, text, caret)
            if (!focus(to)) return false
            movedAt = SystemClock.uptimeMillis()
        }
        settle()
        return true
    }

    /** The source field goes back to holding only its own block: the cursor has moved on, or gone elsewhere. */
    fun settle() {
        val t = transit ?: return
        transit = null
        states[t.source]?.edit {
            val end = asCharSequence().indexOf('\n')
            if (end >= 0) delete(end, length)
        }
    }

    /** Whether [id]'s field has the cursor at its very start, so that Backspace is about the block and not a letter. */
    fun atStart(id: String): Boolean = states[id]?.selection == TextRange(transit?.takeIf { it.source == id }?.head ?: 0)

    /**
     * Backspace at the start of a block: it joins the one before, and the cursor goes on where they meet.
     * [focus] is called while the block is still there, so there is no moment without a cursor. False when
     * the key is the field's own to handle.
     */
    fun backspace(field: String, focus: (String) -> Boolean): Boolean {
        val id = transit?.takeIf { it.source == field && it.head > 0 }?.ids?.first() ?: field
        // With nothing to join, a key meant for the first paragraph must not take a letter off the title instead.
        val (next, to, caret) = EditorEdits.joined(essay(), id) ?: return id != field
        settle()
        if (to == null) {
            states[Title]?.edit { selection = TextRange(length) }
        } else {
            show(to, (next.blocks.first { it.id == to } as EssayBlock.Paragraph).text, caret)
        }
        focus(to ?: Title)
        movedAt = SystemClock.uptimeMillis()
        commit(next, listOf(id))
        return true
    }

    /** Takes over text that changed elsewhere (Notion, an undo of ours by Room). */
    fun adopt(essay: Essay) {
        show(Title, essay.title)
        essay.blocks.forEach { if (it is EssayBlock.Paragraph) show(it.id, it.text) }
        states.keys.retainAll(essay.blocks.mapTo(mutableSetOf(Title)) { it.id })
    }

    /** Undo and redo change a field without asking its [rules]; the essay follows here. */
    fun follow(id: String, text: String) {
        if (transit?.source == id || states[id]?.text?.toString() != text) return
        val now = essay()
        if (id == Title) {
            if (text != now.title) commit(now.copy(title = text), emptyList())
        } else if (now.blocks.any { it.id == id && it is EssayBlock.Paragraph && it.text != text }) {
            commit(now.copy(blocks = now.blocks.map { if (it.id == id && it is EssayBlock.Paragraph) it.copy(text = text) else it }), emptyList())
        }
    }

    private fun show(id: String, text: String, caret: Int? = null) {
        val state = states.getOrPut(id) { TextFieldState(text) }
        if (state.text.toString() == text && (caret == null || state.selection == TextRange(caret))) return
        state.edit {
            val kept = selection
            if (asCharSequence().toString() != text) replace(0, length, text)
            selection = if (caret != null) TextRange(caret.coerceAtMost(length)) else TextRange(kept.start.coerceAtMost(length), kept.end.coerceAtMost(length))
        }
    }

    companion object {
        /** The title's name among the blocks' ids, which are UUIDs. */
        const val Title = "title"

        /** How long without a key counts as a pause: longer than between two letters, or two words. */
        const val PauseMillis = 400L

        private const val KeyboardCatchesUpMillis = 250L
    }
}
