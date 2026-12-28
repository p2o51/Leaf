package dev.chenwuyi.leaf.sync

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.SampleArt
import dev.chenwuyi.leaf.data.local.LeafDatabase
import dev.chenwuyi.leaf.data.local.RoomLeafRepository
import dev.chenwuyi.leaf.data.notion.LeafNotion
import dev.chenwuyi.leaf.data.notion.NotionClient
import dev.chenwuyi.leaf.data.notion.NotionCredential
import dev.chenwuyi.leaf.data.settings.Connection
import dev.chenwuyi.leaf.data.settings.MemoryConnectionStore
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
    private lateinit var engine: SyncEngine
    private lateinit var repo: RoomLeafRepository

    @Before
    fun setUp() {
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LeafDatabase::class.java).allowMainThreadQueries().build()
        val client = LeafNotion(NotionClient(baseUrl = "http://127.0.0.1:${server.port}/v1/".toHttpUrl(), requestIntervalMillis = 0))
        val store = MemoryConnectionStore(Connection("WS", "ds", "随笔库", "Name", "wall"), NotionCredential.OAuth("access", "refresh"))
        engine = SyncEngine(db.dao(), client, store)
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
        engine.run(pull = false)
        assertEquals(1, notion.log.count { it.startsWith("POST pages") })
    }

    @Test
    fun should_keep_an_empty_essay_when_it_is_in_notion() = runBlocking {
        val essay = repo.newEssay()
        engine.run(pull = false)
        leave(essay)
        assertEquals(listOf(essay.id), left().map { it.id })
    }

    @Test
    fun should_keep_the_essay_when_it_is_left_while_notion_is_creating_it() = runBlocking {
        val essay = repo.newEssay()
        notion.refuse = { method, path -> if (method == "POST" && path == "pages") runBlocking { leave(essay) }; null }
        engine.run(pull = false)
        assertEquals(listOf(essay.id), left().map { it.id })
        assertTrue("its page is linked, not trashed", db.dao().essay(essay.id)?.pageId != null && notion.log.none { "in_trash" in it })
    }

    @Test
    fun should_keep_the_essay_when_nobody_knows_whether_its_page_was_made() = runBlocking {
        val essay = repo.newEssay()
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
