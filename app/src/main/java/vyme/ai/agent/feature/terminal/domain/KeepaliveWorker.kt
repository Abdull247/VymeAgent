package vyme.ai.agent.feature.terminal.domain

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import vyme.ai.agent.feature.settings.data.repository.KeepaliveSettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * Keep-alive Worker: Check whether the resident keep-alive service is alive during the cycle, and restart it if it is killed.
 *
 * START_STICKY relies on the system to be rebuilt when the process is recycled, which is neither timely nor guaranteed; WorkManager is scheduled uniformly by the system to be more reliable.
 * is only scheduled when the user turns on the background keep-alive switch (see [vyme.ai.agent.AIEditorApp]). The task is canceled after it is turned off.
 * Therefore, the switch is still rechecked here to avoid mistaken pull-up caused by the user turning it off after scheduling.
 */
@HiltWorker
class KeepaliveWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParameters: WorkerParameters,
    private val keepaliveSettings: KeepaliveSettingsRepository
) : CoroutineWorker(context, workerParameters) {

    override suspend fun doWork(): Result {
        if (!keepaliveSettings.isEnabled()) return Result.success()
        if (!TerminalKeepaliveService.isRunning(applicationContext)) {
            TerminalKeepaliveService.enablePersistent(applicationContext)
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "keepalive-check"
        /** Minimum period allowed by WorkManager. */
        private const val PERIOD_MINUTES = 15L

        /** Scheduling periodic tasks (idempotent). Called when the keepalive switch is turned on. */
        fun schedule(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<KeepaliveWorker>(PERIOD_MINUTES, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        /** Cancel the periodic bottom-up task. Called when the keepalive switch is turned off. */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}