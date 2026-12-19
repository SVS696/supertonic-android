package com.brahmadeo.supertonic.tts.books.prepare

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.brahmadeo.supertonic.tts.llm.LlmProviders

/** Run inside a normal Android job, NOT another dataSync service. Each grant may be interrupted.
 * The entry remains durable throughout the job, including if Android kills the process. */
class BookRecoveryJob : JobService() {
    private var params: JobParameters? = null
    private var run: LlmProviders.CloudCancellation? = null

    override fun onStartJob(p: JobParameters): Boolean {
        params = p
        active = true
        val started = runCatching { BookQueue.recover(this) }.getOrDefault(false)
        val worker = if (started) BookPreparation.recoveryWorker() else null
        if (worker == null) {
            active = false
            params = null
            jobFinished(p, BookQueue.refresh(this).any(AndroidBookPause::eligible))
            return true
        }
        run = BookPreparation.cancellationScope()
        worker.invokeOnCompletion {
            Handler(Looper.getMainLooper()).post {
                if (params === p) {
                    params = null
                    active = false
                    run = null
                    jobFinished(p, BookQueue.refresh(this).any(AndroidBookPause::eligible))
                }
            }
        }
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean {
        if (params?.jobId != p.jobId) return false
        params = null
        active = false
        BookPreparation.androidLimit(run)
        run = null
        return true
    }

    companion object {
        private const val ID = 4216
        @Volatile private var active = false
        @Synchronized fun schedule(ctx: Context) {
            if (active) return
            val jobs = ctx.getSystemService(JobScheduler::class.java) ?: return
            val next = BookQueue.refresh(ctx).filter(AndroidBookPause::eligible).minOfOrNull { it.resumeAt }
            if (next == null) { jobs.cancel(ID); return }
            if (jobs.getPendingJob(ID) != null) return
            jobs.schedule(JobInfo.Builder(ID, ComponentName(ctx, BookRecoveryJob::class.java))
                .setMinimumLatency((next - System.currentTimeMillis()).coerceAtLeast(1000L))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(AndroidBookPause.DELAY, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true).build())
        }
    }
}
