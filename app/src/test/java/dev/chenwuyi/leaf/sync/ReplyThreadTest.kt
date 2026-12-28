package dev.chenwuyi.leaf.sync

import android.app.Application
import dev.chenwuyi.leaf.data.notion.HttpNotionOAuthRelay
import dev.chenwuyi.leaf.data.notion.NotionClient
import dev.chenwuyi.leaf.data.notion.NotionException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置 connects to Notion from the main thread. A reply's headers can come before its body, and reading that body,
 * or closing it unread, then touches the network: on the main thread Android ends the app for it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ReplyThreadTest {
    private val touchedOn: MutableSet<Thread> = ConcurrentHashMap.newKeySet()

    private fun answering(code: Int, json: String) = OkHttpClient.Builder().addInterceptor { chain ->
        val body = object : ResponseBody() {
            private val source = object : ForwardingSource(Buffer().writeUtf8(json)) {
                override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { touchedOn += Thread.currentThread() }
                override fun close() = super.close().also { touchedOn += Thread.currentThread() }
            }.buffer()

            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = -1
            override fun source(): BufferedSource = source
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body(body).build()
    }.build()

    private fun offThisThread(call: suspend () -> Unit) {
        runBlocking { try { call() } catch (_: NotionException) { } }
        assertTrue(touchedOn.isNotEmpty())
        assertFalse(Thread.currentThread() in touchedOn)
    }

    private fun client(code: Int, json: String) = NotionClient(answering(code, json), "http://127.0.0.1/v1/".toHttpUrl(), requestIntervalMillis = 0)

    private fun relay(code: Int, json: String) = HttpNotionOAuthRelay(answering(code, json), "http://127.0.0.1/".toHttpUrl(), "leaf")

    @Test
    fun should_read_the_reply_off_the_calling_thread_when_notion_answers() = offThisThread { client(200, "{}").get("test-only", "users/me") }

    @Test
    fun should_read_the_reply_off_the_calling_thread_when_notion_refuses() = offThisThread { client(401, "{}").get("test-only", "users/me") }

    @Test
    fun should_read_the_tokens_off_the_calling_thread_when_the_relay_answers() =
        offThisThread { relay(200, """{"access_token":"test-only-a","refresh_token":"test-only-r"}""").exchange("test-only-code") }

    @Test
    fun should_close_the_reply_off_the_calling_thread_when_the_relay_refuses() = offThisThread { relay(400, "{}").exchange("test-only-code") }
}
