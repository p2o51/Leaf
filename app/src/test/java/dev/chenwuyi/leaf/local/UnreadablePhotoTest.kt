package dev.chenwuyi.leaf.local

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.viewModelScope
import dev.chenwuyi.leaf.data.NotionColor
import dev.chenwuyi.leaf.data.Picture
import dev.chenwuyi.leaf.data.Scribble
import dev.chenwuyi.leaf.data.local.LeafDatabase
import dev.chenwuyi.leaf.data.local.PhotoStore
import dev.chenwuyi.leaf.data.local.RoomLeafRepository
import dev.chenwuyi.leaf.ui.LeafViewModel
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

    private companion object {
        const val NoGrant = "content://somebody.else/1"
    }
}
