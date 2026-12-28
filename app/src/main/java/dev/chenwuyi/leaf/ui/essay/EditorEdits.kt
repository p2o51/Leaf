package dev.chenwuyi.leaf.ui.essay

import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.Scribble

/**
 * What the editor's 插入 panel can add, in Craft's order: text styles, lists, then media. [type] is the
 * Notion block type it becomes; [glyph] is the tile's big letter, as Craft draws H1, H2, P. 引用 has
 * none: its tile draws the shared quote symbol (ic_sym_quote), as the style card does, not a ❝ glyph.
 */
enum class InsertKind(val label: String, val type: String, val glyph: String) {
    Paragraph("正文", "paragraph", "P"),
    Title("大标题", "heading_1", "H1"),
    Heading("标题", "heading_2", "H2"),
    Subheading("小标题", "heading_3", "H3"),
    Quote("引用", "quote", ""),
    Bullet("列表", "bulleted_list_item", "•"),
    Numbered("编号", "numbered_list_item", "1."),
    Photo("照片", "image", ""),
    Divider("分割线", EssayBlock.Divider, ""),
    Scribble("涂鸦", "paragraph", ""),
    ;

    companion object {
        /** The heading kinds in the style card's order (大标题 / 标题 / 小标题 / 正文), then 引用. */
        val TextStyles = listOf(Title, Heading, Subheading, Paragraph, Quote)
        val Lists = listOf(Bullet, Numbered)
    }
}

/** Pure block edits behind the editor, kept apart from Compose so they can be tested. */
object EditorEdits {
    /** List items continue as the same kind on Enter; everything else continues as a paragraph. */
    private val Continuing = setOf("bulleted_list_item", "numbered_list_item", "to_do")

    /** [blocks] after the block [anchorId], or at the end when there is none (nothing focused). */
    fun insertAfter(essay: Essay, anchorId: String?, blocks: List<EssayBlock>): Essay {
        val at = essay.blocks.indexOfFirst { it.id == anchorId }.takeIf { it >= 0 }?.plus(1) ?: essay.blocks.size
        return essay.copy(blocks = essay.blocks.take(at) + blocks + essay.blocks.drop(at))
    }

    /**
     * New text for a text block. An Enter typed into it splits the block there, like Craft and Notion:
     * the result's second value is the new block to focus, or null when no split happened. Pasted lines
     * each become a block of their own. Enter on an empty list item ends the list instead, turning it
     * into a paragraph.
     */
    fun typed(essay: Essay, blockId: String, text: String, newId: () -> String): Pair<Essay, String?> {
        val block = essay.blocks.firstOrNull { it.id == blockId } as? EssayBlock.Paragraph ?: return essay to null
        val lines = text.split('\n')
        if (lines.size == 1) return essay.replace(block.copy(text = text)) to null
        if (lines.all { it.isEmpty() } && lines.size == 2 && block.type in Continuing) {
            return essay.replace(block.copy(text = "", type = "paragraph")) to null
        }
        val (next, ids) = lines(essay, listOf(blockId), lines, at = 0, gone = 0, newId)
        return next to ids.last()
    }

    /**
     * The text of the consecutive blocks [ids], edited as [lines] of one text: the edit began on line [at] and
     * took out [gone] line breaks. A line break put in makes a block after the one it was typed in, one taken
     * out joins the next block to it. Returns the ids the lines have now.
     */
    fun lines(essay: Essay, ids: List<String>, lines: List<String>, at: Int, gone: Int, newId: () -> String): Pair<Essay, List<String>> {
        val texts = essay.blocks.filterIsInstance<EssayBlock.Paragraph>().associateBy { it.id }
        val type = texts[ids[at]]?.type?.takeIf { it in Continuing } ?: "paragraph"
        val fresh = List(lines.size - (ids.size - gone)) { newId() }
        val next = ids.take(at + 1) + fresh + ids.drop(at + 1 + gone)
        val blocks = next.mapIndexed { i, id -> texts[id]?.copy(text = lines[i]) ?: EssayBlock.Paragraph(id, lines[i], type) }
        val start = essay.blocks.indexOfFirst { it.id == ids.first() }
        val rest = essay.blocks.drop(start).filterNot { it.id in ids }
        return essay.copy(blocks = essay.blocks.take(start) + blocks + rest) to next
    }

    /** Whether Enter in this block makes another of its kind: a list item. */
    fun continues(essay: Essay, blockId: String): Boolean =
        (essay.blocks.firstOrNull { it.id == blockId } as? EssayBlock.Paragraph)?.type in Continuing

