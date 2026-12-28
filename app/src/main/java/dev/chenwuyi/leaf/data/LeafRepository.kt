package dev.chenwuyi.leaf.data

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update

/**
 * The app's single source of truth. Writes land locally first and return at once; the Room
 * implementation then queues them for Notion.
 */
interface LeafRepository {
    val scribbles: Flow<List<Scribble>>
    val essays: Flow<List<Essay>>

    /** Tells how many photos were just left out of an essay, or off its cover, because they could not be read. */
    val unreadable: Flow<Int> get() = emptyFlow()

    /** Whether the essay has changes Notion does not have yet. */
    fun unsent(essayId: String): Flow<Boolean> = flowOf(false)

    /**
     * Keeps a scribble and returns it as stored: without [photo] when that cannot be read. Null, with nothing
     * kept, when there are no words either.
     */
    suspend fun addScribble(text: String, color: NotionColor, photo: Picture? = null): Scribble?

    /** Whether a picture can still be opened; one shared or picked can be gone, or not be an image at all. */
    suspend fun canRead(picture: Picture): Boolean = true
    suspend fun recolor(ids: Set<String>, color: NotionColor)
    suspend fun deleteScribbles(ids: Set<String>): List<Scribble>
    suspend fun restoreScribbles(scribbles: List<Scribble>)
    suspend fun newEssay(): Essay

    /**
     * Stores the essay. The editor calls this for every key with the whole essay, so by the time its turn
     * comes a copy may already have been replaced by a newer one: when [current] says so it is not written,
     * and the store never falls behind the typing.
     */
    suspend fun updateEssay(essay: Essay, current: () -> Boolean = { true })

    /** Copies scribbles into [essayId], or a new essay when null. Returns the essay's id. */
    suspend fun copyToEssay(scribbleIds: Set<String>, essayId: String?): String
    /** Fetches an essay's body from Notion when it is not loaded yet (no-op when offline or unconnected). */
    suspend fun loadEssayBody(essayId: String) {}
    /** Fetches the open essay's body again so edits made elsewhere arrive; skipped while its own edits wait to go out. */
    suspend fun refreshEssayBody(essayId: String) {}
    /** A fresh link to an attached file (Notion's signed URLs expire after an hour); null when unreachable. */
    suspend fun fileUrl(blockId: String): String? = null
    /** An essay photo's image bytes, for saving to the gallery; null for sample art or when unreachable. */
    suspend fun photoBytes(blockId: String): ByteArray? = null

    suspend fun removeBlocks(essayId: String, blockIds: Set<String>)

    /** Moves one block to [toIndex] of the essay's blocks (drag to reorder). */
    suspend fun moveBlock(essayId: String, blockId: String, toIndex: Int)

    /** Sets the essay's cover to a picked photo, or removes it when null. */
    suspend fun setCover(essayId: String, cover: Picture?)

    /** Removes the essay; in Notion its page goes to the trash. */
    suspend fun deleteEssay(essayId: String)

    /**
     * Removes an essay nothing was ever put in: made with + and left as it was. Never one that had something
     * in it, even if that was taken out again, and never one that is in Notion or may be on its way there.
     */
    suspend fun discardIfUntouched(essayId: String)
}

