package dev.chenwuyi.leaf.sync

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.local.EssayBlockEntity
import dev.chenwuyi.leaf.data.local.EssayEntity
import dev.chenwuyi.leaf.data.local.LeafDatabase
import dev.chenwuyi.leaf.data.local.RoomLeafRepository
import dev.chenwuyi.leaf.data.sync.SyncStatus
import dev.chenwuyi.leaf.ui.essay.EditorSync
import dev.chenwuyi.leaf.ui.essay.Syncing
import dev.chenwuyi.leaf.ui.essay.deskSyncWord
import dev.chenwuyi.leaf.ui.essay.rememberSyncFlash
import dev.chenwuyi.leaf.ui.essay.syncMark
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An essay whose words are still waiting to go out never says it is synced. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class EssayUnsentTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var db: LeafDatabase
    private lateinit var repo: RoomLeafRepository

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LeafDatabase::class.java).allowMainThreadQueries().build()
        repo = RoomLeafRepository(db.dao(), isConnected = { true }, requestSync = {})
        // Two essays Notion has whole.
        db.dao().upsertEssays(listOf("a", "b").map { EssayEntity(it, "page-$it", "题", "default", false, 0, bodyLoaded = true) })
        db.dao().upsertBlocks(
            listOf("a", "b").flatMap { e -> listOf(0, 1).map { EssayBlockEntity("$e$it", e, it, "notion-$e$it", "paragraph", "字", "default") } },
        )
    }

    @After
    fun tearDown() = db.close()

    private suspend fun unsent(id: String) = repo.unsent(id).first()
    private suspend fun essay(id: String) = repo.essays.first().first { it.id == id }
    /** Lets the change reach the composition by hand: the three seconds a flash lasts must not run out. */
    private fun settle() = repeat(3) {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
    }

    private suspend fun sendAll() = db.dao().pendingOps().forEach { db.dao().done(it.seq) }

    @Test
    fun should_count_only_the_edited_essay_as_unsent_when_a_block_or_the_title_changes() = runBlocking {
        assertFalse(unsent("a"))

        val a = essay("a")
        repo.updateEssay(a.copy(blocks = a.blocks.map { if (it.id == "a0") EssayBlock.Paragraph("a0", "改了") else it }))
        assertTrue(unsent("a"))
        assertFalse(unsent("b"))

        sendAll()
        assertFalse(unsent("a"))
        repo.updateEssay(essay("b").copy(title = "新题"))
        assertTrue(unsent("b"))
        assertFalse(unsent("a"))
    }

    @Test
    fun should_count_as_unsent_when_a_block_was_moved_or_deleted() = runBlocking {
        repo.moveBlock("a", "a0", 1)
        assertTrue(unsent("a"))
        sendAll()

        repo.removeBlocks("a", setOf("a1"))
        assertTrue(unsent("a"))
        sendAll()
        assertFalse(unsent("a"))
    }

    @Test
    fun should_say_waiting_when_the_essay_has_unsent_changes_and_no_run_is_on() {
        val offline = EditorSync(connected = true, unsent = true)
        assertEquals("等待同步", syncMark(offline, null).second)
        assertEquals("等待同步", syncMark(offline.copy(status = SyncStatus.Waiting("稍后")), null).second)
        assertEquals("等待同步", deskSyncWord(offline, null))
        assertEquals("同步中", syncMark(offline.copy(status = SyncStatus.Running), null).second)
        assertEquals("同步中", syncMark(offline, Syncing).second)
        assertEquals("需要处理", syncMark(offline.copy(status = SyncStatus.NeedsAttention("请重新登录")), null).second)
    }

    @Test
    fun should_say_synced_only_when_nothing_of_the_essay_waits() {
        val sent = EditorSync(connected = true)
        assertEquals("已同步到 Notion", syncMark(sent, null).second)
        assertEquals("", deskSyncWord(sent, null))
        assertEquals("示例数据", syncMark(EditorSync(connected = false, unsent = true), null).second)
        assertEquals("只存在本机", deskSyncWord(EditorSync(connected = false, unsent = true), null))
    }

    @Test
    fun should_not_flash_synced_when_a_run_ends_with_the_essay_still_waiting() {
        var sync by mutableStateOf(EditorSync(connected = true, status = SyncStatus.Running, unsent = true))
        compose.mainClock.autoAdvance = false
        compose.setContent { Text(rememberSyncFlash(sync, lastEdit = 1L) ?: "-") }
        settle()
        compose.onNodeWithText(Syncing).assertExists()

        compose.runOnUiThread { sync = sync.copy(status = SyncStatus.Idle) }
        settle()
        compose.onNodeWithText("等待同步").assertExists()

        compose.runOnUiThread { sync = sync.copy(unsent = false) }
        settle()
        compose.onNodeWithText("已同步到 Notion").assertExists()
        assertEquals(0, compose.onAllNodesWithText("等待同步").fetchSemanticsNodes().size)
    }
}