    /** What Backspace at the start of a block leaves: the essay, and the block and place the cursor goes to (null: the title). */
    data class Joined(val essay: Essay, val to: String?, val caret: Int)

    /**
     * Backspace at the start of the block [blockId]: its words join the text block before it. An empty block
     * is removed, wherever it is, and the cursor goes to the nearest text. Null when nothing happens: there is
     * nothing to join to, or a block holds more in Notion than Leaf can write back (children, formatting) and
     * joining would lose it.
     */
    fun joined(essay: Essay, blockId: String): Joined? {
        val at = essay.blocks.indexOfFirst { it.id == blockId }
        val block = essay.blocks.getOrNull(at) as? EssayBlock.Paragraph ?: return null
        if (block.fixed || essay.blocks.size == 1) return null
        val before = essay.blocks.getOrNull(at - 1)
        if (block.text.isNotEmpty()) {
            if (before !is EssayBlock.Paragraph || before.fixed) return null
            return Joined(remove(essay.replace(before.copy(text = before.text + block.text)), blockId), before.id, before.text.length)
        }
        val above = essay.blocks.take(at).lastOrNull { it is EssayBlock.Paragraph } as? EssayBlock.Paragraph
        val below = essay.blocks.drop(at + 1).firstOrNull { it is EssayBlock.Paragraph }
        return Joined(remove(essay, blockId), (above ?: below)?.id, above?.text?.length ?: 0)
    }

    /** A block for a picked 插入 kind; [Photo] and [Scribble] are built from what was picked instead. */
    fun blank(kind: InsertKind, newId: () -> String): EssayBlock.Paragraph = EssayBlock.Paragraph(newId(), "", kind.type)

    /**
     * A scribble put into an essay: a copy in its colour, the same as 复制到随笔 (synced blocks are M3).
     * A photo scribble brings its picture only while it is still a local file Leaf can upload.
     */
    fun fromScribble(scribble: Scribble, newId: () -> String): EssayBlock? = when (val photo = scribble.photo) {
        null -> EssayBlock.Paragraph(newId(), scribble.text, color = scribble.color)
        is Picture.Local -> EssayBlock.Photo(newId(), photo, scribble.text)
        else -> scribble.text.takeIf { it.isNotBlank() }?.let { EssayBlock.Paragraph(newId(), it, color = scribble.color) }
    }

    /** What is left to insert of [photo] when its picture cannot be read: its words, if it has any. */
    fun withoutPicture(photo: EssayBlock.Photo, color: NotionColor = NotionColor.Default): EssayBlock? =
        photo.caption.takeIf { it.isNotBlank() }?.let { EssayBlock.Paragraph(photo.id, it, color = color) }

    /** Scribbles worth offering in the picker, newest first. */
    fun pickable(scribbles: List<Scribble>): List<Scribble> =
        scribbles.filter { it.text.isNotBlank() || it.photo is Picture.Local }.sortedByDescending { it.createdAt }

    fun remove(essay: Essay, blockId: String): Essay = essay.copy(blocks = essay.blocks.filter { it.id != blockId })

    /** Turns a text block into another text kind (样式), keeping its words and colour. */
    fun restyle(essay: Essay, blockId: String, type: String): Essay {
        val block = essay.blocks.firstOrNull { it.id == blockId } as? EssayBlock.Paragraph ?: return essay
        return essay.replace(block.copy(type = type))
    }

    fun recolor(essay: Essay, blockId: String, color: NotionColor): Essay {
        val block = essay.blocks.firstOrNull { it.id == blockId } as? EssayBlock.Paragraph ?: return essay
        return essay.replace(block.copy(color = color))
    }

    /** The number a numbered item shows: its place in the run of numbered items it belongs to. */
    fun numberOf(essay: Essay, blockId: String): Int {
        val at = essay.blocks.indexOfFirst { it.id == blockId }
        if (at < 0) return 1
        var n = 1
        var i = at - 1
        while (i >= 0 && (essay.blocks[i] as? EssayBlock.Paragraph)?.type == "numbered_list_item") { n++; i-- }
        return n
    }

    /** The headings the outline lists, in page order; empty ones are left out. */
    fun headings(essay: Essay): List<EssayBlock.Paragraph> =
        essay.blocks.filterIsInstance<EssayBlock.Paragraph>().filter { it.type.startsWith("heading") && it.text.isNotBlank() }

    private fun Essay.replace(block: EssayBlock): Essay = copy(blocks = blocks.map { if (it.id == block.id) block else it })

    /** Equal for the editor's purposes: what Room sends back after our own write differs only in time. */
    fun sameContent(a: Essay, b: Essay): Boolean = a.copy(editedAt = b.editedAt, storedPreview = b.storedPreview) == b
}
