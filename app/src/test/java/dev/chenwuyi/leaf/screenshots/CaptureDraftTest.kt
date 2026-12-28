package dev.chenwuyi.leaf.screenshots

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.voice.VoiceRecognizers
import dev.chenwuyi.leaf.ui.capture.Capture
import dev.chenwuyi.leaf.ui.capture.CaptureHold
import dev.chenwuyi.leaf.ui.capture.CaptureSheet
import dev.chenwuyi.leaf.ui.capture.VoiceSession
import dev.chenwuyi.leaf.ui.theme.LeafTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A share that arrives while the sheet still holds an unsaved scribble joins it; nothing written is lost. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class CaptureDraftTest {
    @get:Rule val compose = createComposeRule()

    private var capture by mutableStateOf<Capture?>(null)
    private val saved = mutableListOf<String>()

    private fun open(first: Capture) {
        capture = first
        compose.setContent {
            LeafTheme {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val voice = remember { VoiceSession(VoiceRecognizers.forScribbles(context), scope) }
                CaptureSheet(capture, voice, { capture = null }, { text, _, _ -> saved += text; capture = null })
            }
        }
        compose.waitForIdle()
    }

    private fun share(next: Capture?) {
        capture = next
        compose.waitForIdle()
    }

    private fun field(): String? = compose.onNode(hasSetTextAction()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    @Test
    fun should_keep_both_texts_when_a_second_one_is_shared_over_an_unsaved_first() {
        open(Capture.Text("第一句"))
        share(Capture.Text("第二句"))
        assertEquals("第一句\n第二句", field())
    }

    @Test
    fun should_keep_what_was_typed_when_more_is_shared() {
        open(Capture.Text("第一句"))
        compose.onNode(hasSetTextAction()).performTextReplacement("改过的第一句")
        share(Capture.Text("第二句"))
        assertEquals("改过的第一句\n第二句", field())
        compose.onNode(hasText("完成")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("改过的第一句\n第二句"), saved)
    }

    @Test
    fun should_keep_the_draft_when_the_empty_sheet_is_asked_for_again() {
        open(Capture.Text("第一句"))
        share(Capture.Text())
        assertEquals("第一句", field())
    }

    @Test
    fun should_start_empty_when_the_draft_before_was_closed() {
        open(Capture.Text("第一句"))
        share(null)
        share(Capture.Text("第二句"))
        assertEquals("第二句", field())
    }

    @Test
    fun should_go_on_writing_after_the_shared_words_when_the_sheet_opens_with_them() {
        open(Capture.Text("第一句"))
        compose.onNode(hasSetTextAction()).performTextInput("，接着写")
        assertEquals("第一句，接着写", field())
    }

    // ---- a photo waiting when something arrives that cannot join it -----------------------------

    private data class Kept(val text: String, val color: NotionColor, val photo: Picture?)

    private val scribbles = mutableListOf<Kept>()
    private val broken = mutableSetOf<Picture>()
    private val hold = CaptureHold { text, color, photo -> scribbles += Kept(text, color, photo) }
    private fun photo(n: Int, words: String = "") = Capture.Photo(Picture.Local("content://media/$n"), words)

    private fun openHold(first: Capture) {
        hold.open(first)
        compose.setContent {
            LeafTheme {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val voice = remember { VoiceSession(VoiceRecognizers.forScribbles(context), scope) }
                CaptureSheet(
                    hold.capture,
                    voice,
                    hold::close,
                    { text, color, photo -> scribbles += Kept(text, color, photo); hold.close() },
                    hint = if (hold.keptPhoto) "上一张照片已经记下了" else null,
                    onDraft = hold::drafted,
                    canRead = { it !in broken },
                    onUnreadable = hold::cannotRead,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun arrive(vararg next: Capture) {
        compose.runOnUiThread { next.forEach(hold::arrive) }
        compose.waitForIdle()
    }

    @Test
    fun should_keep_both_photos_when_a_second_one_is_shared_over_an_unsaved_first() {
        openHold(photo(1, "晚霞"))
        compose.onNode(hasSetTextAction()).performTextInput("，在桥上")
        arrive(photo(2, "路灯"))
        assertEquals(listOf(Kept("晚霞，在桥上", NotionColor.Default, Picture.Local("content://media/1"))), scribbles)
        assertEquals("路灯", field())
        compose.onNode(hasText("上一张照片已经记下了")).assertExists()
        compose.onNode(hasText("完成")).performClick()
        compose.waitForIdle()
        assertEquals(Kept("路灯", NotionColor.Default, Picture.Local("content://media/2")), scribbles.last())
        assertEquals(2, scribbles.size)
    }

    @Test
    fun should_keep_every_photo_when_several_arrive_before_the_sheet_is_drawn_again() {
        openHold(photo(1, "一"))
        arrive(photo(2, "二"), photo(3, "三"))
        compose.onNode(hasText("完成")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(1, 2, 3).map { Picture.Local("content://media/$it") }, scribbles.map { it.photo })
        assertEquals("the words stay with their own photo", listOf("一", "三"), listOf(scribbles.first().text, scribbles.last().text))
    }

    @Test
    fun should_keep_the_photo_when_speaking_is_asked_for_over_it() {
        openHold(photo(1, "晚霞"))
        arrive(Capture.Voice)
        assertEquals(listOf(Kept("晚霞", NotionColor.Default, Picture.Local("content://media/1"))), scribbles)
        assertEquals("", field())
    }

    @Test
    fun should_save_nothing_early_when_what_arrives_can_join_the_photo() {
        openHold(photo(1, "晚霞"))
        arrive(Capture.Text("一句话"))
        arrive(photo(1))
        assertEquals(emptyList<Kept>(), scribbles)
        assertEquals("晚霞\n一句话", field())
    }

    @Test
    fun should_put_the_photo_with_the_words_when_it_is_shared_over_a_text() {
        openHold(Capture.Text("第一句"))
        arrive(photo(1))
        compose.onNode(hasText("完成")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(Kept("第一句", NotionColor.Default, Picture.Local("content://media/1"))), scribbles)
    }

    // ---- a photo that cannot be read ------------------------------------------------------------

    private fun broken(n: Int, words: String = "") = photo(n, words).also { broken += it.picture }
    private fun save() {
        compose.onNode(hasText("完成")).performClick()
        compose.waitForIdle()
    }

    @Test
    fun should_say_so_and_save_only_the_words_when_the_shared_photo_cannot_be_read() {
        openHold(broken(1, "晚霞"))
        compose.onNode(hasText("这张照片读不出来")).assertExists()
        assertEquals("the words are there once", "晚霞", field())
        save()
        assertEquals(listOf(Kept("晚霞", NotionColor.Default, null)), scribbles)
    }

    @Test
    fun should_have_nothing_to_save_when_the_shared_photo_cannot_be_read_and_came_alone() {
        openHold(broken(1))
        compose.onNode(hasText("这张照片读不出来")).assertExists()
        compose.onNode(hasText("完成")).assertIsNotEnabled()
        save()
        assertEquals(emptyList<Kept>(), scribbles)
    }

    @Test
    fun should_keep_the_good_photo_when_the_one_after_it_cannot_be_read() {
        openHold(photo(1, "晚霞"))
        arrive(broken(2, "路灯"))
        assertEquals(listOf(Kept("晚霞", NotionColor.Default, Picture.Local("content://media/1"))), scribbles)
        compose.onNode(hasText("上一张照片已经记下了，这张照片读不出来")).assertExists()
        save()
        assertEquals(Kept("路灯", NotionColor.Default, null), scribbles.last())
        assertEquals(2, scribbles.size)
    }

    @Test
    fun should_put_the_waiting_words_with_the_good_photo_when_the_one_before_it_cannot_be_read() {
        openHold(broken(1, "晚霞"))
        arrive(photo(2, "路灯"))
        assertEquals("no blank picture is saved to make room", emptyList<Kept>(), scribbles)
        compose.onNode(hasText("读不出来", substring = true)).assertDoesNotExist()
        save()
        assertEquals(listOf(Kept("晚霞\n路灯", NotionColor.Default, Picture.Local("content://media/2"))), scribbles)
    }
}
