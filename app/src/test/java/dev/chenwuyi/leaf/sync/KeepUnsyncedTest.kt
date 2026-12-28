package dev.chenwuyi.leaf.sync

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.SampleData
import dev.chenwuyi.leaf.data.local.EssayBlockEntity
import dev.chenwuyi.leaf.data.local.EssayEntity
import dev.chenwuyi.leaf.data.local.LeafDao
import dev.chenwuyi.leaf.data.local.LeafDatabase
import dev.chenwuyi.leaf.data.local.OutboxEntity
import dev.chenwuyi.leaf.data.local.OutboxOp
import dev.chenwuyi.leaf.data.local.RoomLeafRepository
import dev.chenwuyi.leaf.data.local.ScribbleEntity
import dev.chenwuyi.leaf.data.notion.LeafNotion
import dev.chenwuyi.leaf.data.notion.NotionClient
import dev.chenwuyi.leaf.data.notion.NotionCredential
import dev.chenwuyi.leaf.data.notion.NotionException
import dev.chenwuyi.leaf.data.notion.NotionFailure
import dev.chenwuyi.leaf.data.notion.NotionOAuthRelay
import dev.chenwuyi.leaf.data.notion.NotionOAuthTokens
import dev.chenwuyi.leaf.data.settings.Connection
import dev.chenwuyi.leaf.data.settings.ConnectionStore
import dev.chenwuyi.leaf.data.settings.MemoryConnectionStore
import dev.chenwuyi.leaf.data.sync.CredentialNotSaved
import dev.chenwuyi.leaf.data.sync.NotionAuth
import dev.chenwuyi.leaf.data.sync.NotionSetup
import dev.chenwuyi.leaf.data.sync.RunResult
import dev.chenwuyi.leaf.data.sync.SyncEngine
import dev.chenwuyi.leaf.data.sync.SyncStatus
import dev.chenwuyi.leaf.data.sync.Unsent
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Writing that has not reached Notion is never lost without the person saying so. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class KeepUnsyncedTest {
    private val old = FakeNotion().apply { rows += row("wall", "涂鸦墙", "涂鸦墙") }
    private val other = FakeNotion("ds2", "新库").apply { rows += row("wall2", "涂鸦墙", "涂鸦墙") }
    private val server = MockWebServer().apply { dispatcher = old }
    private val connection = Connection("WS", "ds", "随笔库", "Name", "wall")
    private val dead = NotionCredential.OAuth("access-dead", "refresh-dead")
    private val good = NotionCredential.OAuth("access-new", "refresh-new")
    private var photos: (String) -> ByteArray? = { null }
    private var downloads: (String) -> ByteArray? = { null }
    private lateinit var db: LeafDatabase
    private lateinit var notion: LeafNotion

    @Before
    fun setUp() {
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LeafDatabase::class.java).allowMainThreadQueries().build()
        notion = LeafNotion(NotionClient(baseUrl = "http://127.0.0.1:${server.port}/v1/".toHttpUrl(), requestIntervalMillis = 0))
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    /** One Leaf process over [store]; a second one over the same store and database is a restart. */
    private inner class Leaf(val store: ConnectionStore, relay: NotionOAuthRelay? = SpentRelay) {
        val engine = SyncEngine(db.dao(), notion, store, readPhoto = { photos(it) }, downloadPhoto = { downloads(it) }, auth = NotionAuth(store, relay))
        val setup = NotionSetup(notion, store, db.dao(), engine, relay)
        val repo = RoomLeafRepository(db.dao(), isConnected = { store.connection.value != null }, requestSync = {})

        suspend fun signInTo(credential: NotionCredential = good, unsent: Unsent? = null): Int {
            val (workspace, sources) = setup.discover(credential.accessToken)
            return setup.connect(credential, workspace, sources.single(), unsent)
        }
    }

    private fun connected(credential: NotionCredential? = good, relay: NotionOAuthRelay? = SpentRelay) = Leaf(MemoryConnectionStore(connection, credential), relay)

    private object SpentRelay : NotionOAuthRelay {
        override suspend fun exchange(code: String) = throw NotionException(NotionFailure.Unauthorized, 400)
        override suspend fun refresh(refreshToken: String): NotionOAuthTokens = throw NotionException(NotionFailure.Unauthorized, 400)
    }

    private suspend fun ops() = db.dao().pendingOps()
    private suspend fun words() = db.dao().allScribbles().map { it.text }.toSet()

    // ---- signing in again ---------------------------------------------------------------------

    @Test
    fun should_keep_and_send_waiting_edits_when_signing_in_again_to_the_same_database() = runBlocking {
        val leaf = connected()
        old.children["wall"] = mutableListOf(old.paragraph("b1", "一"))
        leaf.engine.run()
        val synced = db.dao().allScribbles().single()

        old.validToken = "nobody's"
        leaf.repo.addScribble("登录坏了以后写的", NotionColor.Default)
        leaf.repo.recolor(setOf(synced.id), NotionColor.Blue)
        assertEquals(RunResult.Stopped, leaf.engine.run())
        assertEquals(true, (leaf.engine.status.value as SyncStatus.NeedsAttention).signIn)
        assertEquals(2, ops().size)

        val fresh = NotionCredential.OAuth("access-2", "refresh-2")
        old.validToken = "access-2"
        assertEquals(0, leaf.signInTo(fresh))
        assertEquals(listOf("一", "登录坏了以后写的"), old.texts("wall"))
        assertEquals("blue_background", old.children.getValue("wall")[0].json.getJSONObject("paragraph").getString("color"))
        assertEquals(synced.id, db.dao().allScribbles().first { it.text == "一" }.id)
        assertEquals(fresh, leaf.store.credential())
        assertTrue(ops().isEmpty())
        assertEquals(SyncStatus.Idle, leaf.engine.status.value)
    }

    @Test
    fun should_stay_on_its_wall_when_the_same_database_has_an_older_one_too() = runBlocking {
        val leaf = connected()
        old.rows += old.row("wall0", "涂鸦墙", "涂鸦墙", edited = "2026-01-01T00:00:00.000Z")
        assertEquals(0, leaf.signInTo())
        assertEquals("wall", leaf.store.connection.value?.wallPageId)
    }

    @Test
    fun should_offer_signing_in_and_keep_edits_when_the_token_store_is_unreadable() = runBlocking {
        val leaf = connected(credential = null)
        leaf.repo.addScribble("凭据读不出来时写的", NotionColor.Default)
        assertEquals(RunResult.Stopped, leaf.engine.run())
        assertEquals(true, (leaf.engine.status.value as SyncStatus.NeedsAttention).signIn)
        assertEquals(1, ops().size)
        assertEquals(0, leaf.signInTo())
        assertEquals(listOf("凭据读不出来时写的"), old.texts("wall"))
    }

    @Test
    fun should_change_nothing_when_the_new_credential_cannot_be_saved() = runBlocking {
        val store = MemoryConnectionStore(connection, dead)
        val broken = object : ConnectionStore by store {
            override fun saveCredential(credential: NotionCredential) = throw IOException("disk full")
            override fun save(connection: Connection, credential: NotionCredential) = throw IOException("disk full")
        }
        val leaf = Leaf(broken)
        leaf.repo.addScribble("还没传上去", NotionColor.Default)
        val before = db.dao().allScribbles() to ops()
        assertTrue(runCatching { leaf.signInTo() }.exceptionOrNull() is CredentialNotSaved)
        server.dispatcher = other
        assertTrue(runCatching { leaf.signInTo(unsent = Unsent.Carry) }.exceptionOrNull() is CredentialNotSaved)
        assertTrue(runCatching { leaf.signInTo(unsent = Unsent.Discard(1)) }.exceptionOrNull() is CredentialNotSaved)
        assertEquals(before, db.dao().allScribbles() to ops())
        assertEquals(connection, store.connection.value)
    }

    // ---- another database ---------------------------------------------------------------------

    @Test
    fun should_ask_and_touch_neither_side_when_signing_in_elsewhere_with_waiting_edits() = runBlocking {
        val leaf = connected(dead)
        leaf.repo.addScribble("旧库的", NotionColor.Default)
        server.dispatcher = other
        assertEquals(1, leaf.signInTo())
        assertEquals(connection, leaf.store.connection.value)
        assertEquals(dead, leaf.store.credential())
        assertEquals(setOf("旧库的"), words())
        assertEquals(1, ops().size)
        assertTrue(other.log.none { it.startsWith("PATCH") || it.startsWith("POST pages") })
    }

    @Test
    fun should_create_only_the_unsent_writing_when_it_is_carried_to_another_database() = runBlocking {
        val leaf = connected()
        old.children["wall"] = mutableListOf(old.paragraph("b1", "旧库里已有"), old.paragraph("b2", "改之前"))
        old.rows += old.row("p1", "旧库随笔", "随笔")
        leaf.engine.run()
        val edited = db.dao().allScribbles().first { it.text == "改之前" }
        leaf.repo.recolor(setOf(edited.id), NotionColor.Red)
        leaf.repo.addScribble("新写的", NotionColor.Default)
        val essay = leaf.repo.newEssay()
        leaf.repo.updateEssay(essay.copy(title = "新随笔", blocks = listOf(EssayBlock.Paragraph("k1", "第一段"))))

        server.dispatcher = other
        assertEquals(3, leaf.signInTo())
        val before = old.log.size
        assertEquals(0, leaf.signInTo(unsent = Unsent.Carry))
        assertEquals(setOf("改之前", "新写的"), other.texts("wall2").toSet())
        val page = other.rows.last().getString("id")
        assertTrue("第一段" in other.texts(page))
        assertEquals(setOf("改之前", "新写的"), words())
        assertEquals(listOf("新随笔"), db.dao().allEssays().map { it.title })
        assertTrue(ops().isEmpty())
        assertEquals("ds2", leaf.store.connection.value?.dataSourceId)
        assertEquals(before, old.log.size)
    }

    @Test
    fun should_send_nothing_old_when_unsent_edits_are_discarded_for_another_database() = runBlocking {
        val leaf = connected(dead)
        leaf.repo.addScribble("不要了", NotionColor.Default)
        server.dispatcher = other
        assertEquals(0, leaf.signInTo(unsent = Unsent.Discard(1)))
        assertTrue(other.texts("wall2").isEmpty())
        assertTrue(words().isEmpty())
    }

    @Test
    fun should_ask_again_when_more_was_written_than_the_person_agreed_to_discard() = runBlocking {
        val leaf = connected(dead)
        leaf.repo.addScribble("一", NotionColor.Default)
        leaf.repo.addScribble("问过以后又写的", NotionColor.Default)
        server.dispatcher = other
        assertEquals(2, leaf.signInTo(unsent = Unsent.Discard(1)))
        assertEquals(setOf("一", "问过以后又写的"), words())
        assertEquals(dead, leaf.store.credential())
        assertEquals(connection, leaf.store.connection.value)
    }

    @Test
    fun should_move_without_asking_when_nothing_is_unsent() = runBlocking {
        val leaf = connected()
        old.children["wall"] = mutableListOf(old.paragraph("b1", "旧库的"))
        leaf.engine.run()
        other.children["wall2"] = mutableListOf(other.paragraph("c1", "新库的"))
        server.dispatcher = other
        assertEquals(0, leaf.signInTo())
        assertEquals(setOf("新库的"), words())
    }

    @Test
    fun should_not_pair_old_rows_with_the_new_database_when_leaf_dies_while_moving() = runBlocking {
        val store = MemoryConnectionStore(connection, dead)
        val dying = object : ConnectionStore by store {
            override fun save(connection: Connection, credential: NotionCredential) = throw IOException("process gone")
        }
        val leaf = Leaf(dying)
        db.dao().upsertScribbles(listOf(ScribbleEntity("s-old", "b1", "旧库里已有", "default", 0)))
        leaf.repo.addScribble("还没传上去", NotionColor.Default)
        server.dispatcher = other
        runCatching { leaf.signInTo(unsent = Unsent.Carry) }

        // Started again: still the old database by name, and the words are still here and still queued.
        val again = Leaf(store)
        assertEquals("ds", store.connection.value?.dataSourceId)
        assertEquals(setOf("还没传上去"), words())
        assertEquals(1, ops().size)
        assertEquals(0, again.signInTo(unsent = Unsent.Carry))
        assertEquals(listOf("还没传上去"), other.texts("wall2"))
    }

    // ---- disconnecting ------------------------------------------------------------------------

    @Test
    fun should_say_how_many_and_clear_nothing_when_disconnecting_with_unsent_edits() = runBlocking {
        val leaf = connected()
        leaf.repo.addScribble("一", NotionColor.Default)
        val essay = leaf.repo.newEssay()
        leaf.repo.updateEssay(essay.copy(title = "随笔", blocks = essay.blocks + EssayBlock.Paragraph("k1", "两段") + EssayBlock.Paragraph("k2", "算一处")))
        assertEquals(2, leaf.setup.unsent.first())
        assertEquals(2, leaf.setup.disconnect())
        assertEquals(setOf("一"), words())
        assertNotNull(leaf.store.connection.value)

        // Something more was written while the question was up: it was not part of the answer.
        leaf.repo.addScribble("又一条", NotionColor.Default)
        assertEquals(3, leaf.setup.disconnect(confirmed = 2))
        assertEquals(setOf("一", "又一条"), words())

        assertEquals(0, leaf.setup.disconnect(confirmed = 3))
        assertNull(leaf.store.connection.value)
        assertTrue(words().isEmpty() && ops().isEmpty())
    }

    @Test
    fun should_disconnect_at_once_when_everything_is_in_notion() = runBlocking {
        val leaf = connected()
        leaf.repo.addScribble("一", NotionColor.Default)
        leaf.engine.run()
        assertEquals(0, leaf.setup.disconnect())
        assertNull(leaf.store.connection.value)
        assertTrue(words().isEmpty())
    }

    @Test
    fun should_not_wait_out_a_backoff_nor_bring_rows_back_when_disconnecting_during_a_sync() = runBlocking {
        val leaf = connected()
        old.refuse = { _, path -> if (path == "data_sources/ds/query") 429 else null }
        old.retryAfter = 300
        old.children["wall"] = mutableListOf(old.paragraph("b1", "一"))
        val run = async(Dispatchers.Default) { leaf.engine.run() }
        withTimeout(10_000) { while (old.log.none { it.contains("query") }) delay(10) }
        withTimeout(5_000) { assertEquals(0, leaf.setup.disconnect()) }
        assertEquals(RunResult.RetryLater, run.await())
        assertTrue(words().isEmpty())
        assertEquals(SyncStatus.Idle, leaf.engine.status.value)
    }

    // ---- connecting for the first time --------------------------------------------------------

    @Test
    fun should_keep_and_send_what_was_written_before_when_connecting() = runBlocking {
        photos = { byteArrayOf(1) }
        val leaf = Leaf(MemoryConnectionStore())
        leaf.repo.seedSamplesIfEmpty()
        val mine = leaf.repo.addScribble("连接之前写的", NotionColor.Green)!!
        val essay = leaf.repo.newEssay()
        leaf.repo.updateEssay(essay.copy(title = "之前的随笔", pinned = true, blocks = essay.blocks + listOf(EssayBlock.Paragraph("k1", "第一段"), EssayBlock.Photo("k2", Picture.Local("file:///a.jpg"), "图"))))
        leaf.repo.setCover(essay.id, Picture.Local("file:///cover.jpg"))
        assertTrue(ops().isEmpty())

        assertEquals(0, leaf.signInTo())
        assertEquals(listOf("连接之前写的"), old.texts("wall"))
        val page = old.rows.last().getString("id")
        assertEquals(listOf("第一段", "图"), old.texts(page).filter { it.isNotEmpty() })
        assertTrue(old.log.any { it.startsWith("PATCH pages/$page") && it.contains("file_upload") })
        assertEquals(listOf(mine.id), db.dao().allScribbles().map { it.id })
        assertEquals(listOf(essay.id), db.dao().allEssays().map { it.id })
        assertTrue(ops().isEmpty())
    }

    @Test
    fun should_keep_a_sample_essay_only_when_the_person_wrote_in_it() = runBlocking {
        val leaf = Leaf(MemoryConnectionStore())
        leaf.repo.seedSamplesIfEmpty()
        val essays = leaf.repo.essays.first().associateBy { it.id }
        val written = essays.getValue("e24")
        leaf.repo.updateEssay(written.copy(blocks = written.blocks + EssayBlock.Paragraph("mine", "我自己加的一段")))
        leaf.repo.updateEssay(essays.getValue("e25").copy(pinned = true))
        leaf.signInTo()
        assertEquals(listOf("e24"), db.dao().allEssays().map { it.id })
        assertTrue("我自己加的一段" in old.texts(old.rows.last().getString("id")))
    }

    @Test
    fun should_not_send_a_sample_to_notion_when_it_was_deleted_and_brought_back() = runBlocking {
        val leaf = Leaf(MemoryConnectionStore())
        leaf.repo.seedSamplesIfEmpty()
        leaf.repo.restoreScribbles(leaf.repo.deleteScribbles(setOf(SampleData.scribbles.first().id)))
        leaf.signInTo()
        assertTrue(old.texts("wall").isEmpty())
        assertTrue(words().isEmpty())
    }

    // ---- changes that cannot be sent ----------------------------------------------------------

    @Test
    fun should_say_so_and_send_the_rest_when_a_photo_cannot_be_read() = runBlocking {
        val leaf = connected()
        leaf.repo.addScribble("照片", NotionColor.Default, Picture.Local("file:///gone.jpg"))
        leaf.repo.addScribble("后面的字", NotionColor.Default)
        assertEquals(RunResult.Done, leaf.engine.run())
        assertEquals(listOf("后面的字"), old.texts("wall"))
        assertEquals(SyncStatus.NeedsAttention("1 处修改没传上去，下次同步再试"), leaf.engine.status.value)
        assertEquals(1, ops().size)

        photos = { byteArrayOf(1) }
        leaf.engine.run()
        assertEquals(setOf("后面的字", "照片"), old.texts("wall").toSet())
        assertEquals(SyncStatus.Idle, leaf.engine.status.value)
    }

    @Test
    fun should_send_a_photo_an_older_leaf_left_behind_without_an_op() = runBlocking {
        val leaf = connected()
        db.dao().upsertScribbles(listOf(ScribbleEntity("s1", null, "落下的", "default", 0, localPhoto = "file:///a.jpg")))
        photos = { byteArrayOf(1) }
        leaf.engine.run()
        assertEquals(listOf("落下的"), old.texts("wall"))
    }

    @Test
    fun should_keep_an_essay_photo_and_cover_waiting_when_they_cannot_be_read() = runBlocking {
        val leaf = connected()
        db.dao().upsertEssays(listOf(EssayEntity("e1", "p1", "随笔", "default", false, 0, bodyLoaded = true)))
        old.rows += old.row("p1", "随笔", "随笔")
        val essay = leaf.repo.essays.first().single()
        leaf.repo.updateEssay(essay.copy(blocks = listOf(EssayBlock.Photo("i", Picture.Local("file:///a.jpg")))))
        leaf.repo.setCover("e1", Picture.Local("file:///cover.jpg"))
        leaf.engine.run()
        // One essay, however many things in it.
        assertEquals(SyncStatus.NeedsAttention("1 处修改没传上去，下次同步再试"), leaf.engine.status.value)
        assertEquals("file:///cover.jpg", db.dao().essay("e1")?.coverUrl)
        assertEquals(listOf(OutboxOp.SaveBlock, OutboxOp.SaveCover), ops().map { it.op })
    }

    @Test
    fun should_never_drop_or_write_over_words_notion_keeps_refusing() = runBlocking {
        val leaf = connected()
        old.children["wall"] = mutableListOf(old.paragraph("b1", "原来的"))
        leaf.engine.run()
        val row = db.dao().allScribbles().single()
        db.dao().upsertScribbles(listOf(row.copy(text = "改过的")))
        db.dao().enqueue(OutboxEntity(op = OutboxOp.SaveScribble, targetId = row.id))
        old.refuse = { method, path -> if (method == "PATCH" && path == "blocks/b1") 400 else null }
        repeat(5) { leaf.engine.run() }
        assertEquals(setOf("改过的"), words())
        assertTrue(leaf.engine.status.value is SyncStatus.NeedsAttention)
        old.refuse = { _, _ -> null }
        leaf.engine.run()
        assertTrue(ops().isEmpty())
        assertEquals(SyncStatus.Idle, leaf.engine.status.value)
    }

    @Test
    fun should_let_go_of_a_deletion_notion_keeps_refusing() = runBlocking {
        val leaf = connected()
        db.dao().enqueue(OutboxEntity(op = OutboxOp.DeleteBlock, targetId = "x1"))
        old.refuse = { method, _ -> if (method == "DELETE") 400 else null }
        repeat(3) { leaf.engine.run() }
        assertTrue(ops().isEmpty())
        assertEquals(SyncStatus.Idle, leaf.engine.status.value)
    }

    @Test
    fun should_write_an_edit_again_when_its_block_was_deleted_in_notion() = runBlocking {
        old.strict = true
        val leaf = connected()
        old.children["wall"] = mutableListOf(old.paragraph("b1", "一"))
        leaf.engine.run()
        leaf.repo.recolor(setOf(db.dao().allScribbles().single().id), NotionColor.Blue)
        old.children.getValue("wall").clear()
        leaf.engine.run()
        assertEquals(listOf("一"), old.texts("wall"))
        assertTrue(ops().isEmpty())
        assertEquals(1, words().size)
    }

    @Test
    fun should_still_place_a_new_block_when_its_neighbour_was_deleted_in_notion() = runBlocking {
        old.strict = true
        val leaf = connected()
        db.dao().upsertEssays(listOf(EssayEntity("e1", "p1", "随笔", "default", false, 0, bodyLoaded = true)))
        db.dao().upsertBlocks(listOf(EssayBlockEntity("k1", "e1", 0, "x1", "paragraph", "一", "default"), EssayBlockEntity("k2", "e1", 1, "x2", "paragraph", "二", "default"), EssayBlockEntity("k3", "e1", 2, "x3", "paragraph", "三", "default")))
        old.children["p1"] = mutableListOf(old.paragraph("x1", "一"), old.paragraph("x3", "三"))
        val essay = leaf.repo.essays.first().single()
        leaf.repo.updateEssay(essay.copy(blocks = essay.blocks.toMutableList().apply { add(2, EssayBlock.Paragraph("n", "二之后")) }))
        leaf.engine.run(pull = false)
        assertEquals(listOf("一", "二之后", "三"), old.texts("p1"))
        assertTrue(ops().isEmpty())
    }

    @Test
    fun should_keep_an_essay_deleted_in_notion_while_one_of_its_blocks_is_unsent() = runBlocking {
        old.strict = true
        val leaf = connected()
        db.dao().upsertEssays(listOf(EssayEntity("e1", "p1", "随笔", "default", false, 0, bodyLoaded = true)))
        db.dao().upsertBlocks(listOf(EssayBlockEntity("k1", "e1", 0, "x1", "paragraph", "一", "default")))
        val essay = leaf.repo.essays.first().single()
        leaf.repo.updateEssay(essay.copy(blocks = listOf(EssayBlock.Paragraph("k1", "一，又写了很多"))))
        old.refuse = { method, path -> if (method == "PATCH" && path.startsWith("blocks/p1")) 404 else null }
        repeat(4) { leaf.engine.run() }
        assertEquals("一，又写了很多", db.dao().block("k1")?.text)
        assertTrue(leaf.engine.status.value is SyncStatus.NeedsAttention)
    }

    @Test
    fun should_not_replace_a_body_that_holds_words_notion_never_got() = runBlocking {
        val leaf = connected()
        db.dao().upsertEssays(listOf(EssayEntity("e1", "p1", "随笔", "default", false, 0)))
        db.dao().upsertBlocks(listOf(EssayBlockEntity("k1", "e1", 0, null, "paragraph", "没有排队的一段", "default")))
        old.children["p1"] = mutableListOf(old.paragraph("x1", "Notion 里的"))
        leaf.engine.loadBody("e1")
        assertEquals(listOf("没有排队的一段"), db.dao().blocksOf("e1").map { it.text })
    }

    // ---- edits during a sync ------------------------------------------------------------------

    @Test
    fun should_send_the_newer_words_when_a_block_is_edited_while_it_is_being_created() = runBlocking {
        val leaf = connected()
        db.dao().upsertEssays(listOf(EssayEntity("e1", "p1", "随笔", "default", false, 0, bodyLoaded = true)))
        val essay = leaf.repo.essays.first().single()
        leaf.repo.updateEssay(essay.copy(blocks = listOf(EssayBlock.Paragraph("k1", "早"))))
        var typed = false
        old.duringAppend = { if (!typed) { typed = true; runBlocking { leaf.repo.updateEssay(essay.copy(blocks = listOf(EssayBlock.Paragraph("k1", "早上")))) } } }
        leaf.engine.run(pull = false)
        assertEquals(listOf("早上"), old.texts("p1"))
        assertTrue(ops().isEmpty())
    }

    @Test
    fun should_put_the_edit_and_its_op_in_together_or_not_at_all() = runBlocking {
        var die = false
        val store = MemoryConnectionStore(connection, good)
        // Leaf dies after the row is written, before its op is queued.
        val repo = RoomLeafRepository(db.dao(), isConnected = { if (die) throw IllegalStateException("process gone"); store.connection.value != null }, requestSync = {})
        db.dao().upsertScribbles(listOf(ScribbleEntity("s1", "b1", "一", "default", 0)))
        die = true
        runCatching { repo.recolor(setOf("s1"), NotionColor.Red) }
        assertEquals("default", db.dao().scribble("s1")?.color)
        assertTrue(ops().isEmpty())
    }

    @Test
    fun should_keep_edits_and_retry_when_refreshing_fails_for_now() = runBlocking {
        val offline = object : NotionOAuthRelay {
            override suspend fun exchange(code: String) = throw NotionException(NotionFailure.Unavailable)
            override suspend fun refresh(refreshToken: String): NotionOAuthTokens = throw NotionException(NotionFailure.Unavailable)
        }
        val leaf = connected(relay = offline)
        leaf.repo.addScribble("还没传上去", NotionColor.Default)
        old.validToken = "nobody's"
        assertEquals(RunResult.RetryLater, leaf.engine.run())
        assertTrue(leaf.engine.status.value is SyncStatus.Waiting)
        assertEquals(1, ops().size)
    }

    @Test
    fun should_go_on_with_the_new_sign_in_when_an_old_refresh_fails_after_it() = runBlocking {
        val store = MemoryConnectionStore(connection, dead)
        val slow = object : NotionOAuthRelay {
            override suspend fun exchange(code: String) = throw NotionException(NotionFailure.Unavailable)
            override suspend fun refresh(refreshToken: String): NotionOAuthTokens {
                store.save(connection, good)
                throw NotionException(NotionFailure.Unauthorized, 400)
            }
        }
        val leaf = Leaf(store, slow)
        leaf.repo.addScribble("还没传上去", NotionColor.Default)
        old.validToken = good.accessToken
        assertEquals(RunResult.Done, leaf.engine.run())
        assertEquals(listOf("还没传上去"), old.texts("wall"))
        assertEquals(good, store.credential())
    }

    @Test
    fun should_go_on_with_the_refreshed_token_when_the_vault_cannot_store_it() = runBlocking {
        val store = MemoryConnectionStore(connection, dead)
        var full = true
        val broken = object : ConnectionStore by store {
            override fun replaceCredential(stale: NotionCredential, fresh: NotionCredential): Boolean {
                if (full) throw IOException("disk full")
                return store.replaceCredential(stale, fresh)
            }
        }
        var refreshes = 0
        val relay = object : NotionOAuthRelay {
            override suspend fun exchange(code: String) = throw NotionException(NotionFailure.Unavailable)
            // A refresh token is good for one refresh.
            override suspend fun refresh(refreshToken: String): NotionOAuthTokens =
                if (refreshes++ == 0) NotionOAuthTokens(good.accessToken, good.refreshToken) else throw NotionException(NotionFailure.Unauthorized, 400)
        }
        val leaf = Leaf(broken, relay)
        old.validToken = good.accessToken
        leaf.repo.addScribble("一", NotionColor.Default)
        assertEquals(RunResult.Done, leaf.engine.run())
        full = false
        leaf.repo.addScribble("二", NotionColor.Default)
        assertEquals(RunResult.Done, leaf.engine.run())
        assertEquals(listOf("一", "二"), old.texts("wall"))
        assertEquals(good, store.credential())
    }

    // ---- an edit at the worst moment ----------------------------------------------------------

    /** Leaf's sync over a DAO that lets the person edit just before [moment] is written. */
    private suspend fun syncWithAnEditBefore(moment: String, edit: suspend () -> Unit, scope: CoroutineScope) {
        var late: Job? = null
        val dao = object : LeafDao by db.dao() {
            private suspend fun editNow(at: String) {
                if (at != moment || late != null) return
                late = scope.launch(Dispatchers.Default) { edit() }
                delay(300)
            }
            override suspend fun done(seq: Long) { editNow("done"); db.dao().done(seq) }
            override suspend fun upsertScribbles(items: List<ScribbleEntity>) { editNow("mirror"); db.dao().upsertScribbles(items) }
        }
        val store = MemoryConnectionStore(connection, good)
        SyncEngine(dao, notion, store).run()
        late!!.join()
        SyncEngine(db.dao(), notion, store).run()
    }

    @Test
    fun should_send_an_edit_made_just_as_its_op_is_being_finished() = runBlocking {
        val leaf = connected()
        val s = leaf.repo.addScribble("一", NotionColor.Default)!!
        syncWithAnEditBefore("done", { leaf.repo.recolor(setOf(s.id), NotionColor.Red) }, this)
        assertEquals("red", db.dao().scribble(s.id)?.color)
        assertEquals("red_background", old.children.getValue("wall").single().json.getJSONObject("paragraph").getString("color"))
    }

    @Test
    fun should_keep_an_edit_made_just_as_the_wall_is_mirrored() = runBlocking {
        old.children["wall"] = mutableListOf(old.paragraph("b1", "一"))
        val leaf = connected()
        leaf.engine.run()
        val id = db.dao().allScribbles().single().id
        syncWithAnEditBefore("mirror", { leaf.repo.recolor(setOf(id), NotionColor.Red) }, this)
        assertEquals("red", db.dao().scribble(id)?.color)
        assertEquals("red_background", old.children.getValue("wall").single().json.getJSONObject("paragraph").getString("color"))
    }

    @Test
    fun should_keep_the_words_when_the_picked_photo_cannot_be_copied() = runBlocking {
        val repo = RoomLeafRepository(db.dao(), isConnected = { true }, requestSync = {}, importPhoto = { throw SecurityException("grant gone") })
        repo.addScribble("照片的说明", NotionColor.Default, Picture.Local("content://media/1"))
        assertEquals(setOf("照片的说明"), words())
        assertEquals(1, ops().size)
    }

    @Test
    fun should_not_ask_about_an_essay_nobody_wrote_in_when_disconnecting() = runBlocking {
        val leaf = connected()
        leaf.repo.newEssay()
        leaf.engine.run()
        assertEquals(0, leaf.setup.disconnect())
        assertNull(leaf.store.connection.value)
        assertTrue(db.dao().allEssays().isEmpty())
    }
}
