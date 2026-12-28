package dev.chenwuyi.leaf.local

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.viewModelScope
import dev.chenwuyi.leaf.data.Essay
import dev.chenwuyi.leaf.data.EssayBlock
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.Scribble
import dev.chenwuyi.leaf.data.local.EssayBlockEntity
import dev.chenwuyi.leaf.data.local.LeafDatabase
import dev.chenwuyi.leaf.data.local.PhotoStore
import dev.chenwuyi.leaf.data.local.RoomLeafRepository
import dev.chenwuyi.leaf.ui.LeafViewModel
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A photo that cannot be read never becomes a blank picture on the wall; its words are kept. Real image decoding. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnreadablePhotoTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val photos = PhotoStore(context)
    private lateinit var db: LeafDatabase
    private lateinit var repo: RoomLeafRepository

    @Before
    fun setUp() {
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse(NoGrant)) { throw SecurityException("no grant") }
        db = Room.inMemoryDatabaseBuilder(context, LeafDatabase::class.java).allowMainThreadQueries().build()
        repo = RoomLeafRepository(db.dao(), isConnected = { true }, requestSync = {}, importPhoto = photos::import, canReadPhoto = photos::canRead)
    }

    @After
    fun tearDown() = db.close()

    private fun file(name: String, write: (File) -> Unit) = Picture.Local(Uri.fromFile(File(context.cacheDir, name).also(write)).toString())
    private val good = file("good.png") { f -> f.outputStream().use { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
    private val bad = mapOf(
        "not an image" to file("bad.jpg") { it.writeText("not a picture") },
        "empty" to file("empty.jpg") { it.writeText("") },
        "gone" to Picture.Local("file:///nowhere/gone.jpg"),
        "no grant" to Picture.Local(NoGrant),
    )

    private suspend fun wall() = repo.scribbles.first()

    @Test
    fun should_keep_only_the_words_when_the_photo_cannot_be_read() = runBlocking {
        for ((why, picture) in bad) {
            assertFalse(why, repo.canRead(picture))
            val saved = repo.addScribble(why, NotionColor.Default, picture)
            assertEquals(why, saved?.text)
            assertNull(why, saved?.photo)
        }
        assertEquals(bad.keys, wall().map { it.text }.toSet())
        assertTrue(wall().all { it.photo == null })
    }

    @Test
    fun should_keep_nothing_when_the_photo_cannot_be_read_and_there_are_no_words() = runBlocking {
        for ((why, picture) in bad) assertNull(why, repo.addScribble(" ", NotionColor.Default, picture))
        assertEquals(emptyList<Scribble>(), wall())
        assertTrue(db.dao().pendingOps().isEmpty())
    }

    @Test
    fun should_keep_the_good_photo_when_the_other_cannot_be_read() = runBlocking {
        assertTrue(repo.canRead(good))
        repo.addScribble("", NotionColor.Default, good)
        repo.addScribble("", NotionColor.Default, bad.getValue("not an image"))
        val copy = (wall().single().photo as Picture.Local).uri
        assertTrue("its own copy", copy != good.uri && photos.read(copy)!!.isNotEmpty())
    }

    @Test
    fun should_tell_what_became_of_it_when_the_photo_cannot_be_read() = runBlocking {
        val vm = LeafViewModel(repo)
        suspend fun add(text: String, photo: Picture): Pair<Boolean, Scribble?> {
            val told = CompletableDeferred<Pair<Boolean, Scribble?>>()
            vm.addScribble(text, NotionColor.Default, photo, onPhotoLost = { told.complete(true to it) }) { told.complete(false to it) }
            while (!told.isCompleted) { shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(5) }
            return told.await()
        }
        assertEquals(true to null, add("", bad.getValue("empty")))
        add("字", bad.getValue("empty")).let { (lost, saved) -> assertTrue(lost && saved?.text == "字") }
        add("字", good).let { (lost, saved) -> assertTrue(!lost && saved?.photo != null) }
        // It watches the database, which closes now.
        vm.viewModelScope.cancel()
    }

    // ---- in an essay ----------------------------------------------------------------------------

    /** Runs [change] and returns it with what was told about photos meanwhile. */
    private suspend fun told(change: suspend () -> Unit): List<Int> = coroutineScope {
        val heard = mutableListOf<Int>()
        val listening = launch(start = CoroutineStart.UNDISPATCHED) { repo.unreadable.collect { heard += it } }
        change()
        yield()
        listening.cancel()
        heard
    }

    /** The picker's address of [this]: only those are copied in. */
    private fun Picture.Local.picked(): Picture.Local = Picture.Local("content://picker/${uri.hashCode()}").also {
        val from = File(Uri.parse(uri).path.orEmpty())
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse(it.uri)) { from.inputStream() }
    }

    private suspend fun stored(essay: Essay) = db.dao().blocksOf(essay.id)

    @Test
    fun should_put_in_the_good_photos_and_count_the_bad_when_several_go_into_an_essay() = runBlocking {
        val essay = repo.newEssay()
        val words = EssayBlock.Paragraph(essay.blocks.single().id, "字")
        fun photo(id: String, picture: Picture.Local, caption: String = "") = EssayBlock.Photo(id, picture.picked(), caption)
        val full = essay.copy(blocks = listOf(words, photo("a", good), photo("b", bad.getValue("empty")), photo("c", bad.getValue("not an image"), "图说"), photo("d", good)))
        assertEquals(listOf(2), told { repo.updateEssay(full) })
        assertEquals(listOf(words.id, "a", "c", "d"), stored(essay).map { it.id })
        assertEquals(listOf("字", "", "图说", ""), stored(essay).map { it.text })
        assertEquals(listOf("paragraph", "image", "paragraph", "image"), stored(essay).map { it.type })
        assertTrue(stored(essay).filter { it.type == "image" }.all { it.photo!!.startsWith("file:") })
        assertEquals("said once, however often the editor sends it", emptyList<Int>(), told { repo.updateEssay(full.copy(title = "题")) })
        assertEquals(4, stored(essay).size)
    }

    @Test
    fun should_leave_a_photo_already_in_the_essay_alone_when_it_can_no_longer_be_read() = runBlocking {
        val essay = repo.newEssay()
        // As an older Leaf stored it.
        db.dao().upsertBlocks(listOf(EssayBlockEntity("old", essay.id, 1, null, "image", "", "default", photo = NoGrant)))
        val now = repo.essays.first().single()
        assertEquals(emptyList<Int>(), told { repo.updateEssay(now.copy(title = "题")) })
        assertEquals(listOf(essay.blocks.single().id, "old"), stored(essay).map { it.id })
        assertEquals(NoGrant, stored(essay).last().photo)
    }

    @Test
    fun should_say_so_and_keep_the_cover_when_the_new_one_cannot_be_read() = runBlocking {
        val essay = repo.newEssay()
        assertEquals(emptyList<Int>(), told { repo.setCover(essay.id, good.picked()) })
        val cover = db.dao().essay(essay.id)!!.coverUrl
        assertTrue(cover!!.startsWith("file:"))
        assertEquals(listOf(1), told { repo.setCover(essay.id, Picture.Local(NoGrant)) })
        assertEquals(cover, db.dao().essay(essay.id)!!.coverUrl)
    }

    private companion object {
        const val NoGrant = "content://somebody.else/1"
    }
}
