package dev.chenwuyi.leaf.data.sync

import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.local.EssayBlockEntity
import dev.chenwuyi.leaf.data.local.EssayEntity
import dev.chenwuyi.leaf.data.local.LeafDao
import dev.chenwuyi.leaf.data.local.OutboxEntity
import dev.chenwuyi.leaf.data.local.OutboxOp
import dev.chenwuyi.leaf.data.local.ScribbleEntity
import dev.chenwuyi.leaf.data.local.tagColumn
import dev.chenwuyi.leaf.data.local.untouched
import dev.chenwuyi.leaf.data.notion.DataSourceInfo
import dev.chenwuyi.leaf.data.notion.LeafNotion
import dev.chenwuyi.leaf.data.notion.LeafSchema
import dev.chenwuyi.leaf.data.notion.NotionException
import dev.chenwuyi.leaf.data.notion.NotionFailure
import dev.chenwuyi.leaf.data.notion.NotionJson
import dev.chenwuyi.leaf.data.notion.PropertyInfo
import dev.chenwuyi.leaf.data.notion.RemoteRow
import dev.chenwuyi.leaf.data.notion.RemoteScribble
import dev.chenwuyi.leaf.data.settings.Connection
import dev.chenwuyi.leaf.data.settings.ConnectionStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Running : SyncStatus
    /** Will retry by itself (offline, rate limited). */
    data class Waiting(val message: String) : SyncStatus
    /**
     * Needs the person: the token stopped working ([signIn]: only signing in again helps), the database is
     * no longer shared, or something could not be sent.
     */
    data class NeedsAttention(val message: String, val signIn: Boolean = false) : SyncStatus
}

enum class RunResult { Done, RetryLater, Stopped }

/** Previews fetched side by side; the client still spaces their starts to Notion's three a second. */
private const val PreviewBatch = 3

/** Notion's answers that are about one change, not the connection: the rest of the queue still goes out. */
private val Refused = setOf(NotionFailure.InvalidInput, NotionFailure.NotFound)

/** Ops that carry nothing the person wrote, so one Notion keeps refusing may be dropped. */
private val Removals = setOf(OutboxOp.DeleteScribble, OutboxOp.DeleteBlock, OutboxOp.DeleteEssay)

/**
 * Moves changes between Room and Notion. Push drains the outbox in order; pull mirrors the wall page
 * and the essay rows, never overwriting anything that still has a change waiting in the outbox. A change
 * that cannot be sent stays in the outbox, which is also what keeps the pull off it.
 */