class InMemoryLeafRepository(
    scribbles: List<Scribble> = emptyList(),
    essays: List<Essay> = emptyList(),
    private val clock: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : LeafRepository {
    private val scribbleState = MutableStateFlow(scribbles)
    private val essayState = MutableStateFlow(essays)
    override val scribbles: StateFlow<List<Scribble>> = scribbleState.asStateFlow()
    override val essays: StateFlow<List<Essay>> = essayState.asStateFlow()

    override suspend fun addScribble(text: String, color: NotionColor, photo: Picture?): Scribble {
        val s = Scribble(newId(), text.trim(), color, clock(), photo)
        scribbleState.update { it + s }
        return s
    }

    override suspend fun recolor(ids: Set<String>, color: NotionColor) {
        scribbleState.update { list -> list.map { if (it.id in ids) it.copy(color = color) else it } }
    }

    override suspend fun deleteScribbles(ids: Set<String>): List<Scribble> {
        val removed = scribbleState.value.filter { it.id in ids }
        scribbleState.update { list -> list.filterNot { it.id in ids } }
        return removed
    }

    override suspend fun restoreScribbles(scribbles: List<Scribble>) {
        scribbleState.update { list -> (list + scribbles).distinctBy { it.id } }
    }

    override suspend fun newEssay(): Essay {
        val now = clock()
        val e = Essay(newId(), "", listOf(EssayBlock.Paragraph(newId(), "")), NotionColor.Default, null, false, now, createdAt = now)
        essayState.update { it + e }
        return e
    }

    override suspend fun moveBlock(essayId: String, blockId: String, toIndex: Int) {
        essayState.update { list -> list.map { e -> if (e.id == essayId) e.copy(blocks = BlockOrder.move(e.blocks, blockId, toIndex)) else e } }
    }

    override suspend fun setCover(essayId: String, cover: Picture?) {
        essayState.update { list -> list.map { if (it.id == essayId) it.copy(cover = cover) else it } }
    }

    override suspend fun deleteEssay(essayId: String) {
        essayState.update { list -> list.filterNot { it.id == essayId } }
    }

    override suspend fun discardIfUntouched(essayId: String) {
        essayState.update { list -> list.filterNot { it.id == essayId && it.untouched() } }
    }

    override suspend fun updateEssay(essay: Essay, current: () -> Boolean) {
        if (!current()) return
        essayState.update { list -> list.map { if (it.id == essay.id) essay.copy(editedAt = clock()) else it } }
    }

    override suspend fun removeBlocks(essayId: String, blockIds: Set<String>) {
        essayState.update { list -> list.map { e -> if (e.id == essayId) e.copy(blocks = e.blocks.filter { it.id !in blockIds }) else e } }
    }

    override suspend fun copyToEssay(scribbleIds: Set<String>, essayId: String?): String {
        val picked = scribbleState.value.filter { it.id in scribbleIds }
        val target = essayId?.let { id -> essayState.value.firstOrNull { it.id == id } }
        val result = WallRules.copyInto(target, picked, clock(), newId)
        essayState.update { list -> if (target == null) list + result else list.map { if (it.id == result.id) result else it } }
        return result.id
    }
}

/** As + left it: nothing written or chosen, and no change ever stored (each one moves [Essay.editedAt]). */
private fun Essay.untouched(): Boolean = createdAt == editedAt && title.isEmpty() && color == NotionColor.Default && !pinned && cover == null && tags.isEmpty() &&
    blocks.all { it is EssayBlock.Paragraph && it.text.isEmpty() && it.type == "paragraph" && it.color == NotionColor.Default && !it.fixed }

/** Reordering, kept pure so the editor's live drag and the stored order agree. */
object BlockOrder {
    /** [items] with the block [id] taken out and put back at [toIndex] (clamped). */
    fun move(items: List<EssayBlock>, id: String, toIndex: Int): List<EssayBlock> = moveAt(items, items.indexOfFirst { it.id == id }, toIndex)

    /** [items] with the one at [from] taken out and put back at [toIndex] (clamped); unchanged when [from] is out of range. */
    fun <T> moveAt(items: List<T>, from: Int, toIndex: Int): List<T> {
        if (from !in items.indices) return items
        val out = items.toMutableList()
        val moved = out.removeAt(from)
        out.add(toIndex.coerceIn(0, out.size), moved)
        return out
    }

    /**
     * Whether a block can be dragged: Leaf can only move what it can write again in Notion, which has no
     * move call, so a moved block is deleted and created anew. Tables, embeds and other blocks Leaf does
     * not know stay where they are.
     */
    fun movable(block: EssayBlock): Boolean = when (block) {
        is EssayBlock.Paragraph -> !block.fixed
        is EssayBlock.Photo -> true
        is EssayBlock.Other -> block.type == EssayBlock.Divider
        is EssayBlock.SyncedScribble, is EssayBlock.Attachment -> false
    }
}
