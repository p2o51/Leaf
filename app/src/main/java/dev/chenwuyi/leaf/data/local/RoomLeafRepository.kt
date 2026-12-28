package dev.chenwuyi.leaf.data.local

import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.BlockOrder
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.LeafRepository
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.SampleData
import dev.chenwuyi.leaf.data.Scribble
import dev.chenwuyi.leaf.data.WallRules
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Room-backed repository. Every write is local first; when Notion is connected it also queues an
 * outbox op and asks [requestSync] to push. Without a connection Leaf runs on sample data.
 */
class RoomLeafRepository(
    private val dao: LeafDao,
    private val isConnected: () -> Boolean,
    private val requestSync: () -> Unit,
    private val importPhoto: (String) -> String? = { it },
    private val canReadPhoto: (String) -> Boolean = { true },
    private val loadBody: suspend (essayId: String) -> Unit = {},
    private val refreshBody: suspend (essayId: String) -> Unit = {},
    private val freshFileUrl: suspend (notionBlockId: String) -> String? = { null },
    private val readPhoto: (String) -> ByteArray? = { null },
    private val downloadPhoto: suspend (String) -> ByteArray? = { null },
    private val beingCreated: (essayId: String) -> Boolean = { false },
    private val clock: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : LeafRepository {

    override val scribbles: Flow<List<Scribble>> = dao.scribbles().map { list -> list.map { it.toScribble() } }

    override val essays: Flow<List<Essay>> = combine(dao.essays(), dao.blocks()) { essays, blocks ->
        val byEssay = blocks.groupBy { it.essayId }
        essays.map { it.toEssay(byEssay[it.id].orEmpty()) }
    }

    /** Fills an empty, unconnected install with the demo content so the first launch is not blank. */
    suspend fun seedSamplesIfEmpty() {
        if (isConnected() || dao.allScribbles().isNotEmpty() || dao.allEssays().isNotEmpty()) return
        dao.upsertScribbles(SampleData.scribbles.map { it.toEntity(sample = true) })
        SampleData.essays.forEach { e ->
            dao.upsertEssays(listOf(e.toEntity(sample = true)))
            dao.upsertBlocks(e.blocks.mapIndexed { i, b -> b.toEntity(e.id, i, null) })
        }
    }

    override suspend fun addScribble(text: String, color: NotionColor, photo: Picture?): Scribble? = withContext(NonCancellable) {
        // Keeping the link to a photo that cannot be copied would leave a blank picture on the wall for good.
        val stored = if (photo is Picture.Local) copied(photo.uri)?.let(Picture::Local) else photo
        if (stored == null && text.isBlank()) return@withContext null
        val s = Scribble(newId(), text.trim(), color, clock(), stored)
        write {
            dao.upsertScribbles(listOf(s.toEntity()))
            queue(OutboxOp.SaveScribble, s.id)
        }
        s
    }

    override suspend fun canRead(picture: Picture): Boolean =
        picture !is Picture.Local || withContext(Dispatchers.IO) { runCatching { canReadPhoto(picture.uri) }.getOrDefault(false) }

    override suspend fun recolor(ids: Set<String>, color: NotionColor) = write {
        val changed = dao.scribbles(ids).filter { it.color != color.apiName }.map { it.copy(color = color.apiName) }
        dao.upsertScribbles(changed)
        changed.forEach { queue(OutboxOp.SaveScribble, it.id) }
    }

    override suspend fun deleteScribbles(ids: Set<String>): List<Scribble> {
        var rows = emptyList<ScribbleEntity>()
        write {
            rows = dao.scribbles(ids)
            undoablePhotos += rows.mapNotNull { it.localPhoto }
            dao.deleteScribbles(ids)
            rows.forEach { row -> row.blockId?.let { queue(OutboxOp.DeleteScribble, it) } }
        }
        return rows.map { it.toScribble() }
    }

    /**
     * Undo of a delete. The Notion block may already be gone, so a restored scribble is appended
     * again as a new block; its local time is kept.
     */
    override suspend fun restoreScribbles(scribbles: List<Scribble>) = write {
        // A sample brought back is still a sample: connecting must clear it, not send it to Notion.
        dao.upsertScribbles(scribbles.map { s -> s.toEntity(blockId = null, sample = SampleData.scribbles.any { it.id == s.id }) })
        scribbles.forEach { queue(OutboxOp.SaveScribble, it.id) }
    }

    /**
     * Photos of scribbles deleted since Leaf started. 撤销 can still bring them back, so the clean-up of
     * unused files must leave them alone.
     */
    private val undoablePhotos: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Every photo file a row or an undo still needs; null when Leaf holds nothing of its own to judge by. */
    suspend fun photosInUse(): Set<String>? =
        if (dao.ownCount() == 0) null else dao.photosInUse().toSet() + undoablePhotos

    /** Essays made since Leaf started: one of them can be open, waiting for its first word. */
    private val madeHere: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override suspend fun newEssay(): Essay {
        // One time for both: from here on, a later [Essay.editedAt] means something was changed.
        val now = clock()
        val e = Essay(newId(), "", listOf(EssayBlock.Paragraph(newId(), "")), NotionColor.Default, null, false, now, createdAt = now)
        madeHere += e.id
        write {
            dao.upsertEssays(listOf(e.toEntity()))
            dao.upsertBlocks(e.blocks.mapIndexed { i, b -> b.toEntity(e.id, i, null) })
            queue(OutboxOp.SaveEssay, e.id)
            e.blocks.forEach { queue(OutboxOp.SaveBlock, it.id) }
        }
        return e
    }

    // Editor writes are launched per keystroke; one at a time keeps a removal from being written back.
    private val essayWrites = Mutex()

    private val unreadableState = MutableSharedFlow<Int>(extraBufferCapacity = 16)
    override val unreadable: Flow<Int> = unreadableState.asSharedFlow()

    /** New photo blocks that could not be read. The editor may send one a few times more until it takes over what was stored. */
    private val leftOut: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override suspend fun updateEssay(essay: Essay, current: () -> Boolean): Unit = editing {
        if (!current()) return@editing
        // Copying a picked photo is slow, so it happens before the transaction.
        val known = leftOut.size
        val blocks = essay.blocks.mapNotNull { it.storedPhoto() }
        write { store(essay.copy(blocks = blocks)) }
        if (leftOut.size > known) unreadableState.emit(leftOut.size - known)
    }

    private suspend fun store(essay: Essay) {
        val stored = dao.essay(essay.id) ?: return
        val now = clock().toEpochMilli()
        if (stored.title != essay.title || stored.color != essay.color.apiName || stored.pinned != essay.pinned) {
            // A sample essay the person writes in becomes theirs, so connecting keeps it.
            dao.upsertEssays(listOf(stored.copy(title = essay.title, color = essay.color.apiName, pinned = essay.pinned, editedAt = now, sample = stored.sample && stored.title == essay.title)))
            queue(OutboxOp.SaveEssay, essay.id)
        }
        val old = dao.blocksOf(essay.id).associateBy { it.id }
        val rows = essay.blocks.mapIndexed { i, b ->
            val before = old[b.id]
            val row = b.toEntity(essay.id, i, before?.blockId)
            // Notion cannot change a block's type in place: a restyled block goes out as a new block
            // in the same spot, and the old one is deleted.
            if (before?.blockId != null && before.type != row.type) row.copy(blockId = null) else row
        }
        val changed = rows.filter { row -> old[row.id]?.let { it.text != row.text || it.color != row.color || it.type != row.type } ?: true }
        if (changed.isNotEmpty()) {
            dao.upsertBlocks(rows)
            val wrote = changed.any { row -> (row.text.isNotBlank() && old[row.id]?.text != row.text) || (row.photo != null && row.id !in old) }
            dao.upsertEssays(listOf((dao.essay(essay.id) ?: stored).let { it.copy(editedAt = now, sample = it.sample && !wrote) }))
            changed.forEach { row ->
                old[row.id]?.takeIf { it.type != row.type }?.blockId?.let { queue(OutboxOp.DeleteBlock, it) }
                queue(OutboxOp.SaveBlock, row.id)
            }
        }
    }

    /**
     * Removal is its own call rather than read off a missing block in [updateEssay]: an editor still
     * holding an older list (a body just loaded from Notion) must never delete what it has not seen.
     */
    override suspend fun removeBlocks(essayId: String, blockIds: Set<String>): Unit = editing { write { remove(essayId, blockIds) } }

    private suspend fun remove(essayId: String, blockIds: Set<String>) {
        val gone = dao.blocksOf(essayId).filter { it.id in blockIds }
        if (gone.isEmpty()) return
        dao.deleteBlocks(gone.map { it.id })
        dao.essay(essayId)?.let { dao.upsertEssays(listOf(it.copy(editedAt = clock().toEpochMilli()))) }
        gone.forEach { row -> row.blockId?.let { queue(OutboxOp.DeleteBlock, it) } }
    }

    /**
     * Notion has no call that moves a block, so the moved block is written again after its new neighbour
     * and the old one deleted; the new one goes out first, so a failure in between never loses the words.
     */
    override suspend fun moveBlock(essayId: String, blockId: String, toIndex: Int): Unit = editing { write { move(essayId, blockId, toIndex) } }

    private suspend fun move(essayId: String, blockId: String, toIndex: Int) {
        val rows = dao.blocksOf(essayId)
        val moved = rows.firstOrNull { it.id == blockId } ?: return
        val reordered = BlockOrder.moveAt(rows, rows.indexOf(moved), toIndex)
        if (reordered.map { it.id } == rows.map { it.id }) return
        dao.upsertBlocks(reordered.mapIndexed { i, row -> row.copy(position = i) })
        dao.essay(essayId)?.let { dao.upsertEssays(listOf(it.copy(editedAt = clock().toEpochMilli()))) }
        // A block not in Notion yet is created at wherever it sits when its SaveBlock runs.
        if (moved.blockId != null) queue(OutboxOp.MoveBlock, blockId)
    }

    override suspend fun setCover(essayId: String, cover: Picture?) {
        val url = when (cover) {
            is Picture.Local -> if (cover.uri.startsWith("content:")) copied(cover.uri) ?: return unreadableState.emit(1) else cover.uri
            is Picture.Remote -> cover.url
            else -> null
        }
        write {
            val stored = dao.essay(essayId) ?: return@write
            if (cover is Picture.Sample) return@write dao.upsertEssays(listOf(stored.copy(sampleCover = cover.art.name)))
            dao.upsertEssays(listOf(stored.copy(coverUrl = url, sampleCover = if (cover == null) null else stored.sampleCover, editedAt = clock().toEpochMilli())))
            if (!stored.sample) queue(OutboxOp.SaveCover, essayId)
        }
    }

    override suspend fun deleteEssay(essayId: String): Unit = editing {
        write {
            val stored = dao.essay(essayId) ?: return@write
            dao.deleteBlocksOf(listOf(essayId))
            dao.deleteEssays(listOf(essayId))
            stored.pageId?.let { queue(OutboxOp.DeleteEssay, it) }
        }
    }

    /**
     * The + of an essay is queued for Notion at once, but the sync makes no page for it while it is untouched,
     * so dropping it here is all it takes: Notion never hears of the essay.
     */
    override suspend fun discardIfUntouched(essayId: String): Unit = editing {
        write {
            discard(dao.essay(essayId) ?: return@write)
        }
    }

    /**
     * Untouched essays whose editor never got to say it was left, because Leaf was killed while it was open.
     * For when Leaf starts; one made since then is left alone, it may be on screen.
     */
    suspend fun discardLeftovers(): Unit = editing {
        write { dao.allEssays().filter { it.id !in madeHere }.forEach { discard(it) } }
    }

    private suspend fun discard(row: EssayEntity) {
        if (row.pageId != null || beingCreated(row.id) || !row.untouched(dao.blocksOf(row.id))) return
        dao.dropOpsOf(row.id)
        dao.deleteBlocksOf(listOf(row.id))
        dao.deleteEssays(listOf(row.id))
    }

    override suspend fun copyToEssay(scribbleIds: Set<String>, essayId: String?): String {
        val picked = dao.scribbles(scribbleIds).map { it.toScribble() }
        val target = essayId?.let { dao.essay(it) }
        if (target == null) {
            val created = newEssay()
            val withCopies = WallRules.copyInto(created, picked, clock(), newId)
            updateEssay(withCopies)
            return created.id
        }
        val existing = target.toEssay(dao.blocksOf(target.id))
        updateEssay(WallRules.copyInto(existing, picked, clock(), newId))
        return target.id
    }

    override fun unsent(essayId: String): Flow<Boolean> = dao.essayUnsent(essayId).distinctUntilChanged()

    override suspend fun loadEssayBody(essayId: String) = loadBody(essayId)

    override suspend fun refreshEssayBody(essayId: String) = refreshBody(essayId)

    override suspend fun photoBytes(blockId: String): ByteArray? {
        val row = dao.block(blockId) ?: return null
        val photo = row.photo ?: return null
        if (photo.startsWith("file:")) return withContext(Dispatchers.IO) { readPhoto(photo) }
        // A stored Notion link may have expired; ask for a fresh one when the first try fails.
        return downloadPhoto(photo) ?: row.blockId?.let { freshFileUrl(it) }?.let { downloadPhoto(it) }
    }

    override suspend fun fileUrl(blockId: String): String? {
        val row = dao.block(blockId) ?: return null
        return row.blockId?.let { freshFileUrl(it) } ?: row.photo
    }

    /**
     * A photo picked into an essay arrives as a content URI; keep a copy, like a scribble's. The editor
     * may keep sending the content URI until it adopts the stored row, so a block already stored reuses
     * its copy instead of importing the photo again on every keystroke. A new photo that cannot be read is left
     * out, only its words stay; a block already stored is never taken away here.
     */
    private suspend fun EssayBlock.storedPhoto(): EssayBlock? {
        val block = this as? EssayBlock.Photo ?: return this
        val local = block.picture as? Picture.Local ?: return this
        if (!local.uri.startsWith("content:")) return this
        val stored = dao.block(id)
        stored?.photo?.takeIf { it.startsWith("file:") }?.let { return block.copy(picture = Picture.Local(it)) }
        val copy = if (id in leftOut) null else copied(local.uri)
        if (copy == null) {
            if (stored?.photo != null) return this
            leftOut += id
            return block.caption.takeIf { it.isNotBlank() }?.let { EssayBlock.Paragraph(id, it) }
        }
        return block.copy(picture = Picture.Local(copy))
    }

    /** A copy in app storage; null when the picture cannot be read, which must not take the words down with it. */
    private suspend fun copied(uri: String): String? = withContext(Dispatchers.IO) { runCatching { importPhoto(uri) }.getOrNull() }

    /**
     * The local change and its outbox op in one transaction. Apart, a crash in between left a change that
     * was never sent and that the next pull wrote over; and leaving the screen must not cancel it half-way.
     */
    private suspend fun write(change: suspend () -> Unit) = withContext(NonCancellable) { dao.atomically(change) }

    private suspend fun editing(change: suspend () -> Unit) = withContext(NonCancellable) { essayWrites.withLock { change() } }

    private suspend fun queue(op: String, target: String) {
        if (!isConnected()) return
        if (op != OutboxOp.DeleteScribble && op != OutboxOp.DeleteBlock && dao.pendingOps().any { it.op == op && it.targetId == target }) return
        dao.enqueue(OutboxEntity(op = op, targetId = target))
        requestSync()
    }
}

fun Essay.toEntity(sample: Boolean = false): EssayEntity = EssayEntity(
    id = id,
    pageId = null,
    title = title,
    color = color.apiName,
    pinned = pinned,
    editedAt = editedAt.toEpochMilli(),
    sampleCover = (cover as? Picture.Sample)?.art?.name,
    preview = previewText.take(400),
    bodyLoaded = true,
    sample = sample,
    tags = tagColumn(tags),
    coverUrl = (cover as? Picture.Local)?.uri ?: (cover as? Picture.Remote)?.url,
    createdAt = createdAt?.toEpochMilli(),
)
