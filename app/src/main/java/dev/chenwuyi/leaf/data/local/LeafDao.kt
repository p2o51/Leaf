package dev.chenwuyi.leaf.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.notion.NotionJson
import kotlinx.coroutines.flow.Flow

@Dao
interface LeafDao {
    @Query("SELECT * FROM scribbles")
    fun scribbles(): Flow<List<ScribbleEntity>>

    @Query("SELECT * FROM scribbles")
    suspend fun allScribbles(): List<ScribbleEntity>

    @Query("SELECT * FROM scribbles WHERE id = :id")
    suspend fun scribble(id: String): ScribbleEntity?

    @Query("SELECT * FROM scribbles WHERE id IN (:ids)")
    suspend fun scribbles(ids: Collection<String>): List<ScribbleEntity>

    @Upsert
    suspend fun upsertScribbles(items: List<ScribbleEntity>)

    @Query("DELETE FROM scribbles WHERE id IN (:ids)")
    suspend fun deleteScribbles(ids: Collection<String>)

    @Query("SELECT * FROM essays")
    fun essays(): Flow<List<EssayEntity>>

    @Query("SELECT * FROM essays")
    suspend fun allEssays(): List<EssayEntity>

    @Query("SELECT * FROM essays WHERE id = :id")
    suspend fun essay(id: String): EssayEntity?

    @Upsert
    suspend fun upsertEssays(items: List<EssayEntity>)

    @Query("DELETE FROM essays WHERE id IN (:ids)")
    suspend fun deleteEssays(ids: Collection<String>)

    @Query("SELECT * FROM essay_blocks ORDER BY essayId, position")
    fun blocks(): Flow<List<EssayBlockEntity>>

    @Query("SELECT * FROM essay_blocks WHERE essayId = :essayId ORDER BY position")
    suspend fun blocksOf(essayId: String): List<EssayBlockEntity>

    @Query("SELECT * FROM essay_blocks WHERE id = :id")
    suspend fun block(id: String): EssayBlockEntity?

    @Upsert
    suspend fun upsertBlocks(items: List<EssayBlockEntity>)

    @Query("DELETE FROM essay_blocks WHERE id IN (:ids)")
    suspend fun deleteBlocks(ids: Collection<String>)

    @Query("DELETE FROM essay_blocks WHERE essayId IN (:essayIds)")
    suspend fun deleteBlocksOf(essayIds: Collection<String>)

    @Transaction
    suspend fun replaceBlocks(essayId: String, items: List<EssayBlockEntity>) {
        deleteBlocksOf(listOf(essayId))
        upsertBlocks(items)
    }

