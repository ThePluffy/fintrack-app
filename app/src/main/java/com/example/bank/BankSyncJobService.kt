package com.example.bank

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.example.data.db.AppDatabase
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.system.AppErrorLogger
import com.example.system.BudgetAlerts
import com.example.system.FinanzKompassWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Fetches new bookings while the app is closed, four times a day as allowed by the banks. */
class BankSyncJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        AppErrorLogger.init(applicationContext)
        scope.launch {
            try {
                val database = AppDatabase.getInstance(applicationContext)
                val repository = FinanceRepository(database.dao(), database)
                val committer = ImportCommitter(repository)
                val summary = BankSyncManager(repository, committer, BankStore(applicationContext)).sync(SyncTrigger.BACKGROUND)
                if (summary.importedCount > 0) {
                    // Before the alerts: a transfer between own accounts uses up no budget
                    committer.markCertainTransfers()
                    val preferences = UserPreferencesRepository(applicationContext)
                    PayPalNotificationPurposes(repository, preferences).apply()
                    summary.months.sorted().forEach { BudgetAlerts.checkAndNotify(applicationContext, repository, preferences, it) }
                    FinanzKompassWidgetProvider.updateAllWidgets(applicationContext)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppErrorLogger.logError("Bankverbindung", "Abruf im Hintergrund fehlgeschlagen", e)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        scope.cancel()
        return false // the next regular run is soon enough
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 4202

        /** Runs only while at least one account is synced automatically. */
        fun schedule(context: Context, enabled: Boolean) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (!enabled) {
                scheduler.cancel(JOB_ID)
                return
            }
            if (scheduler.getPendingJob(JOB_ID) != null) return // rescheduling would restart the period
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, BankSyncJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(BankSyncManager.BACKGROUND_GAP_MILLIS + 5 * 60_000L)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(job) }
        }
    }
}
