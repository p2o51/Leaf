package dev.chenwuyi.leaf.local

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.chenwuyi.leaf.data.local.EssayBlockEntity
import dev.chenwuyi.leaf.data.local.EssayEntity
import dev.chenwuyi.leaf.data.local.LeafDatabase
import dev.chenwuyi.leaf.data.local.PhotoStore
import dev.chenwuyi.leaf.data.local.RoomLeafRepository
import dev.chenwuyi.leaf.data.local.ScribbleEntity
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PhotoSweepTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dir = File(context.filesDir, "photos").apply { mkdirs() }
    private val photos = PhotoStore(context)
    private val now = System.currentTimeMillis()
    private lateinit var db: LeafDatabase
    private lateinit var repo: RoomLeafRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LeafDatabase::class.java).allowMainThreadQueries().build()
        repo = RoomLeafRepository(db.dao(), isConnected = { true }, requestSync = {})
    }

    @After
    fun tearDown() = db.close()

    private fun file(name: String, days: Int): String {
        val f = File(dir, name).apply { writeText(name) }
        assertTrue(f.setLastModified(now - days * 24L * 60 * 60 * 1000 - 1_000))
        return Uri.fromFile(f).toString()
    }

    private fun left() = dir.list()!!.toSet()
    private suspend fun sweep() = photos.sweep(now) { repo.photosInUse() }

    @Test
    fun should_remove_only_old_files_nothing_points_at() = runBlocking {
        val dao = db.dao()
        dao.upsertScribbles(listOf(ScribbleEntity("s", null, "", "default", 0, localPhoto = file("scribble.jpg", 9))))
        dao.upsertEssays(listOf(EssayEntity("e", null, "", "default", false, 0, coverUrl = file("cover.jpg", 9))))
        // The same file under another path, as after a restored backup.
        file("block.jpg", 9)
        dao.upsertBlocks(listOf(EssayBlockEntity("b", "e", 0, null, "image", "", "default", photo = "file:///data/data/old/files/photos/block.jpg")))
        file("fresh.jpg", 0)
        file("orphan.jpg", 2)
        assertEquals(1, sweep())
        assertEquals(setOf("scribble.jpg", "cover.jpg", "block.jpg", "fresh.jpg"), left())
    }

    @Test
    fun should_keep_a_photo_its_deleted_scribble_can_still_be_undone_to() = runBlocking {
        db.dao().upsertScribbles(listOf(ScribbleEntity("s", null, "", "default", 0, localPhoto = file("undo.jpg", 9)), ScribbleEntity("t", null, "一", "default", 0)))
        val removed = repo.deleteScribbles(setOf("s"))
        assertEquals(0, sweep())
        repo.restoreScribbles(removed)
        assertEquals(setOf("undo.jpg"), left())
    }

    @Test
    fun should_keep_everything_when_there_is_nothing_to_judge_by() = runBlocking {
        file("a.jpg", 9)
        // An empty database may be one that was lost; the photos are then all there is.
        assertEquals(0, sweep())
        runCatching { photos.sweep(now) { throw IOException("database broken") } }
        assertEquals(setOf("a.jpg"), left())
    }
}
