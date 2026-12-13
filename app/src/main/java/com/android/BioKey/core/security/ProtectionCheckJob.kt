package com.android.BioKey.core.security

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.bestEffort
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Every 15 minutes or so (Android's shortest period), brings an alert back if it was swiped away:
 * first, while BioKey's storage has been cleared and it isn't set up again
 * ([ProtectionGaps.awaitingSetupAfterClear], [ProtectionAlerts.remindIfStorageCleared]); else,
 * while app locking is off, "App lock is off" ([ProtectionAlerts.remindIfOff]). The reminders at
 * each unlock need BioKey's process alive; with no engine running, Android may end it, and this
 * keeps them going. Scheduled when an engine stops, when a clearing is found, and when
 * notifications are allowed again after one ([ProtectionAlerts.resumeStorageClearedReminders]);
 * cancelled once an engine runs again (set up); kept across restarts of the phone.
 */
class ProtectionCheckJob : JobService() {

    companion object {
        private const val TAG = "ProtectionCheckJob"
        private const val JOB_ID = 4201
        private const val PERIOD_MS = 15 * 60_000L

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            bestEffort {
                scheduler.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(context, ProtectionCheckJob::class.java))
                        .setPeriodic(PERIOD_MS)
                        .setPersisted(true)
                        .build()
                )
            }
        }

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        }
    }

    private val active = AtomicBoolean(false)

    override fun onStartJob(params: JobParameters?): Boolean {
        active.set(true)
        val app = applicationContext
        // Off the main thread: at a cold start this reads BioKey's storage.
        BioKeyExecutors.housekeeping.execute {
            try {
                if (!active.get()) return@execute
                when {
                    // Storage cleared and not set up again: said until it is, engine or not.
                    ProtectionGaps.awaitingSetupAfterClear(app) ->
                        ProtectionAlerts.remindIfStorageCleared(app)
                    ProtectionEngine.isProtecting(app) -> cancel(app)
                    else -> ProtectionAlerts.remindIfOff(app)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Protection check failed: ${e.javaClass.simpleName}")
            } finally {
                if (active.compareAndSet(true, false)) {
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        active.set(false)
        return true
    }
}
