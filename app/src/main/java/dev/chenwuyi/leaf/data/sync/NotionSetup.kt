package dev.chenwuyi.leaf.data.sync

import dev.chenwuyi.leaf.data.local.LeafDao
import dev.chenwuyi.leaf.data.notion.DataSourceInfo
import dev.chenwuyi.leaf.data.notion.LeafNotion
import dev.chenwuyi.leaf.data.notion.LeafSchema
import dev.chenwuyi.leaf.data.notion.NotionCredential
import dev.chenwuyi.leaf.data.notion.NotionException
import dev.chenwuyi.leaf.data.notion.NotionFailure
import dev.chenwuyi.leaf.data.notion.NotionOAuthRelay
import dev.chenwuyi.leaf.data.settings.Connection
import dev.chenwuyi.leaf.data.settings.ConnectionStore
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Where a connect is. While it is [Preparing], the sample data is still in Room but must not be shown;
 * while [Pulling], home fills in from Notion as rows arrive.
 */
enum class ConnectPhase { Idle, Preparing, Pulling }

/** What happens to changes that never reached the old database when Leaf moves to another one. */
sealed interface Unsent {
    /** They are created in the new database. */
    data object Carry : Unsent
    /** They are dropped, as long as there are no more of them than the person was told. */
    data class Discard(val count: Int) : Unsent
}

/** The vault would not keep the new credential; nothing else has changed. */
class CredentialNotSaved(cause: Exception) : IOException(cause)

/** Connecting and disconnecting a Notion database (plan: 首次启动选一个数据库，缺什么字段就补什么). */
class NotionSetup(
    private val notion: LeafNotion,
    private val store: ConnectionStore,
    private val dao: LeafDao,
    private val engine: SyncEngine,
    private val oauth: NotionOAuthRelay? = null,
) {
    private val phaseState = MutableStateFlow(ConnectPhase.Idle)
    val phase: StateFlow<ConnectPhase> = phaseState.asStateFlow()

    /** 用 Notion 登录 is offered only when there is a relay to exchange the code. */
    val signInAvailable: Boolean get() = oauth != null

    /** After 用 Notion 登录: trades the callback's code for a token pair, through the relay. */
    suspend fun exchange(code: String): NotionCredential.OAuth {
        val relay = oauth ?: throw NotionException(NotionFailure.Unauthorized)
        val tokens = relay.exchange(code)
        return NotionCredential.OAuth(tokens.accessToken, tokens.refreshToken)
    }

    /** Step 1: check the token (pasted, or from signing in) and list the databases shared with it. */
    suspend fun discover(token: String): Pair<String, List<DataSourceInfo>> {
        val clean = token.trim()
        val workspace = notion.workspaceName(clean)
        return workspace to notion.dataSources(clean)
    }

    /** How many scribbles and essays have changes Notion does not have. */
    val unsent: Flow<Int> = dao.pendingCount()

    /**
     * Step 2: add any missing fields, find the 涂鸦墙 row (or create it), save the connection and sync.
     *
     * Signing in again to the database Leaf already uses only swaps the credential: everything local stays
     * and the outbox goes out. Connecting for the first time drops the samples and sends what the person
     * wrote before. Moving to another database drops the old one's copy; changes that never reached it
     * need the person's word first ([unsent]). Returns 0 once connected, or how many changes that is about,
     * with nothing changed.
     */
    suspend fun connect(credential: NotionCredential, workspace: String, picked: DataSourceInfo, unsent: Unsent? = null): Int {
        val old = store.connection.value
        val again = old?.dataSourceId == picked.id
        if (old != null && !again && unsent == null) dao.unsentCount().let { if (it > 0) return it }
        // Signing in again leaves home as it is; the other two replace what it shows.
        if (!again) phaseState.value = ConnectPhase.Preparing
        try {
            val clean = credential.accessToken.trim()
            val source = notion.ensureSchema(clean, notion.dataSource(clean, picked.id))
            val titleProperty = source.titleProperty ?: throw NotionException(NotionFailure.InvalidResponse)
            val rows = notion.rows(clean, source)
            // The wall already in use wins: against another one, every synced scribble would look deleted.
            val wall = (rows.firstOrNull { again && it.pageId == old.wallPageId } ?: rows.filter { it.isWall }.minByOrNull { it.editedAt })?.pageId
                ?: notion.createPage(clean, source, LeafSchema.WallTitle, LeafSchema.TypeWall)
            val connection = Connection(workspace, source.id, source.name, titleProperty, wall)
            if (again) {
                keep(connection, credential)
            } else {
                val undecided = engine.alone { move(connection, credential, unsent) }
                if (undecided > 0) return undecided
                phaseState.value = ConnectPhase.Pulling
            }
            engine.run()
            return 0
        } finally {
            phaseState.value = ConnectPhase.Idle
        }
    }

    /**
     * Swaps the database underneath. The order matters if Leaf dies in between: the credential first (the
     * one step that can fail), then the rows, and the new database's name last, so the old database's rows
     * and outbox are never paired with the new one.
     */
    private suspend fun move(connection: Connection, credential: NotionCredential, unsent: Unsent?): Int {
        val leaving = store.connection.value != null
        val confirmed = (unsent as? Unsent.Discard)?.count ?: 0
        if (leaving && unsent != Unsent.Carry) dao.unsentCount().let { if (it > confirmed) return it }
        val before = withContext(Dispatchers.IO) { store.credential() }
        withContext(Dispatchers.IO) { saving { store.saveCredential(credential) } }
        when {
            !leaving -> dao.clearSamples()
            unsent == Unsent.Carry -> dao.keepOnlyUnsent()
            else -> dao.leave(confirmed).let { left ->
                // Something was written this very moment: back to how it was, and ask again.
                if (left > 0) return left.also { before?.let { withContext(Dispatchers.IO) { saving { store.saveCredential(it) } } } }
            }
        }
        keep(connection, credential)
        return 0
    }

    private suspend fun keep(connection: Connection, credential: NotionCredential) =
        withContext(NonCancellable + Dispatchers.IO) { saving { store.save(connection, credential) } }

    private fun saving(write: () -> Unit) = try { write() } catch (failure: Exception) { throw CredentialNotSaved(failure) }

    /**
     * Forgets the credential and every local copy, unless more than [confirmed] unsent changes would go with
     * them: then it returns how many there are and does nothing. Returns 0 once disconnected.
     */
    suspend fun disconnect(confirmed: Int = 0): Int {
        dao.unsentCount().let { if (it > confirmed) return it }
        return engine.alone {
            // Rows first: dying in between leaves a connected, empty Leaf that simply pulls again.
            dao.leave(confirmed).also { left -> if (left == 0) withContext(Dispatchers.IO) { store.clear() } }
        }
    }
}
