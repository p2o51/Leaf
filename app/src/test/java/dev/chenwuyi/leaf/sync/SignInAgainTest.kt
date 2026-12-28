package dev.chenwuyi.leaf.sync

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.local.LeafDatabase
import dev.chenwuyi.leaf.data.local.RoomLeafRepository
import dev.chenwuyi.leaf.data.notion.LeafNotion
import dev.chenwuyi.leaf.data.notion.NotionClient
import dev.chenwuyi.leaf.data.notion.NotionCredential
import dev.chenwuyi.leaf.data.notion.NotionException
import dev.chenwuyi.leaf.data.notion.NotionFailure
import dev.chenwuyi.leaf.data.notion.NotionOAuthRelay
import dev.chenwuyi.leaf.data.notion.NotionOAuthSession
import dev.chenwuyi.leaf.data.notion.NotionOAuthTokens
import dev.chenwuyi.leaf.data.settings.Connection
import dev.chenwuyi.leaf.data.settings.MemoryConnectionStore
import dev.chenwuyi.leaf.data.sync.NotionAuth
import dev.chenwuyi.leaf.data.sync.NotionSetup
import dev.chenwuyi.leaf.data.sync.SyncEngine
import dev.chenwuyi.leaf.data.sync.SyncStatus
import dev.chenwuyi.leaf.data.sync.Unsent
import dev.chenwuyi.leaf.ui.settings.ConnectStep
import dev.chenwuyi.leaf.ui.settings.SettingsViewModel
import dev.chenwuyi.leaf.ui.settings.UnsentQuestion
import dev.chenwuyi.leaf.ui.settings.syncLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

/** Signing in again and leaving, the way settings drives them: from a dead credential, through the browser's callback. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SignInAgainTest {
    private val old = FakeNotion().apply { rows += row("wall", "涂鸦墙", "涂鸦墙"); validToken = "access-new" }
    private val other = FakeNotion("ds2", "新库").apply { rows += row("wall2", "涂鸦墙", "涂鸦墙") }
    private val server = MockWebServer().apply { dispatcher = old }
    private val store = MemoryConnectionStore(Connection("WS", "ds", "随笔库", "Name", "wall"), NotionCredential.OAuth("access-dead", "refresh-dead"))
    private val session = NotionOAuthSession()
    private lateinit var db: LeafDatabase
    private lateinit var engine: SyncEngine
    private lateinit var repo: RoomLeafRepository
    private lateinit var vm: SettingsViewModel
    private var retries = 0

    private val relay = object : NotionOAuthRelay {
        override suspend fun exchange(code: String) = NotionOAuthTokens("access-new", "refresh-new")
        override suspend fun refresh(refreshToken: String): NotionOAuthTokens = throw NotionException(NotionFailure.Unauthorized, 400)
    }

    @Before
    fun setUp() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LeafDatabase::class.java).allowMainThreadQueries().build()
        val notion = LeafNotion(NotionClient(baseUrl = "http://127.0.0.1:${server.port}/v1/".toHttpUrl(), requestIntervalMillis = 0))
        engine = SyncEngine(db.dao(), notion, store, auth = NotionAuth(store, relay))
        repo = RoomLeafRepository(db.dao(), isConnected = { store.connection.value != null }, requestSync = {})
        vm = SettingsViewModel(NotionSetup(notion, store, db.dao(), engine, relay), store.connection, engine.status, syncNow = { retries++ }, afterDisconnect = { repo.seedSamplesIfEmpty() }, oauth = session)
        repo.addScribble("登录坏了以后写的", NotionColor.Default)
        engine.run()
        assertEquals(true, (engine.status.value as SyncStatus.NeedsAttention).signIn)
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun comeBackFromTheBrowser() = session.deliver("leaf://notion-oauth?code=c&state=${vm.signInUrl().substringAfter("state=")}")
    private suspend fun until(check: suspend () -> Boolean) = withTimeout(10_000) { while (!check()) delay(20) }

    @Test
    fun should_go_straight_back_to_the_same_database_and_send_what_waits() = runBlocking {
        comeBackFromTheBrowser()
        until { old.texts("wall") == listOf("登录坏了以后写的") && vm.step.value == ConnectStep.Token() }
        assertNull(vm.question.value)
        assertEquals(SyncStatus.Idle, engine.status.value)
    }

    @Test
    fun should_ask_and_stay_put_when_the_browser_comes_back_with_another_database() = runBlocking {
        server.dispatcher = other
        comeBackFromTheBrowser()
        until { vm.question.value != null }
        val question = vm.question.value as UnsentQuestion.Move
        assertEquals(1 to "随笔库", question.count to question.from)

        vm.keepAsIs()
        assertEquals("ds", store.connection.value?.dataSourceId)
        assertEquals(1, db.dao().pendingOps().size)

        vm.move(question.to, Unsent.Carry)
        until { other.texts("wall2") == listOf("登录坏了以后写的") }
    }

    @Test
    fun should_disconnect_only_after_the_person_agrees_when_edits_are_waiting() = runBlocking {
        vm.disconnect()
        until { vm.question.value != null }
        assertEquals(UnsentQuestion.Disconnect(1), vm.question.value)
        vm.keepAsIs()
        assertNotNull(store.connection.value)
        assertEquals(1, db.dao().pendingOps().size)

        vm.disconnect(confirmed = 1)
        until { store.connection.value == null && db.dao().allScribbles().any { it.sample } }
        assertTrue(db.dao().pendingOps().isEmpty())
    }

    @Test
    fun should_say_try_again_and_keep_everything_when_leaf_died_while_the_browser_was_open() = runBlocking {
        val url = vm.signInUrl()
        // A new process knows nothing of the sign-in it started.
        val restarted = NotionOAuthSession()
        val again = SettingsViewModel(NotionSetup(LeafNotion(), store, db.dao(), engine, relay), store.connection, engine.status, {}, {}, oauth = restarted)
        restarted.deliver("leaf://notion-oauth?code=c&state=${url.substringAfter("state=")}")
        until { (again.step.value as? ConnectStep.Token)?.error != null }
        assertEquals("登录已过期，请再试一次", (again.step.value as ConnectStep.Token).error)
        assertEquals(1, db.dao().pendingOps().size)
        assertNotNull(store.connection.value)
    }

    @Test
    fun should_leave_a_retry_behind_when_notion_goes_away_right_after_signing_in() = runBlocking {
        old.retryAfter = 0
        old.refuse = { method, path -> if (method == "PATCH" && path == "blocks/wall/children") 503 else null }
        comeBackFromTheBrowser()
        until { retries == 1 }
        assertEquals("access-new", store.token())
        assertEquals(1, db.dao().pendingOps().size)
    }

    @Test
    fun should_not_claim_to_be_synced_while_something_waits() {
        val connection = store.connection.value
        assertEquals("等待同步", syncLine(connection, SyncStatus.Idle, unsent = 1))
        assertEquals("已同步到 Notion", syncLine(connection, SyncStatus.Idle, unsent = 0))
    }
}
