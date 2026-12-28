package dev.chenwuyi.leaf.ui.essay

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.SampleArt
import dev.chenwuyi.leaf.ui.theme.LeafTheme
import java.time.Instant
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Keys that come faster than the cursor can move from one block's field to the next still land where the
 * same keys typed slowly would have put them. Events go straight to the view, with as many frames between
 * them as a test asks for: none at all, unless it says otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class FastTypingTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var view: View
    private var essay by mutableStateOf(Essay("e", "", emptyList(), NotionColor.Default, null, false, Instant.EPOCH))

    private fun p(id: String, text: String, type: String = "paragraph") = EssayBlock.Paragraph(id, text, type)

    private fun open(vararg blocks: EssayBlock, title: String = "题") {
        essay = essay.copy(title = title, blocks = blocks.toList())
        compose.setContent {
            view = LocalView.current
            LeafTheme {
                EssayEditor(essay, emptyList(), EditorSync(connected = false), {}, { essay = it }, { id -> essay = essay.copy(blocks = essay.blocks.filterNot { it.id == id }) })
            }
        }
        compose.waitForIdle()
    }

    private fun cursorIn(text: String, at: Int = text.length) {
        val node = compose.onNode(hasSetTextAction() and hasText(text))
        node.performClick()
        node.performTextInputSelection(TextRange(at))
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    /** '\n' is Enter, '\b' Backspace and '<' the left arrow; everything else is the key that types it. */
    private fun key(c: Char) {
        val events = when (c) {
            '\n' -> press(KeyEvent.KEYCODE_ENTER)
            '\b' -> press(KeyEvent.KEYCODE_DEL)
            '<' -> press(KeyEvent.KEYCODE_DPAD_LEFT)
            else -> KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(charArrayOf(c)).toList()
        }
        events.forEach { view.dispatchKeyEvent(it) }
    }

    private fun press(code: Int) = listOf(KeyEvent(KeyEvent.ACTION_DOWN, code), KeyEvent(KeyEvent.ACTION_UP, code))

    private fun type(keys: String) = compose.runOnUiThread { keys.forEach(::key) }

    private fun frame() {
        compose.runOnUiThread { Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun settle(): List<String> {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return essay.blocks.map { (it as? EssayBlock.Paragraph)?.text ?: "[${it.id}]" }
    }

    @Test
    fun should_put_every_letter_in_its_own_block_when_twenty_lines_are_typed_without_a_frame_between() {
        open(p("a", ""))
        compose.onAllNodes(hasSetTextAction())[1].performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val lines = (1..20).map { "line $it ends" }
        type(lines.joinToString("\n"))
        assertEquals(lines, settle())
    }

    @Test
    fun should_carry_the_rest_of_the_line_along_when_enter_splits_it_and_typing_goes_on() {
        open(p("a", "abcd"))
        cursorIn("abcd", at = 2)
        type("\nxy")
        assertEquals(listOf("ab", "xycd"), settle())
    }

    @Test
    fun should_go_on_at_the_join_when_backspace_joins_two_blocks_and_typing_goes_on() {
        open(p("a", "ab"), p("b", "cd"))
        cursorIn("cd", at = 0)
        type("\bxy")
        assertEquals(listOf("abxycd"), settle())
    }

    @Test
    fun should_go_on_in_the_block_before_when_an_empty_one_is_removed() {
        open(p("a", "ab"), p("b", "c"))
        cursorIn("c")
        type("\b\bxy\nz")
        assertEquals(listOf("abxy", "z"), settle())
    }

    @Test
    fun should_put_the_words_in_the_page_when_typing_goes_on_after_enter_in_the_title() {
        open(p("a", "cd"), title = "ti")
        cursorIn("ti")
        type("t\nab\nx\b\b\by")
        assertEquals(listOf("aycd"), settle())
        assertEquals("tit", essay.title)
    }

    @Test
    fun should_leave_the_title_alone_when_backspace_follows_enter_at_once() {
        open(p("a", "cd"), title = "ti")
        cursorIn("ti")
        type("\n\bx")
        assertEquals(listOf("xcd"), settle())
        assertEquals("ti", essay.title)
    }

    @Test
    fun should_move_within_the_new_block_when_an_arrow_follows_at_once() {
        open(p("a", "ab"))
        cursorIn("ab")
        type("\nabc<<x<<<<<y")
        assertEquals(listOf("ab", "yaxbc"), settle())
    }

    @Test
    fun should_end_the_list_when_enter_comes_twice_at_once() {
        open(p("a", "one", "bulleted_list_item"))
        cursorIn("one")
        type("\ntwo\n\nx")
        assertEquals(listOf("one", "two", "x"), settle())
        assertEquals(listOf("bulleted_list_item", "bulleted_list_item", "paragraph"), essay.blocks.map { (it as EssayBlock.Paragraph).type })
    }

    @Test
    fun should_go_on_in_the_nearest_words_when_an_empty_block_after_a_photo_is_removed() {
        open(p("a", "ab"), EssayBlock.Photo("photo", Picture.Sample(SampleArt.Moss)), p("b", "c"))
        cursorIn("c")
        type("\b\bx")
        assertEquals(listOf("abx", "[photo]"), settle())
    }

    @Test
    fun should_not_join_when_a_block_holds_more_than_leaf_can_write_back() {
        open(EssayBlock.Paragraph("a", "ab", fixed = true), p("b", "cd"))
        cursorIn("cd", at = 0)
        type("\bx")
        assertEquals(listOf("ab", "xcd"), settle())
    }

    @Test
    fun should_go_on_at_the_join_when_the_block_before_is_scrolled_away() {
        val long = (1..60).map { p("p$it", "paragraph $it") }
        open(*long.toTypedArray())
        cursorIn("paragraph 3", at = 0)
        compose.mainClock.autoAdvance = true
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(50)
        compose.waitForIdle()
        compose.onNode(hasText("paragraph 2")).assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        type("\bxy")
        val out = settle()
        assertEquals(59, out.size)
        assertEquals("paragraph 2xyparagraph 3", out[1])
        compose.onNode(hasText("paragraph 2xyparagraph 3")).assertIsFocused()
    }

    /** Pasted lines, and what is typed right after them, with the rest of the block behind the cursor. */
    @Test
    fun should_go_on_after_the_pasted_lines_when_typing_follows_a_paste_at_once() {
        open(p("a", "abcd"), p("z", "end"))
        cursorIn("abcd", at = 2)
        compose.runOnUiThread {
            val board = view.context.getSystemService(ClipboardManager::class.java)
            board.setPrimaryClip(ClipData.newPlainText("lines", "1\n2\n3"))
            press(KeyEvent.KEYCODE_PASTE).forEach { view.dispatchKeyEvent(it) }
        }
        // The clipboard is read in a coroutine of its own, so the paste itself is let through first.
        repeat(2) { if (essay.blocks.size == 2) frame() }
        type("xy\nz")
        assertEquals(listOf("ab1", "2", "3xy", "zcd", "end"), settle())
    }

    private fun connection(): InputConnection = view.onCreateInputConnection(EditorInfo())!!

    @Test
    fun should_put_the_words_in_the_new_block_when_an_input_method_commits_right_after_enter() {
        open(p("a", "ab"))
        cursorIn("ab")
        compose.runOnUiThread {
            val ime = connection()
            ime.commitText("\n", 1)
            ime.setComposingText("n", 1)
            ime.setComposingText("ni", 1)
            ime.commitText("你", 1)
            ime.commitText("好\n", 1)
            ime.commitText("吗", 1)
        }
        assertEquals(listOf("ab", "你好", "吗"), settle())
    }

    @Test
    fun should_go_on_at_the_join_when_an_input_method_commits_right_after_backspace() {
        open(p("a", "ab"), p("b", "cd"))
        cursorIn("cd", at = 0)
        compose.runOnUiThread {
            key('\b')
            // Focus has moved with the key, so this is the connection the keyboard is given next.
            connection().commitText("你好", 1)
        }
        assertEquals(listOf("ab你好cd"), settle())
    }

    /** The same keys with a pause after each are the measure: at any other pace they leave the same page. */
    @Test
    fun should_leave_the_same_page_when_the_same_keys_come_at_any_pace() {
        val start = arrayOf(p("a", "one"), EssayBlock.Photo("photo", Picture.Sample(SampleArt.Moss)), p("b", "two", "bulleted_list_item"), p("c", ""), p("d", "three"))
        open(*start)
        compose.mainClock.autoAdvance = false
        repeat(60) { round ->
            val random = Random(round)
            val keys = String(CharArray(30) { "abc de\n\n\b\b\b"[random.nextInt(11)] })
            val block = listOf("one", "two", "three").random(random)
            val at = random.nextInt(block.length + 1)
            val pages = listOf(true, false).map { slow ->
                compose.runOnUiThread { essay = essay.copy(id = "$round$slow", title = "t", blocks = start.toList()) }
                compose.mainClock.autoAdvance = true
                cursorIn(block, at)
                keys.forEach {
                    type(it.toString())
                    if (slow) settle() else repeat(listOf(0, 0, 1, 3, 40).random(random)) { frame() }
                    compose.mainClock.autoAdvance = false
                }
                settle() to (essay.title to essay.blocks.map { (it as? EssayBlock.Paragraph)?.type })
            }
            assertEquals("round $round, in $block at $at: ${keys.replace("\n", "⏎").replace("\b", "⌫")}", pages[0], pages[1])
        }
    }

    /** Far more lines than the page shows, with never a pause for the focus to follow in. */
    @Test
    fun should_keep_every_letter_when_the_typing_scrolls_its_first_block_far_away() {
        open(p("a", "ab"))
        cursorIn("ab")
        val lines = (1..60).map { "line $it goes on" }
        "\n${lines.joinToString("\n")}".forEach {
            type(it.toString())
            frame()
        }
        assertEquals(listOf("ab") + lines, settle())
        compose.onNode(hasText(lines.last())).assertIsFocused().assertIsDisplayed()
    }
}
