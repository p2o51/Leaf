package dev.chenwuyi.leaf.ui.essay

import android.app.Application
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.core.app.ActivityOptionsCompat
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.Scribble
import dev.chenwuyi.leaf.ui.capture.unreadableMessage
import dev.chenwuyi.leaf.ui.theme.LeafTheme
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A picked photo becomes a block only once it can be read; nothing else in the essay moves for it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class InsertPhotoTest {
    @get:Rule val compose = createComposeRule()

    private val words = listOf(EssayBlock.Paragraph("a", "第一段"), EssayBlock.Paragraph("b", "第二段"))
    private var essay by mutableStateOf(Essay("e", "题", words, NotionColor.Default, null, false, Instant.EPOCH))
    private var open by mutableStateOf(true)
    private var picked = Uri.parse("content://media/1")
    private var canRead: suspend (Picture) -> Boolean = { true }
    private val changes = mutableListOf<Essay>()
    private val unreadable = mutableListOf<Int>()

    /** Stands in for the system's photo picker: it answers with [picked] at once. */
    private val picker = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, picked)
            }
        }
    }

    private fun show(scribbles: List<Scribble> = emptyList()) {
        compose.setContent {
            LeafTheme {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    if (open) {
                        EssayEditor(
                            essay, scribbles, EditorSync(connected = false), {}, { essay = it; changes += it }, {},
                            canRead = { canRead(it) }, onUnreadable = { unreadable += it },
                            start = EditorStart(panel = ToolPanel.Insert, focus = "a"),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tap(label: String) {
        compose.onNode(hasText(label)).performClick()
        compose.waitForIdle()
    }

    @Test
    fun should_add_no_block_and_say_so_when_the_picked_photo_cannot_be_read() {
        canRead = { false }
        show()
        val field = compose.onNode(hasSetTextAction() and hasText("第一段"))
        field.performClick()
        field.performTextInputSelection(TextRange(2))
        compose.waitForIdle()
        // The keyboard is up for the caret, so the photo comes from the bar over it.
        compose.onNode(androidx.compose.ui.test.hasContentDescription("插入照片")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(1), unreadable)
        assertEquals(emptyList<Essay>(), changes)
        field.assertIsFocused()
        assertEquals(TextRange(2), field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        field.performTextInput("加")
        compose.waitForIdle()
        assertEquals(listOf("第一加段", "第二段"), essay.blocks.map { (it as EssayBlock.Paragraph).text })
    }

    @Test
    fun should_put_the_photo_where_it_was_asked_for_when_it_takes_a_while_to_read() {
        val answer = CompletableDeferred<Boolean>()
        canRead = { answer.await() }
        show()
        tap("照片")
        assertEquals("not a block yet", words, essay.blocks)
        answer.complete(true)
        compose.waitForIdle()
        assertEquals(listOf("a", null, "b"), essay.blocks.map { b -> b.id.takeIf { b is EssayBlock.Paragraph } })
        assertEquals(Picture.Local(picked.toString()), (essay.blocks[1] as EssayBlock.Photo).picture)
        assertEquals(emptyList<Int>(), unreadable)
    }

    @Test
    fun should_hand_the_photo_to_the_store_once_when_the_page_is_left_before_it_was_read() {
        val answer = CompletableDeferred<Boolean>()
        canRead = { answer.await() }
        show()
        tap("照片")
        open = false
        compose.waitForIdle()
        answer.complete(true)
        compose.waitForIdle()
        assertEquals(1, changes.single().blocks.count { it is EssayBlock.Photo })
    }

    @Test
    fun should_insert_only_the_words_when_a_scribbles_photo_cannot_be_read() {
        canRead = { false }
        show(listOf(Scribble("s", "晚霞", NotionColor.Orange, Instant.EPOCH, Picture.Local("file:///gone.jpg"))))
        tap("晚霞")
        assertEquals(listOf("第一段", "晚霞", "第二段"), essay.blocks.map { (it as EssayBlock.Paragraph).text })
        assertEquals(NotionColor.Orange, (essay.blocks[1] as EssayBlock.Paragraph).color)
        assertEquals(listOf(1), unreadable)
    }

    @Test
    fun should_say_how_many_when_more_than_one_cannot_be_read() {
        assertEquals("这张照片读不出来", unreadableMessage(1))
        assertEquals("3 张照片读不出来", unreadableMessage(3))
    }
}
