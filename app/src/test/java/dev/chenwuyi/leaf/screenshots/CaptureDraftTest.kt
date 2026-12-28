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
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import dev.chenwuyi.leaf.data.voice.VoiceRecognizers
import dev.chenwuyi.leaf.ui.capture.Capture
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
}
