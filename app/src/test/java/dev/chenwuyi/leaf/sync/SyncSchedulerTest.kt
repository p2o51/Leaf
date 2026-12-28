package dev.chenwuyi.leaf.sync

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import dev.chenwuyi.leaf.data.sync.SyncScheduler
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SyncSchedulerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** One entry per run, with the pull flag it was given. */
    private val runs = CopyOnWriteArrayList<Boolean>()
    @Volatile private var hold: CompletableDeferred<Unit>? = null
    @Volatile private var answer: ListenableWorker.Result = ListenableWorker.Result.success()
    private lateinit var work: WorkManager
    private lateinit var scheduler: SyncScheduler

    @Before
    fun setUp() {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                object : CoroutineWorker(appContext, workerParameters) {
                    override suspend fun doWork(): Result {
                        runs += inputData.getBoolean("pull", true)
                        hold?.await()
                        return answer
                    }
                }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setMinimumLoggingLevel(Log.ERROR).setWorkerFactory(factory).build())
        work = WorkManager.getInstance(context)
        scheduler = SyncScheduler(context, debounceMillis = 0)
    }

    private suspend fun jobs() = work.getWorkInfosForUniqueWorkFlow("leaf-sync").first().filter { !it.state.isFinished }
    private suspend fun online(job: WorkInfo) = WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(job.id)
    private suspend fun until(check: suspend () -> Boolean) = withTimeout(10_000) { while (!check()) delay(20) }

    @Test
    fun should_keep_one_waiting_job_when_many_edits_are_made_offline() = runBlocking {
        repeat(20) { scheduler.enqueue(pull = false) }
        assertEquals(1, jobs().size)
    }

    @Test
    fun should_queue_one_more_job_when_edits_are_made_while_a_sync_runs() = runBlocking {
        hold = CompletableDeferred()
        scheduler.enqueue(pull = false)
        online(jobs().single())
        until { runs.size == 1 }
        repeat(5) { scheduler.enqueue(pull = false) }
        assertEquals(listOf(WorkInfo.State.BLOCKED, WorkInfo.State.RUNNING), jobs().map { it.state }.sortedBy { it.name })

        hold!!.complete(Unit)
        until { jobs().singleOrNull()?.state == WorkInfo.State.ENQUEUED }
        online(jobs().single())
        until { jobs().isEmpty() }
        assertEquals(2, runs.size)
    }

    @Test
    fun should_pull_too_when_leaf_is_opened_while_a_push_waits() = runBlocking {
        scheduler.enqueue(pull = false)
        scheduler.enqueue(pull = true)
        until { "pull" in jobs().single().tags }
        // A later edit does not take the pull away again.
        scheduler.enqueue(pull = false)
        online(jobs().single())
        until { jobs().isEmpty() }
        assertEquals(listOf(true), runs.toList())
    }

    @Test
    fun should_start_afresh_when_leaf_is_opened_during_a_long_backoff() = runBlocking {
        answer = ListenableWorker.Result.retry()
        scheduler.enqueue(pull = false)
        val first = jobs().single()
        online(first)
        until { jobs().single().runAttemptCount == 1 }
        // An edit waits for the retry; opening Leaf does not.
        scheduler.enqueue(pull = false)
        assertEquals(first.id, jobs().single().id)
        scheduler.enqueue(pull = true)
        val fresh = jobs().single()
        assertTrue(fresh.id != first.id && fresh.runAttemptCount == 0)
    }
}
