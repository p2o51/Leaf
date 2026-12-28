package dev.chenwuyi.leaf

import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.Scribble
import dev.chenwuyi.leaf.ui.essay.EditorEdits
import dev.chenwuyi.leaf.ui.essay.InsertKind
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorEditsTest {
    private var n = 0
    private val newId = { "n${++n}" }
    private fun essay(vararg blocks: EssayBlock) = Essay("e", "t", blocks.toList(), NotionColor.Default, null, false, Instant.EPOCH)

    @Test
    fun should_list_the_text_tiles_in_the_style_card_order_when_the_insert_grid_shows_them() {
        assertEquals(listOf("大标题", "标题", "小标题", "正文", "引用"), InsertKind.TextStyles.map { it.label })
        // 引用 draws the shared quote symbol, as the style card does, rather than a ❝ character.
        assertTrue(InsertKind.Quote.glyph.isEmpty())
    }

    @Test
    fun should_insert_after_the_focused_block_when_one_is_focused() {
        val e = essay(EssayBlock.Paragraph("a", "一"), EssayBlock.Paragraph("b", "二"))
        val out = EditorEdits.insertAfter(e, "a", listOf(EditorEdits.blank(InsertKind.Heading, newId)))
        assertEquals(listOf("a", "n1", "b"), out.blocks.map { it.id })
        assertEquals("heading_2", (out.blocks[1] as EssayBlock.Paragraph).type)
    }

    @Test
    fun should_append_when_nothing_is_focused() {
        val out = EditorEdits.insertAfter(essay(EssayBlock.Paragraph("a", "一")), null, listOf(EssayBlock.Paragraph("x", "")))
        assertEquals(listOf("a", "x"), out.blocks.map { it.id })
    }

    @Test
    fun should_split_the_block_when_enter_is_typed() {
        val e = essay(EssayBlock.Paragraph("a", "早上路口"))
        val (out, focus) = EditorEdits.typed(e, "a", "早上\n路口", newId)
        assertEquals(listOf("早上", "路口"), out.blocks.map { (it as EssayBlock.Paragraph).text })
        assertEquals("n1", focus)
    }

    @Test
    fun should_make_a_block_of_each_pasted_line_when_text_has_several_line_breaks() {
        val e = essay(EssayBlock.Paragraph("a", ""))
        val (out, focus) = EditorEdits.typed(e, "a", "one\ntwo\n\nthree", newId)
        assertEquals(listOf("one", "two", "", "three"), out.blocks.map { (it as EssayBlock.Paragraph).text })
        assertEquals("n3", focus)
    }

    @Test
    fun should_continue_a_list_and_end_it_on_an_empty_item() {
        val e = essay(EssayBlock.Paragraph("a", "牛奶", "bulleted_list_item"))
        val (cont, _) = EditorEdits.typed(e, "a", "牛奶\n", newId)
        assertEquals("bulleted_list_item", (cont.blocks[1] as EssayBlock.Paragraph).type)
        val (ended, focus) = EditorEdits.typed(cont, "n1", "\n", newId)
        assertEquals("paragraph", (ended.blocks[1] as EssayBlock.Paragraph).type)
        assertNull(focus)
        assertEquals(2, ended.blocks.size)
    }

    @Test
    fun should_keep_the_later_lines_blocks_when_a_break_is_put_in_or_taken_out_before_them() {
        val e = essay(EssayBlock.Paragraph("a", "one"), EssayBlock.Paragraph("b", "two"), EssayBlock.Paragraph("c", "three"), EssayBlock.Paragraph("z", "end"))
        val (split, ids) = EditorEdits.lines(e, listOf("a", "b", "c"), listOf("one", "t", "wo", "three"), at = 1, gone = 0, newId)
        assertEquals(listOf("a", "b", "n1", "c"), ids)
        assertEquals(listOf("one", "t", "wo", "three", "end"), split.blocks.map { (it as EssayBlock.Paragraph).text })
        val (joined, left) = EditorEdits.lines(split, ids, listOf("onet", "wo", "three"), at = 0, gone = 1, newId)
        assertEquals(listOf("a", "n1", "c"), left)
        assertEquals(listOf("a", "n1", "c", "z"), joined.blocks.map { it.id })
    }

    @Test
    fun should_join_the_words_to_the_block_before_when_backspace_is_at_the_start() {
        val e = essay(EssayBlock.Paragraph("a", "早上", "heading_2"), EssayBlock.Paragraph("b", "路口"))
        val (out, to, caret) = EditorEdits.joined(e, "b")!!
        assertEquals(listOf(EssayBlock.Paragraph("a", "早上路口", "heading_2")), out.blocks)
        assertEquals("a" to 2, to to caret)
    }

    @Test
    fun should_find_the_nearest_text_for_the_cursor_when_an_empty_block_goes() {
        val photo = EssayBlock.Photo("p", Picture.Local("file:///x.jpg"))
        assertEquals("a" to 1, EditorEdits.joined(essay(EssayBlock.Paragraph("a", "一"), photo, EssayBlock.Paragraph("b", "")), "b")!!.let { it.to to it.caret })
        assertEquals("a" to 0, EditorEdits.joined(essay(EssayBlock.Paragraph("b", ""), photo, EssayBlock.Paragraph("a", "一")), "b")!!.let { it.to to it.caret })
        // No text left at all: the title takes the cursor.
        assertNull(EditorEdits.joined(essay(EssayBlock.Paragraph("b", ""), photo), "b")!!.to)
    }

    @Test
    fun should_join_nothing_when_words_or_what_notion_holds_would_be_lost() {
        val fixed = EssayBlock.Paragraph("f", "格式", fixed = true)
        val photo = EssayBlock.Photo("p", Picture.Local("file:///x.jpg"))
        assertNull(EditorEdits.joined(essay(EssayBlock.Paragraph("a", "一")), "a"))
        assertNull(EditorEdits.joined(essay(photo, EssayBlock.Paragraph("a", "一")), "a"))
        assertNull(EditorEdits.joined(essay(fixed, EssayBlock.Paragraph("a", "一")), "a"))
        assertNull(EditorEdits.joined(essay(EssayBlock.Paragraph("a", "一"), fixed), "f"))
        assertNull(EditorEdits.joined(essay(EssayBlock.Paragraph("a", "一"), fixed.copy(text = "")), "f"))
    }

    @Test
    fun should_copy_a_scribble_in_its_colour_and_keep_local_photos() {
        val text = Scribble("s", "便利店灯光", NotionColor.Orange, Instant.EPOCH)
        assertEquals(EssayBlock.Paragraph("n1", "便利店灯光", color = NotionColor.Orange), EditorEdits.fromScribble(text, newId))
        val photo = Scribble("p", "晚霞", NotionColor.Default, Instant.EPOCH, Picture.Local("file:///x.jpg"))
        assertEquals(EssayBlock.Photo("n2", Picture.Local("file:///x.jpg"), "晚霞"), EditorEdits.fromScribble(photo, newId))
        val remoteOnly = Scribble("r", "", NotionColor.Default, Instant.EPOCH, Picture.Remote("https://x/y.jpg"))
        assertNull(EditorEdits.fromScribble(remoteOnly, newId))
        assertEquals(listOf("p", "s"), EditorEdits.pickable(listOf(text, remoteOnly, photo.copy(createdAt = Instant.ofEpochSecond(5)))).map { it.id })
    }

    @Test
    fun should_restyle_and_recolour_a_block_and_number_a_run_of_items_when_styled() {
        val e = essay(
            EssayBlock.Paragraph("a", "一", "numbered_list_item"),
            EssayBlock.Paragraph("b", "二", "numbered_list_item"),
            EssayBlock.Paragraph("c", "中间"),
            EssayBlock.Paragraph("d", "重新开始", "numbered_list_item"),
        )
        assertEquals(listOf(1, 2, 1), listOf("a", "b", "d").map { EditorEdits.numberOf(e, it) })
        val styled = EditorEdits.recolor(EditorEdits.restyle(e, "c", "heading_1"), "c", NotionColor.Blue)
        assertEquals(EssayBlock.Paragraph("c", "中间", "heading_1", NotionColor.Blue), styled.blocks[2])
        assertEquals(1, EditorEdits.numberOf(styled, "d"))
    }

    @Test
    fun should_put_a_block_back_at_the_new_index_when_moving() {
        val blocks = listOf(EssayBlock.Paragraph("a", "1"), EssayBlock.Paragraph("b", "2"), EssayBlock.Paragraph("c", "3"))
        assertEquals(listOf("b", "c", "a"), dev.chenwuyi.leaf.data.BlockOrder.move(blocks, "a", 2).map { it.id })
        assertEquals(listOf("c", "a", "b"), dev.chenwuyi.leaf.data.BlockOrder.move(blocks, "c", 0).map { it.id })
        assertEquals(listOf("a", "b", "c"), dev.chenwuyi.leaf.data.BlockOrder.move(blocks, "x", 0).map { it.id })
        assertEquals(listOf("b", "c", "a"), dev.chenwuyi.leaf.data.BlockOrder.move(blocks, "a", 9).map { it.id })
    }

    @Test
    fun should_only_let_blocks_leaf_can_write_again_move_when_dragging() {
        assertTrue(dev.chenwuyi.leaf.data.BlockOrder.movable(EssayBlock.Paragraph("a", "1")))
        assertTrue(dev.chenwuyi.leaf.data.BlockOrder.movable(EssayBlock.Other("d", EssayBlock.Divider)))
        assertFalse(dev.chenwuyi.leaf.data.BlockOrder.movable(EssayBlock.Other("t", "table")))
    }

    @Test
    fun should_list_non_empty_headings_in_order_when_building_the_outline() {
        val e = essay(
            EssayBlock.Paragraph("h1", "早上", "heading_1"),
            EssayBlock.Paragraph("p", "正文"),
            EssayBlock.Paragraph("h2", "", "heading_2"),
            EssayBlock.Paragraph("h3", "晚上", "heading_3"),
        )
        assertEquals(listOf("h1", "h3"), EditorEdits.headings(e).map { it.id })
    }
}