class SyncEngine(
    private val dao: LeafDao,
    private val notion: LeafNotion,
    private val store: ConnectionStore,
    private val readPhoto: (String) -> ByteArray? = { null },
    private val downloadPhoto: suspend (String) -> ByteArray? = { null },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val auth: NotionAuth = NotionAuth(store, relay = null),
) {
    private val mutex = Mutex()
    private val leaving = AtomicInteger()
    @Volatile private var current: Job? = null
    private val statusState = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = statusState.asStateFlow()

    /** Essays whose page Notion was asked for and that are not linked to one: it may exist all the same. */
    private val creating: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun beingCreated(essayId: String): Boolean = essayId in creating

    /** One piece of sync work at a time; [alone] cuts it short, and it then returns [cut]. */
    private suspend fun <T> turn(cut: T, work: suspend () -> T): T = mutex.withLock {
        if (leaving.get() > 0) return@withLock cut
        try {
            coroutineScope { async { work() }.also { current = it }.await() }
        } catch (stopped: CancellationException) {
            // Our own caller was cancelled (WorkManager stopped the job): that is not ours to swallow.
            currentCoroutineContext().ensureActive()
            cut
        } finally {
            current = null
        }
    }

    /**
     * Runs [change] with no sync under way, for swapping the database underneath. The sync in progress is
     * cancelled rather than waited for: it can sit in a backoff for minutes, and what it was doing is for
     * a database Leaf is leaving. [change] itself always runs to its end.
     */
    suspend fun <T> alone(change: suspend () -> T): T {
        leaving.incrementAndGet()
        try {
            current?.cancel()
            return mutex.withLock { withContext(NonCancellable) { change() } }
        } finally {
            leaving.decrementAndGet()
        }
    }

    /** Push then pull. Safe to call from several places; runs one at a time. */
    suspend fun run(pull: Boolean = true): RunResult = turn(RunResult.RetryLater) {
        try {
            sync(pull)
        } finally {
            // Cut short, the run said nothing about how it went; 同步中 must not stay up until the next one.
            statusState.compareAndSet(SyncStatus.Running, SyncStatus.Idle)
        }
    }

    private suspend fun sync(pull: Boolean): RunResult {
        val connection = store.connection.value ?: return RunResult.Done
        val token = store.token() ?: return stop("登录信息读不出来，请重新登录", signIn = true)
        statusState.value = SyncStatus.Running
        return try {
            // An OAuth token that expired mid-run is refreshed once; the outbox keeps whatever had not gone out.
            val unsent = auth.withToken(token) { current ->
                push(current, connection).also { if (pull) pull(current, connection) }
            }
            statusState.value = if (unsent == 0) SyncStatus.Idle else SyncStatus.NeedsAttention("$unsent 处修改没传上去，下次同步再试")
            RunResult.Done
        } catch (failure: NotionException) {
            when (failure.reason) {
                NotionFailure.RateLimited, NotionFailure.Unavailable -> {
                    statusState.value = SyncStatus.Waiting(failure.userMessage)
                    RunResult.RetryLater
                }
                else -> stop(failure.userMessage, signIn = failure.reason == NotionFailure.Unauthorized)
            }
        }
    }

    private fun stop(message: String, signIn: Boolean = false): RunResult {
        statusState.value = SyncStatus.NeedsAttention(message, signIn)
        return RunResult.Stopped
    }

    private fun source(c: Connection) = DataSourceInfo(c.dataSourceId, c.databaseName, listOf(PropertyInfo("title", c.titleProperty, "title")))

    // ---- push -------------------------------------------------------------------------------

    /** Sends everything waiting, in order. Returns how many scribbles and essays could not be sent this time. */
    private suspend fun push(token: String, c: Connection): Int {
        dao.queueUnsynced()
        val unsent = mutableSetOf<String>()
        // A change Notion refuses, or a photo that cannot be read, must not block the queue: it is stepped
        // over and stays in it for the next run. Dropping it would let the pull write over the words.
        var steppedOver = 0L
        while (true) {
            val op = dao.nextOp(steppedOver) ?: return unsent.size
            val settled = try {
                applyOp(token, c, op)
            } catch (failure: NotionException) {
                if (failure.reason !in Refused) throw failure
                if (op.op in Removals && op.attempts >= 2) {
                    dao.done(op.seq)
                } else {
                    dao.failedOnce(op.seq)
                    unsent += dao.block(op.targetId)?.essayId ?: op.targetId
                    steppedOver = op.seq
                }
                continue
            }
            // Checked and removed in one step: an edit in between would find its op still queued, add none,
            // and then lose it here.
            dao.atomically { if (settled()) dao.done(op.seq) }
        }
    }

    /** Sends [op]; the returned check is false when the local row changed meanwhile, so the op runs again. */
    private suspend fun applyOp(token: String, c: Connection, op: OutboxEntity): suspend () -> Boolean {
        when (op.op) {
            OutboxOp.SaveScribble -> dao.scribble(op.targetId)?.let { row ->
                pushScribble(token, c, row)
                return { dao.scribble(row.id)?.sameContent(row) ?: true }
            }
            OutboxOp.DeleteScribble, OutboxOp.DeleteBlock -> notion.deleteBlock(token, op.targetId)
            OutboxOp.SaveEssay -> dao.essay(op.targetId)?.let { row ->
                pushEssay(token, c, row)
                return { dao.essay(row.id)?.let { it.title == row.title && it.color == row.color && it.pinned == row.pinned } ?: true }
            }
            OutboxOp.SaveBlock -> dao.block(op.targetId)?.let { row ->
                pushBlock(token, c, row)
                return { dao.block(row.id)?.let { it.text == row.text && it.color == row.color && it.type == row.type } ?: true }
            }
            OutboxOp.SaveCover -> dao.essay(op.targetId)?.let { row ->
                pushCover(token, c, row)
                return { dao.essay(row.id)?.let { it.coverUrl == row.coverUrl } ?: true }
            }
            OutboxOp.DeleteEssay -> notion.trashPage(token, op.targetId)
            OutboxOp.MoveBlock -> moveBlock(token, c, op)
        }
        return { true }
    }

    /** A picture's bytes from the local copy or, for one already in Notion, its link. */
    private suspend fun imageBytes(photo: String?): ByteArray? = when {
        photo == null -> null
        photo.startsWith("http") -> downloadPhoto(photo)
        else -> runCatching { readPhoto(photo) }.getOrNull()
    }

    /** Counted like a refusal: that change waits, the rest of the queue goes on. */
    private fun unreadable(): Nothing = throw NotionException(NotionFailure.InvalidInput)

    /**
     * Updates a block, or, when it was deleted in Notion while the edit waited here, writes it again with
     * [recreate]: between a deletion and newer words, the words win.
     */
    private suspend fun updateOr(token: String, blockId: String, body: JSONObject, recreate: suspend () -> Unit) {
        try {
            notion.updateBlock(token, blockId, body)
        } catch (failure: NotionException) {
            if (failure.reason !in Refused || !notion.isGone(token, blockId)) throw failure
            recreate()
        }
    }

    private fun ScribbleEntity.sameContent(other: ScribbleEntity) = text == other.text && color == other.color

    private suspend fun pushScribble(token: String, c: Connection, row: ScribbleEntity) {
        val color = NotionColor.fromApi(row.color)
        val blockId = row.blockId
        val isPhoto = row.localPhoto != null || row.remotePhoto != null
        suspend fun create() {
            val block = if (isPhoto) {
                // A restored photo from Notion has only its file URL; Notion's own URLs expire, so the
                // image goes up again as a new upload instead of being linked.
                val bytes = imageBytes(row.localPhoto) ?: imageBytes(row.remotePhoto) ?: unreadable()
                NotionJson.image(notion.uploadImage(token, "leaf-${row.id}.jpg", "image/jpeg", bytes), row.text)
            } else {
                NotionJson.paragraph(row.text, color)
            }
            val created = notion.append(token, c.wallPageId, listOf(block)).firstOrNull() ?: return
            if (dao.linkScribble(row.id, created.first) == 0) notion.deleteBlock(token, created.first)
        }
        when {
            blockId == null -> create()
            isPhoto -> updateOr(token, blockId, NotionJson.captionUpdate(row.text), ::create)
            else -> updateOr(token, blockId, NotionJson.textUpdate("paragraph", row.text, color), ::create)
        }
    }

    /**
     * The essay's page, created when it has none yet; null when the essay was deleted while it was being created,
     * or when nobody has written in it: + alone leaves nothing in Notion. The first word is a change of its own,
     * with its own op, so one typed right after this look still makes the page.
     */
    private suspend fun pageOf(token: String, c: Connection, row: EssayEntity): String? {
        row.pageId?.let { return it }
        if (row.untouched(dao.blocksOf(row.id))) return null
        creating += row.id
        val id = try {
            notion.createPage(token, source(c), row.title, LeafSchema.TypeEssay)
        } catch (failure: NotionException) {
            // A refusal is a clear no. With no answer in time, or one that makes no sense, the page may be there.
            if (failure.reason != NotionFailure.Unavailable && failure.reason != NotionFailure.InvalidResponse) creating -= row.id
            throw failure
        }
        val linked = dao.linkEssay(row.id, id) > 0
        creating -= row.id
        if (linked) return id
        notion.trashPage(token, id)
        return null
    }

    private suspend fun pushEssay(token: String, c: Connection, row: EssayEntity) {
        val pageId = pageOf(token, c, row) ?: return
        notion.updateEssay(token, source(c), pageId, row.title, NotionColor.fromApi(row.color), row.pinned)
    }

    /** A cover picked in Leaf goes up as a file upload; none clears Notion's. A Notion URL is already there. */
    private suspend fun pushCover(token: String, c: Connection, row: EssayEntity) {
        val pageId = pageOf(token, c, row) ?: return
        val cover = row.coverUrl
        when {
            cover == null -> notion.setCover(token, pageId, null)
            cover.startsWith("file:") -> {
                val bytes = imageBytes(cover) ?: unreadable()
                notion.setCover(token, pageId, notion.uploadImage(token, "leaf-cover-${row.id}.jpg", "image/jpeg", bytes))
            }
        }
    }

    private suspend fun pushBlock(token: String, c: Connection, row: EssayBlockEntity) {
        val essay = dao.essay(row.essayId) ?: return
        val isImage = row.type == "image"
        val isDivider = row.type == EssayBlock.Divider
        if (row.type !in NotionJson.TEXT_TYPES && !isImage && !isDivider) return
        val pageId = pageOf(token, c, essay) ?: return
        val color = NotionColor.fromApi(row.color)
        val blockId = row.blockId
        suspend fun create() {
            val block = if (isImage) {
                // Inserted in Leaf, the photo is a local copy (PhotoStore). Sample art has no file to send.
                val bytes = imageBytes(row.photo ?: return) ?: unreadable()
                NotionJson.image(notion.uploadImage(token, "leaf-${row.id}.jpg", "image/jpeg", bytes), row.text)
            } else if (isDivider) {
                NotionJson.divider()
            } else {
                NotionJson.textBlock(row.type, row.text, color)
            }
            appendInPlace(token, pageId, row, block)
        }
        when {
            blockId == null -> create()
            isImage -> updateOr(token, blockId, NotionJson.captionUpdate(row.text), ::create)
            !isDivider -> updateOr(token, blockId, NotionJson.textUpdate(row.type, row.text, color), ::create)
        }
    }

    /** Appends [block] after [row]'s nearest synced neighbour and links it to the row; returns its ID. */
    private suspend fun appendInPlace(token: String, pageId: String, row: EssayBlockEntity, block: JSONObject): String? {
        val siblings = dao.blocksOf(row.essayId).filter { it.blockId != null && it.id != row.id }
        val before = siblings.filter { it.position < row.position }.sortedByDescending { it.position }.mapNotNull { it.blockId }
        // A neighbour deleted in Notion cannot be written after; the next one up is tried instead, or the
        // new block could never be sent.
        val created = before.firstNotNullOfOrNull { after ->
            try {
                notion.append(token, pageId, listOf(block), after)
            } catch (failure: NotionException) {
                if (failure.reason !in Refused || !notion.isGone(token, after)) throw failure
                null
            }
        // Nothing synced before it but something after: it is the new first block (a restyled opening line).
        } ?: notion.append(token, pageId, listOf(block), atStart = siblings.any { it.position > row.position })
        val made = created.firstOrNull() ?: return null
        // Removed, or restyled into another type, while it was being created: the local row has no
        // use for this block, so delete it here; a restyled row is sent again as its new type.
        if (dao.linkBlock(row.id, row.type, made.first) > 0) return made.first
        notion.deleteBlock(token, made.first)
        return null
    }

    /**
     * Writes a dragged block again after its new neighbour, and only then deletes the old one, so nothing
     * is lost when the copy cannot be made. A photo is uploaded again because Notion's file URLs expire.
     */
    private suspend fun moveBlock(token: String, c: Connection, op: OutboxEntity) {
        val row = dao.block(op.targetId) ?: return
        val old = row.blockId ?: return pushBlock(token, c, row)
        val pageId = pageOf(token, c, dao.essay(row.essayId) ?: return) ?: return
        val block = when (row.type) {
            "image" -> {
                val bytes = row.photo?.let { downloadPhoto(it) } ?: notion.block(token, old)?.imageUrl?.let { downloadPhoto(it) }
                if (bytes == null) {
                    // A download that keeps failing leaves the photo where Notion has it rather than lose it.
                    if (op.attempts >= 2) return
                    dao.failedOnce(op.seq)
                    throw NotionException(NotionFailure.Unavailable)
                }
                NotionJson.image(notion.uploadImage(token, "leaf-${row.id}.jpg", "image/jpeg", bytes), row.text)
            }
            EssayBlock.Divider -> NotionJson.divider()
            in NotionJson.TEXT_TYPES -> if (row.fixed) return else NotionJson.textBlock(row.type, row.text, NotionColor.fromApi(row.color))
            else -> return
        }
        val created = appendInPlace(token, pageId, row, block)
        // Removed meanwhile, the row's own DeleteBlock (queued after this op) takes the old block away.
        if (created != null) notion.deleteBlock(token, old)
    }

    // ---- pull -------------------------------------------------------------------------------

    private suspend fun pending(): Set<String> = dao.pendingOps().map { it.targetId }.toSet()

    /** The essays with anything unsent in them: their own ops, or one for any of their blocks. */
    private suspend fun essaysWaiting(): Set<String> = pending().let { ops -> ops + ops.mapNotNull { dao.block(it)?.essayId } }

    suspend fun pull(token: String, c: Connection) {
        pullWall(token, c)
        pullEssays(token, c)
    }

    private suspend fun pullWall(token: String, c: Connection) {
        val remote = notion.wallScribbles(token, c.wallPageId)
        // One transaction from reading what waits to writing the rows, so an edit cannot slip in between
        // and be written over by what Notion said before it.
        dao.atomically { mirrorWall(remote) }
    }

    private suspend fun mirrorWall(remote: List<RemoteScribble>) {
        val waiting = pending()
        val local = dao.allScribbles().filter { !it.sample }
        val byBlock = local.filter { it.blockId != null }.associateBy { it.blockId }
        val upserts = remote.mapNotNull { r ->
            val mine = byBlock[r.blockId]
            when {
                // Deleted in Leaf, the delete still on its way out.
                mine == null && r.blockId in waiting -> null
                mine == null -> ScribbleEntity(newId(), r.blockId, r.text, r.color.apiName, r.createdAt.toEpochMilli(), remotePhoto = r.imageUrl)
                mine.id in waiting -> null
                // Local time is kept: a restored scribble is a new block in Notion but the same thought.
                else -> mine.copy(text = r.text, color = r.color.apiName, remotePhoto = r.imageUrl ?: mine.remotePhoto)
            }
        }
        dao.upsertScribbles(upserts)
        val remoteIds = remote.map { it.blockId }.toSet()
        val gone = local.filter { it.blockId != null && it.blockId !in remoteIds && it.id !in waiting }.map { it.id }
        if (gone.isNotEmpty()) dao.deleteScribbles(gone)
    }

    /**
     * Two passes, so a first pull shows every essay at once instead of one card per Notion round trip.
     * First, essays new to Leaf go in with their title, cover and tags but no preview yet, and the ones
     * Leaf already has wait (their old card stays right until its new preview is in). Then the previews
     * are fetched, newest first, a few at a time, and each card fills in as its preview arrives. A new
     * essay whose preview never came (the run was cut short) still has a blank one, so it is asked for
     * again next time.
     */
    private suspend fun pullEssays(token: String, c: Connection) {
        val rows = notion.rows(token, source(c)).filter { !it.isWall && it.pageId != c.wallPageId }
        var waiting = emptySet<String>()
        var local = emptyList<EssayEntity>()
        dao.atomically {
            waiting = pending()
            local = dao.allEssays().filter { !it.sample }
        }
        val byPage = local.filter { it.pageId != null }.associateBy { it.pageId }
        // Deleted in Leaf and not yet trashed in Notion: pulling it back would undo the delete.
        val incoming = rows.filter { r -> r.pageId !in waiting && byPage[r.pageId]?.id !in waiting }
        val ids = incoming.associate { r -> r.pageId to (byPage[r.pageId]?.id ?: newId()) }
        fun entity(r: RemoteRow, preview: String): EssayEntity {
            val mine = byPage[r.pageId]
            val changed = mine == null || mine.editedAt != r.editedAt.toEpochMilli()
            return EssayEntity(
                id = ids.getValue(r.pageId),
                pageId = r.pageId,
                title = r.title,
                color = r.color.apiName,
                pinned = r.pinned,
                editedAt = r.editedAt.toEpochMilli(),
                coverUrl = r.coverUrl,
                preview = preview,
                bodyLoaded = mine?.bodyLoaded == true && !changed,
                tags = tagColumn(r.tags),
                createdAt = r.createdAt?.toEpochMilli() ?: mine?.createdAt,
            )
        }
        val needPreview = incoming.filter { r ->
            val mine = byPage[r.pageId]
            mine == null || mine.editedAt != r.editedAt.toEpochMilli() || (mine.preview.isBlank() && !mine.bodyLoaded)
        }
        // An edit made in Leaf since the rows were read wins: that essay waits for the next pull. A delete is
        // queued under the page ID, and writing the row back would bring the card back from the dead.
        suspend fun write(items: List<Pair<RemoteRow, String>>) = dao.atomically {
            val nowWaiting = pending()
            dao.upsertEssays(items.filter { (r, _) -> ids.getValue(r.pageId) !in nowWaiting && r.pageId !in nowWaiting }.map { (r, preview) -> entity(r, preview) })
        }
        write(needPreview.filter { byPage[it.pageId] == null }.map { it to "" })
        write((incoming - needPreview.toSet()).map { it to byPage.getValue(it.pageId).preview })

        for (batch in needPreview.sortedByDescending { it.editedAt }.chunked(PreviewBatch)) {
            val previews = coroutineScope {
                batch.map { r -> async { r to notion.children(token, r.pageId, limit = 8).mapNotNull(NotionJson::bodyBlock).filter { it.editable }
                    .joinToString(" ") { it.text }.trim().take(400) } }.awaitAll()
            }
            write(previews)
        }

        val remoteIds = rows.map { it.pageId }.toSet()
        dao.atomically {
            // An essay deleted in Notion stays here while any of its blocks has words that never got there.
            val unsent = essaysWaiting()
            val gone = local.filter { it.pageId != null && it.pageId !in remoteIds && it.id !in unsent }.map { it.id }
            dao.deleteBlocksOf(gone)
            dao.deleteEssays(gone)
        }
    }

    /** Notion's current link to a file or image block, signed afresh; null when offline or unconnected. */
    suspend fun fileUrl(blockId: String): String? {
        store.connection.value ?: return null
        val token = store.token() ?: return null
        return try { auth.withToken(token) { notion.block(it, blockId) }?.imageUrl } catch (_: java.io.IOException) { null }
    }

    /** Loads one essay's body unless it is loaded already or has edits still waiting to go out. */
    suspend fun loadBody(essayId: String): Unit = turn(Unit) { fetchBody(essayId, again = false) }

    /**
     * Fetches the body of the essay open in the 写作台 again, so edits made elsewhere (Notion, the Mac)
     * reach the open window. Only that one page is fetched, and only while nothing of it waits to go out.
     */
    suspend fun refreshBody(essayId: String): Unit = turn(Unit) { fetchBody(essayId, again = true) }

    private suspend fun fetchBody(essayId: String, again: Boolean) {
        store.connection.value ?: return
        val token = store.token() ?: return
        val essay = dao.essay(essayId) ?: return
        val pageId = essay.pageId ?: return
        if (essay.bodyLoaded && !again) return
        val waiting = pending()
        if (essayId in waiting || dao.blocksOf(essayId).any { it.id in waiting }) return
        val before = dao.blocksOf(essayId)
        val blocks = try { auth.withToken(token) { notion.essayBody(it, pageId) } } catch (_: NotionException) { return }
        // Blocks already known keep their local ID, so an edit made from the old list still lands on them.
        val known = before.filter { it.blockId != null }.associate { it.blockId to it.id }
        // A block deleted here whose DeleteBlock has not gone out yet is still in Notion; its op targets
        // the Notion block ID, so drop it from the fetched body rather than bring it back.
        val rows = blocks.filter { it.blockId !in waiting }.mapIndexed { i, b ->
            EssayBlockEntity(known[b.blockId] ?: newId(), essayId, i, b.blockId, b.type, b.text, b.color.apiName, photo = b.imageUrl, fixed = b.fixed)
        }
        // The editor writes without this mutex, so typing during the fetch must win over the fetched body.
        dao.replaceBodyIfUnchanged(essayId, before, rows)
    }
}
