package dev.chenwuyi.leaf.screenshots

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.SampleArt
import dev.chenwuyi.leaf.ui.essay.EditorSync
import dev.chenwuyi.leaf.ui.essay.EssayEditor
import dev.chenwuyi.leaf.ui.theme.LeafTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A photo in the page: held and let go in place it opens its menu, tapped it opens full screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class PhotoMenuPopupTest {
    @get:Rule val compose = createComposeRule()

    private var essay by mutableStateOf(Essay(
        "e", "标题",
        listOf<EssayBlock>(EssayBlock.Photo("p", Picture.Sample(SampleArt.Dusk), "")),
        NotionColor.Default, null, false,
        Instant.parse("2026-10-24T09:00:00Z"),
    ))

    private fun page() {
        compose.setContent { LeafTheme { EssayEditor(essay, emptyList(), EditorSync(connected = true), {}, { essay = it }, {}) } }
        compose.waitForIdle()
    }

    @Test
    fun should_open_the_photo_menu_when_a_photo_is_held_and_let_go_in_place() {
        page()
        compose.onRoot().performTouchInput { longClick(Offset(centerX, 280.dp.toPx())) }
        compose.waitForIdle()
        listOf("添加标注", "保存图片", "删除图片").forEach { compose.onNode(hasText(it) and hasAnyAncestor(isPopup())).assertExists() }
    }

    @Test
    fun should_open_the_viewer_when_a_photo_is_tapped() {
        page()
        compose.onRoot().performTouchInput { click(Offset(centerX, 280.dp.toPx())) }
        compose.waitForIdle()
        compose.onNode(hasContentDescription("关闭")).assertExists()
    }

    @Test
    fun should_open_a_caption_field_when_the_menu_asks_for_one() {
        page()
        compose.onRoot().performTouchInput { longClick(Offset(centerX, 280.dp.toPx())) }
        compose.waitForIdle()
        compose.onNode(hasText("添加标注") and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and isFocused()).performTextInput("晚霞")
        compose.waitForIdle()
        assertEquals("晚霞", (essay.blocks.single() as EssayBlock.Photo).caption)
    }
}
