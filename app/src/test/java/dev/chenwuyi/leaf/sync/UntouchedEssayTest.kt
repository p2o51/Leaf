package dev.chenwuyi.leaf.sync

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.SampleArt
import dev.chenwuyi.leaf.data.local.EssayBlockEntity
import dev.chenwuyi.leaf.data.local.LeafDao
import dev.chenwuyi.leaf.data.local.LeafDatabase
import dev.chenwuyi.leaf.data.local.RoomLeafRepository
import dev.chenwuyi.leaf.data.notion.LeafNotion
import dev.chenwuyi.leaf.data.notion.NotionClient
import dev.chenwuyi.leaf.data.notion.NotionCredential
import dev.chenwuyi.leaf.data.settings.Connection
import dev.chenwuyi.leaf.data.settings.MemoryConnectionStore
import dev.chenwuyi.leaf.data.sync.RunResult
import dev.chenwuyi.leaf.data.sync.SyncEngine
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An essay made with + and left as it was goes away on leaving; anything else stays, and Notion is never surprised. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UntouchedEssayTest {
    private val notion = FakeNotion().apply { rows += row("wall", "涂鸦墙", "涂鸦墙") }
    private val server = MockWebServer().apply { dispatcher = notion }
    private var connected = true
    private var now = Instant.parse("2026-12-28T09:00:00Z")
    private lateinit var db: LeafDatabase
    private val client by lazy { LeafNotion(NotionClient(baseUrl = "http://127.0.0.1:${server.port}/v1/".toHttpUrl(), requestIntervalMillis = 0)) }
    private val store = MemoryConnectionStore(Connection("WS", "ds", "随笔库", "Name", "wall"), NotionCredential.OAuth("access", "refresh"))
    private lateinit var engine: SyncEngine
    private lateinit var repo: RoomLeafRepository

    @Before
    fun setUp() {
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LeafDatabase::class.java).allowMainThreadQueries().build()
        engine = SyncEngine(db.dao(), client, store, readPhoto = { byteArrayOf(1) })
        // Every look at the clock is a second later, so a change always shows in the essay's time.
        repo = RoomLeafRepository(db.dao(), isConnected = { connected }, requestSync = {}, beingCreated = engine::beingCreated, clock = { now = now.plusSeconds(1); now })
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    private suspend fun left(): List<Essay> = repo.essays.first()

    private suspend fun leave(essay: Essay) = repo.discardIfUntouched(essay.id)

    @Test
    fun should_remove_an_untouched_essay_when_leaf_is_not_connected() = runBlocking {
        connected = false
        leave(repo.newEssay())
        assertEquals(emptyList<Essay>(), left())
    }

    @Test
    fun should_never_tell_notion_when_the_create_was_only_queued() = runBlocking {
        val essay = repo.newEssay()
        val other = repo.newEssay()
        assertEquals(4, db.dao().pendingOps().size)
        leave(essay)
        assertEquals(listOf(other.id), left().map { it.id })
        assertEquals("only the other essay still waits", setOf(other.id, other.blocks.single().id), db.dao().pendingOps().map { it.targetId }.toSet())
        repo.updateEssay(other.copy(title = "题"))
        engine.run(pull = false)
        assertEquals(1, notion.log.count { it.startsWith("POST pages") })
    }

    @Test
    fun should_keep_an_empty_essay_when_it_is_in_notion() = runBlocking {
        val essay = repo.newEssay()
        // As an older Leaf left it, which made the page before anything was written.
        db.dao().linkEssay(essay.id, "page-old")
        engine.run(pull = false)
        leave(essay)
        assertEquals(listOf(essay.id), left().map { it.id })
    }

    @Test
    fun should_keep_the_essay_when_it_is_left_while_notion_is_creating_it() = runBlocking {
        val essay = repo.newEssay()
        repo.updateEssay(essay.copy(title = "题"))
        notion.refuse = { method, path -> if (method == "POST" && path == "pages") runBlocking { leave(essay) }; null }
        engine.run(pull = false)
        assertEquals(listOf(essay.id), left().map { it.id })
        assertTrue("its page is linked, not trashed", db.dao().essay(essay.id)?.pageId != null && notion.log.none { "in_trash" in it })
    }

    @Test
    fun should_keep_the_essay_when_nobody_knows_whether_its_page_was_made() = runBlocking {
        val essay = repo.newEssay()
        repo.updateEssay(essay.copy(title = "题"))
        notion.refuse = { method, path -> if (method == "POST" && path == "pages") 503 else null }
        engine.run(pull = false)
        leave(essay)
        assertEquals(listOf(essay.id), left().map { it.id })
    }

    @Test
    fun should_keep_the_essay_when_anything_was_ever_put_in_it() = runBlocking {
        connected = false
        fun Essay.text(text: String, type: String = "paragraph") = copy(blocks = listOf(EssayBlock.Paragraph(blocks.single().id, text, type)))
        val changes = mapOf<String, suspend (Essay) -> Unit>(
            "title" to { repo.updateEssay(it.copy(title = "题")) },
            "text" to { repo.updateEssay(it.text("字")) },
            "text typed and taken out again" to { repo.updateEssay(it.text("字")); repo.updateEssay(it.text("")) },
            "title typed and taken out again" to { repo.updateEssay(it.copy(title = "题")); repo.updateEssay(it.copy(title = "")) },
            "colour" to { repo.updateEssay(it.copy(color = NotionColor.Blue)) },
            "pin" to { repo.updateEssay(it.copy(pinned = true)) },
            "photo" to { repo.updateEssay(it.copy(blocks = it.blocks + EssayBlock.Photo("photo", Picture.Local("file:///a.jpg")))) },
            "block style" to { repo.updateEssay(it.text("", "heading_2")) },
            "cover" to { repo.setCover(it.id, Picture.Local("file:///a.jpg")) },
            "sample cover" to { repo.setCover(it.id, Picture.Sample(SampleArt.Moss)) },
            "tag" to { e -> db.dao().upsertEssays(listOf(db.dao().essay(e.id)!!.copy(tags = "阅读"))) },
        )
        for ((what, change) in changes) {
            val essay = repo.newEssay()
            change(essay)
            leave(essay)
            assertTrue("$what keeps it", left().any { it.id == essay.id })
        }
    }

    @Test
    fun should_leave_the_samples_alone() = runBlocking {
        connected = false
        repo.seedSamplesIfEmpty()
        val samples = left()
        samples.forEach { leave(it) }
        assertEquals(samples.size, left().size)
    }

    // ---- no page before there is something to put on it -----------------------------------------

    private fun pagesMade() = notion.log.count { it.startsWith("POST pages") }
    private fun trashed() = notion.log.filter { "in_trash" in it }
    private suspend fun page(essay: Essay) = db.dao().essay(essay.id)!!.pageId!!
    private fun Essay.typed(text: String) = copy(blocks = listOf(EssayBlock.Paragraph(blocks.first().id, text)) + blocks.drop(1))

    /** A Leaf started again over the same database, as after it was killed. */
    private fun restarted() = SyncEngine(db.dao(), client, store).let { e ->
        e to RoomLeafRepository(db.dao(), isConnected = { connected }, requestSync = {}, beingCreated = e::beingCreated, clock = { now = now.plusSeconds(1); now })
    }

    @Test
    fun should_leave_nothing_behind_when_a_sync_ran_before_the_empty_essay_was_left() = runBlocking {
        val essay = repo.newEssay()
        repeat(2) { assertEquals(RunResult.Done, engine.run()) }
        assertEquals("still open, so still here", listOf(essay.id), left().map { it.id })
        leave(essay)
        engine.run()
        assertEquals(emptyList<Essay>(), left())
        assertTrue(db.dao().pendingOps().isEmpty())
        assertEquals(0, pagesMade())
        assertEquals("only the wall", 1, notion.rows.size)
    }

    @Test
    fun should_make_one_page_when_writing_starts_after_a_sync_found_the_essay_empty() = runBlocking {
        val essay = repo.newEssay()
        engine.run()
        repo.updateEssay(essay.typed("第一句"))
        repeat(2) { engine.run() }
        assertEquals(1, pagesMade())
        assertEquals(listOf("第一句"), notion.texts(page(essay)))
        assertEquals(listOf("第一句"), left().single().blocks.map { (it as EssayBlock.Paragraph).text })
    }

    /** The first word lands right after the sync looked at the empty essay, at every one of those looks. */
    @Test
    fun should_not_miss_the_first_word_when_it_is_typed_as_the_sync_looks_at_the_essay() = runBlocking {
        for (look in 1..2) for (inTitle in listOf(false, true)) {
            val essay = repo.newEssay()
            var looks = 0
            val dao = object : LeafDao by db.dao() {
                override suspend fun blocksOf(essayId: String): List<EssayBlockEntity> = db.dao().blocksOf(essayId).also {
                    if (essayId == essay.id && ++looks == look) repo.updateEssay(if (inTitle) essay.copy(title = "第一句") else essay.typed("第一句"))
                }
            }
            val before = pagesMade()
            SyncEngine(dao, client, store).run(pull = false)
            assertTrue("typed at look $look", looks >= look)
            engine.run(pull = false)
            assertEquals("look $look, title $inTitle", 1, pagesMade() - before)
            assertTrue(db.dao().pendingOps().isEmpty())
            if (inTitle) assertTrue(notion.log.any { "PATCH pages/${page(essay)}" in it && "第一句" in it }) else assertEquals(listOf("第一句"), notion.texts(page(essay)))
        }
    }

    @Test
    fun should_send_what_is_typed_while_the_page_is_being_created() = runBlocking {
        val essay = repo.newEssay()
        repo.updateEssay(essay.copy(title = "题"))
        var typing = true
        notion.refuse = { method, path ->
            if (method == "POST" && path == "pages" && typing) { typing = false; runBlocking { repo.updateEssay(essay.typed("正写着").copy(title = "题目")) } }
            null
        }
        engine.run(pull = false)
        engine.run(pull = false)
        assertEquals(1, pagesMade())
        assertEquals(listOf("正写着"), notion.texts(page(essay)))
        assertTrue(notion.log.any { "PATCH pages/${page(essay)}" in it && "题目" in it })
        assertEquals("题目", db.dao().essay(essay.id)?.title)
    }

    @Test
    fun should_make_the_page_once_when_leaf_was_killed_after_the_words_were_stored() = runBlocking {
        val essay = repo.newEssay()
        repo.updateEssay(essay.typed("存下就被杀了"))
        val (again, repoAgain) = restarted()
        repoAgain.discardLeftovers()
        repeat(2) { again.run() }
        assertEquals(1, pagesMade())
        assertEquals(listOf("存下就被杀了"), notion.texts(page(essay)))
    }

    @Test
    fun should_make_the_page_once_when_the_words_were_written_offline() = runBlocking {
        notion.refuse = { _, _ -> 503 }
        val essay = repo.newEssay()
        assertEquals(RunResult.RetryLater, engine.run())
        repo.updateEssay(essay.typed("离线写的"))
        assertEquals(RunResult.RetryLater, engine.run())
        leave(essay)
        notion.refuse = { _, _ -> null }
        notion.log.clear()
        repeat(2) { engine.run() }
        assertEquals(1, pagesMade())
        assertEquals(listOf("离线写的"), notion.texts(page(essay)))
    }

    @Test
    fun should_make_the_page_when_there_is_only_a_title_or_only_an_image() = runBlocking {
        val titled = repo.newEssay()
        repo.updateEssay(titled.copy(title = "只有题目"))
        val pictured = repo.newEssay()
        repo.updateEssay(pictured.copy(blocks = pictured.blocks + EssayBlock.Photo("photo", Picture.Local("file:///a.jpg"))))
        listOf(titled, pictured).forEach { leave(it) }
        engine.run()
        assertEquals(2, pagesMade())
        assertTrue(notion.log.any { it.startsWith("POST pages") && "只有题目" in it })
        assertEquals(listOf("paragraph", "image"), notion.children.getValue(page(pictured)).map { it.json.getString("type") })
        assertEquals(setOf(titled.id, pictured.id), left().map { it.id }.toSet())
    }

    @Test
    fun should_keep_the_essay_and_its_page_when_its_words_are_taken_out_again() = runBlocking {
        val early = repo.newEssay()
        repo.updateEssay(early.typed("写了"))
        repo.updateEssay(early.typed(""))
        val late = repo.newEssay()
        repo.updateEssay(late.typed("写了"))
        engine.run()
        repo.updateEssay(late.typed(""))
        listOf(early, late).forEach { leave(it) }
        engine.run()
        assertEquals(setOf(early.id, late.id), left().map { it.id }.toSet())
        assertEquals(2, pagesMade())
        assertEquals("the page follows", listOf(""), notion.texts(page(late)))
        assertEquals(emptyList<String>(), trashed())
    }

    @Test
    fun should_never_trash_a_page_when_empty_essays_come_and_go() = runBlocking {
        notion.rows += notion.row("p1", "", "随笔")
        notion.children["p1"] = mutableListOf(notion.paragraph("b1", "在 Notion 写的"))
        notion.rows += notion.row("p2", "", "随笔")
        engine.run()
        left().forEach { leave(it) }
        repo.newEssay().let { engine.run(); leave(it) }
        restarted().second.discardLeftovers()
        engine.run()
        assertEquals(setOf("p1", "p2"), db.dao().allEssays().map { it.pageId }.toSet())
        assertEquals(emptyList<String>(), trashed())
        assertTrue(notion.log.none { it.startsWith("DELETE") })
    }

    @Test
    fun should_clear_away_only_empty_essays_of_an_earlier_start() = runBlocking {
        repo.newEssay()
        val written = repo.newEssay()
        repo.updateEssay(written.typed("字"))
        val (_, again) = restarted()
        val open = again.newEssay()
        again.discardLeftovers()
        assertEquals(setOf(written.id, open.id), left().map { it.id }.toSet())
        assertTrue(db.dao().pendingOps().all { op -> op.targetId in (written.blocks + open.blocks).map { it.id } + written.id + open.id })
    }

    /** One write per key: only the newest copy is worth writing once they queue up. */
    @Test
    fun should_not_write_a_copy_of_the_essay_when_a_newer_one_replaced_it() = runBlocking {
        val essay = repo.newEssay()
        repo.updateEssay(essay.copy(title = "旧")) { false }
        assertEquals("", left().single().title)
        repo.updateEssay(essay.copy(title = "新")) { true }
        assertEquals("新", left().single().title)
    }
}