    /** Swaps in a fetched body unless the essay changed locally since [expected] was read. */
    @Transaction
    suspend fun replaceBodyIfUnchanged(essayId: String, expected: List<EssayBlockEntity>, items: List<EssayBlockEntity>): Boolean {
        val current = blocksOf(essayId)
        val waiting = pendingOps().map { it.targetId }.toSet()
        // A row Notion never got (no block ID) exists only here, whether or not its op is still queued.
        if (current != expected || essayId in waiting || current.any { it.id in waiting || (it.blockId == null && (it.text.isNotBlank() || it.photo != null)) }) return false
        replaceBlocks(essayId, items)
        essay(essayId)?.let { upsertEssays(listOf(it.copy(bodyLoaded = true))) }
        return true
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun enqueue(item: OutboxEntity)

    /** The first op after [seq], so a run can step over one that failed and still send the rest. */
    @Query("SELECT * FROM outbox WHERE seq > :seq ORDER BY seq LIMIT 1")
    suspend fun nextOp(seq: Long): OutboxEntity?

    @Query("SELECT * FROM outbox ORDER BY seq")
    suspend fun pendingOps(): List<OutboxEntity>

    /**
     * How many scribbles and essays have a change Notion does not have yet. An essay counts once however
     * many of its blocks wait; an op whose row is gone has nothing left to send and does not count.
     */
    @Query(UnsentCount)
    fun pendingCount(): Flow<Int>

    @Query(UnsentCount)
    suspend fun unsentCount(): Int

    /**
     * Whether [essayId] has a change Notion does not have yet: its own row or any of its blocks. A block's
     * deletion is queued under its Notion ID and no longer says whose it was, so while one waits every
     * essay counts as waiting: better than saying one is synced when it is not.
     */
    @Query(
        """
        SELECT EXISTS (SELECT 1 FROM outbox WHERE op = 'delete_block'
            OR (op IN ('save_essay', 'save_cover') AND targetId = :essayId)
            OR (op IN ('save_block', 'move_block') AND targetId IN (SELECT id FROM essay_blocks WHERE essayId = :essayId)))
        """,
    )
    fun essayUnsent(essayId: String): Flow<Boolean>

    /** Runs [work] as one transaction: a local write and its outbox op land together or not at all. */
    @Transaction
    suspend fun atomically(work: suspend () -> Unit) = work()

    // Links a row to what Notion created for it without writing the row back: text typed while the call was
    // out must survive. Each returns 0 when the row is gone (or restyled) and the new block has no owner.
    @Query("UPDATE scribbles SET blockId = :blockId WHERE id = :id")
    suspend fun linkScribble(id: String, blockId: String): Int

    @Query("UPDATE essays SET pageId = :pageId WHERE id = :id")
    suspend fun linkEssay(id: String, pageId: String): Int

    @Query("UPDATE essay_blocks SET blockId = :blockId WHERE id = :id AND type = :type")
    suspend fun linkBlock(id: String, type: String, blockId: String): Int

    @Query("INSERT INTO outbox (op, targetId, attempts) SELECT 'save_scribble', id, 0 FROM scribbles WHERE sample = 0 AND blockId IS NULL AND id NOT IN (SELECT targetId FROM outbox WHERE op = 'save_scribble') ORDER BY createdAt")
    suspend fun queueNewScribbles()

    @Query("INSERT INTO outbox (op, targetId, attempts) SELECT 'save_essay', id, 0 FROM essays WHERE sample = 0 AND pageId IS NULL AND id NOT IN (SELECT targetId FROM outbox WHERE op = 'save_essay') ORDER BY editedAt")
    suspend fun queueNewEssays()

    @Query("INSERT INTO outbox (op, targetId, attempts) SELECT 'save_cover', id, 0 FROM essays WHERE sample = 0 AND pageId IS NULL AND coverUrl LIKE 'file:%' AND id NOT IN (SELECT targetId FROM outbox WHERE op = 'save_cover')")
    suspend fun queueNewCovers()

    @Query("INSERT INTO outbox (op, targetId, attempts) SELECT 'save_block', b.id, 0 FROM essay_blocks b JOIN essays e ON e.id = b.essayId WHERE e.sample = 0 AND b.blockId IS NULL AND (b.type IN (:types) OR (b.type = 'image' AND b.photo IS NOT NULL)) AND b.id NOT IN (SELECT targetId FROM outbox WHERE op = 'save_block') ORDER BY b.essayId, b.position")
    suspend fun queueNewBlocks(types: Collection<String>)

    /**
     * Queues whatever Notion never got: written before Leaf was connected, or left behind when an op was
     * lost. Rows already queued are not queued twice.
     */
    @Transaction
    suspend fun queueUnsynced() {
        queueNewScribbles()
        queueNewEssays()
        queueNewBlocks(NotionJson.TEXT_TYPES + EssayBlock.Divider)
        queueNewCovers()
    }

    /** Every photo a row still points at. */
    @Query("SELECT localPhoto FROM scribbles WHERE localPhoto IS NOT NULL UNION SELECT coverUrl FROM essays WHERE coverUrl IS NOT NULL UNION SELECT photo FROM essay_blocks WHERE photo IS NOT NULL")
    suspend fun photosInUse(): List<String>

    @Query("SELECT (SELECT COUNT(*) FROM scribbles WHERE sample = 0) + (SELECT COUNT(*) FROM essays WHERE sample = 0)")
    suspend fun ownCount(): Int

    /** Forgets what was still to be sent of an essay that is being removed, its blocks included. */
    @Query("DELETE FROM outbox WHERE targetId = :essayId OR targetId IN (SELECT id FROM essay_blocks WHERE essayId = :essayId)")
    suspend fun dropOpsOf(essayId: String)

    @Query("DELETE FROM outbox WHERE seq = :seq")
    suspend fun done(seq: Long)

    @Query("UPDATE outbox SET attempts = attempts + 1 WHERE seq = :seq")
    suspend fun failedOnce(seq: Long)

    @Query("DELETE FROM outbox")
    suspend fun clearOutbox()

    @Query("DELETE FROM scribbles WHERE sample = 1")
    suspend fun deleteSampleScribbles()

    @Query("DELETE FROM essay_blocks WHERE essayId IN (SELECT id FROM essays WHERE sample = 1)")
    suspend fun deleteSampleBlocks()

    @Query("DELETE FROM essays WHERE sample = 1")
    suspend fun deleteSampleEssays()

    @Transaction
    suspend fun clearSamples() {
        deleteSampleScribbles()
        deleteSampleBlocks()
        deleteSampleEssays()
    }

    @Query("DELETE FROM scribbles")
    suspend fun deleteAllScribbles()

    @Query("DELETE FROM essays")
    suspend fun deleteAllEssays()

    @Query("DELETE FROM essay_blocks")
    suspend fun deleteAllBlocks()

    @Transaction
    suspend fun clearAll() {
        deleteAllScribbles()
        deleteAllBlocks()
        deleteAllEssays()
        clearOutbox()
    }

    /**
     * Empties the local copy, but only when no more than [confirmed] unsent changes would go with it: the
     * number the person agreed to lose. Returns 0 when done, otherwise how many there are now, untouched.
     */
    @Transaction
    suspend fun leave(confirmed: Int): Int {
        queueUnsynced()
        // An essay nobody has written in is nothing to lose, so it is not asked about.
        allEssays().forEach { if (it.pageId == null && it.untouched(blocksOf(it.id))) dropOpsOf(it.id) }
        val unsent = unsentCount()
        if (unsent > confirmed) return unsent
        clearAll()
        return 0
    }

    @Query("UPDATE scribbles SET blockId = NULL")
    suspend fun unlinkScribbles()

    @Query("UPDATE essays SET pageId = NULL")
    suspend fun unlinkEssays()

    @Query("UPDATE essay_blocks SET blockId = NULL")
    suspend fun unlinkBlocks()

    /**
     * Before moving to another database: what has unsent changes stays, whole and as if never synced, so it
     * is created there; the rest was only a copy of the old database. Old block and page IDs mean nothing
     * in the new one, so unsent deletions go too.
     */
    @Transaction
    suspend fun keepOnlyUnsent() {
        queueUnsynced()
        val ops = pendingOps()
        fun targets(vararg kinds: String) = ops.filter { it.op in kinds }.map { it.targetId }.toSet()
        val scribbles = targets(OutboxOp.SaveScribble)
        val essays = targets(OutboxOp.SaveEssay, OutboxOp.SaveCover) +
            targets(OutboxOp.SaveBlock, OutboxOp.MoveBlock).mapNotNull { block(it)?.essayId }
        // In batches: SQLite caps the number of values one statement can carry.
        allScribbles().map { it.id }.filter { it !in scribbles }.chunked(500).forEach { deleteScribbles(it) }
        allEssays().map { it.id }.filter { it !in essays }.chunked(500).forEach { deleteBlocksOf(it); deleteEssays(it) }
        unlinkScribbles()
        unlinkEssays()
        unlinkBlocks()
        clearOutbox()
        queueUnsynced()
    }

    private companion object {
        const val UnsentCount = """
            SELECT COUNT(DISTINCT item) FROM (
                SELECT CASE
                    WHEN op = 'save_scribble' THEN (SELECT id FROM scribbles WHERE id = targetId)
                    WHEN op IN ('save_essay', 'save_cover') THEN (SELECT id FROM essays WHERE id = targetId)
                    WHEN op IN ('save_block', 'move_block') THEN (SELECT essayId FROM essay_blocks WHERE id = targetId)
                    ELSE targetId
                END AS item FROM outbox)
        """
    }
}
