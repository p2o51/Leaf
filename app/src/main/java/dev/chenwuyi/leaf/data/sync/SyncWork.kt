package dev.chenwuyi.leaf.data.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dev.chenwuyi.leaf.LeafApplication
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val engine = (applicationContext as LeafApplication).container.sync
        return when (engine.run(pull = inputData.getBoolean(KeyPull, true))) {
            RunResult.Done, RunResult.Stopped -> Result.success()
            RunResult.RetryLater -> Result.retry()
        }
    }

    companion object {
        const val KeyPull = "pull"
    }
}

/**
 * Asks WorkManager to sync. Edits arrive keystroke by keystroke, so requests are gathered for a
 * moment; then one job waits at most, however many edits were made offline. A job that is waiting reads
 * the outbox only once it runs, so it covers every edit made before that. A job that is running may have
 * read it already, so an edit made meanwhile gets a job behind it. The running one is never cancelled
 * half-way through an append (that could leave a block in Notion that Leaf does not know about).
 */
class SyncScheduler(context: Context, private val debounceMillis: Long = 1_500) {
    private val turn = Mutex()
    private val work = WorkManager.getInstance(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pending: Job? = null

    @Synchronized
    fun request(pull: Boolean = false) {
        pending?.cancel()
        pending = scope.launch {
            delay(debounceMillis)
            enqueue(pull)
        }
    }

    fun now() {
        scope.launch { enqueue(pull = true) }
    }

    /** Looks at what is queued and adds to it as one step, so two callers cannot both find nothing waiting. */
    internal suspend fun enqueue(pull: Boolean) = turn.withLock { add(pull) }

    private suspend fun add(pull: Boolean) {
        val jobs = work.getWorkInfosForUniqueWorkFlow(Name).first().filter { !it.state.isFinished }
        val waiting = jobs.firstOrNull { it.state != WorkInfo.State.RUNNING }
        if (waiting == null) {
            work.enqueueUniqueWork(Name, ExistingWorkPolicy.APPEND_OR_REPLACE, newJob(pull).build()).await()
            return
        }
        // Opening Leaf or 立即同步 does not sit out a retry's backoff, which can grow to hours. One about to
        // start is left alone: replacing it could cancel it just as it begins.
        val backingOff = jobs.any { it.runAttemptCount > 0 && it.nextScheduleTimeMillis - System.currentTimeMillis() > SoonMillis }
        if (pull && backingOff && jobs.none { it.state == WorkInfo.State.RUNNING }) {
            work.enqueueUniqueWork(Name, ExistingWorkPolicy.REPLACE, newJob(true).build()).await()
        } else if (pull && PullTag !in waiting.tags) {
            work.updateWork(newJob(true).setId(waiting.id).build())
        }
    }

    private fun newJob(pull: Boolean): OneTimeWorkRequest.Builder {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(androidx.work.workDataOf(SyncWorker.KeyPull to pull))
        return if (pull) request.addTag(PullTag) else request
    }

    internal companion object {
        const val Name = "leaf-sync"
        const val PullTag = "pull"
        private const val SoonMillis = 5_000L
    }
}
