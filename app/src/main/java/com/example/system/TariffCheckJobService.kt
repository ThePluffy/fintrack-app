package com.example.system

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import com.example.ai.FinanceAiService
import com.example.ai.configureAppCheck
import com.example.data.db.AppDatabase
import com.example.data.model.TariffAlertEntity
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.domain.CurrencyUtils
import com.example.domain.IndividualTariff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val TAG = "TariffCheckJob"
private const val TARIFF_JOB_ID = 4201
private const val ONE_DAY_MILLIS = 24L * 60L * 60L * 1000L
private const val THIRTY_DAYS_MILLIS = 30L * 24L * 60L * 60L * 1000L

class TariffCheckJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        // The job may run in a fresh process without MainActivity: without App Check every Firebase AI request
        // is rejected, and without init() the error log entries would be lost.
        configureAppCheck(applicationContext)
        AppErrorLogger.init(applicationContext)
        scope.launch {
            try {
                val prefs = UserPreferencesRepository(applicationContext)
                val settings = prefs.getSettingsOnce()
                val db = AppDatabase.getInstance(applicationContext)
                val repo = FinanceRepository(db.dao())

                // 1. Offline daily contract cancellation deadline check ("Kündigungswecker")
                if (settings.contractDeadlineAlertsEnabled) {
                    BudgetAlerts.checkAndNotifyContractDeadlines(applicationContext, repo, prefs)
                }

                // 2. Monthly AI tariff check (throttled to at most once every 30 days)
                if (!settings.tariffCheckEnabled || !settings.aiFeaturesEnabled) {
                    return@launch // jobFinished() is called exactly once in finally
                }
                val nowMillis = System.currentTimeMillis()
                if (settings.lastInsuranceCheckMillis > 0L &&
                    nowMillis - settings.lastInsuranceCheckMillis < THIRTY_DAYS_MILLIS
                ) {
                    return@launch
                }

                // Contracts the user confirmed as cheapest aren't checked again every month
                val fixed = repo.getFixedItemsOnce().filterNot { IndividualTariff.isConfirmedBest(it) }
                val insurances = repo.getInsuranceChecksOnce()
                val profile = repo.getLifeProfileOnce()

                val currentYm = com.example.domain.DateUtils.currentYearMonth()
                if (fixed.none { IndividualTariff.isCheckable(it, currentYm) }) {
                    return@launch // jobFinished() is called exactly once in finally
                }

                val ai = FinanceAiService.fromPreferences(prefs)
                if (!ai.isAiConfigured()) {
                    return@launch
                }
                val result = ai.checkContractsAndInsurances(fixed, insurances, profile)
                result.onSuccess { check ->
                    val now = System.currentTimeMillis()
                    prefs.setLastInsuranceCheckMillis(now)

                    val cheaper = IndividualTariff.acceptedFindings(check.tariffFindings, fixed, now)
                    // Hints of earlier checks that don't hold for the individual tariff
                    val acceptedIds = cheaper.map { it.item.id }.toSet()
                    fixed.filter { it.id !in acceptedIds && IndividualTariff.isCheckable(it, currentYm) }
                        .forEach { repo.dismissTariffAlertsOf(it.id) }
                    if (cheaper.isNotEmpty()) {
                        val totalMonthlySave = cheaper.sumOf { it.monthlySavingsCents }
                        cheaper.forEach { finding ->
                            repo.upsertActiveTariffAlert(
                                TariffAlertEntity(
                                    fixedItemId = finding.item.id,
                                    title = "Günstigerer Tarif: ${finding.item.title}",
                                    summary = finding.summary,
                                    estimatedMonthlySavingsCents = finding.monthlySavingsCents,
                                    createdAt = now
                                )
                            )
                        }
                        NotificationHelper.showTariffSavingsNotification(
                            context = applicationContext,
                            title = "Sparpotenzial bei deinen Verträgen gefunden",
                            message = if (settings.appLockEnabled) {
                                "Bei ${cheaper.size} Vertrag/Verträgen gibt es günstigere Tarife. Details siehst du in FinTrack."
                            } else {
                                "Bis zu ${CurrencyUtils.formatEuro(totalMonthlySave)}/Monat bei ${cheaper.size} Vertrag/Verträgen sparen."
                            }
                        )
                    }
                }.onFailure { err ->
                    Log.e(TAG, "Monthly background tariff check failed", err)
                }
            } catch (e: CancellationException) {
                throw e // the system stopped the job (onStopJob): not an error worth logging
            } catch (e: Exception) {
                Log.e(TAG, "TariffCheckJobService error", e)
                // Logcat alone is invisible to the user; the AI errors themselves are logged by FinanceAiService
                AppErrorLogger.logError("Tarif-Check (Hintergrund)", e.javaClass.simpleName, e)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        scope.cancel()
        return true
    }

    companion object {
        fun scheduleMonthlyCheck(context: Context, enabled: Boolean) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (!enabled) {
                scheduler.cancel(TARIFF_JOB_ID)
                return
            }
            // Runs daily so local contract cancellation deadlines (14d / 3d) are caught reliably;
            // the AI tariff check inside throttles itself to once every 30 days.
            val pending = scheduler.getPendingJob(TARIFF_JOB_ID)
            @Suppress("DEPRECATION")
            if (pending != null && pending.isPersisted && pending.intervalMillis == ONE_DAY_MILLIS &&
                pending.networkType == JobInfo.NETWORK_TYPE_ANY
            ) return
            val component = ComponentName(context, TariffCheckJobService::class.java)
            val jobInfo = JobInfo.Builder(TARIFF_JOB_ID, component)
                .setPeriodic(ONE_DAY_MILLIS)
                // The AI tariff check needs the network; without a connection the run would only fail.
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        setRequiresBatteryNotLow(true)
                    }
                }
                // Without persistence the job is dropped on every reboot.
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(jobInfo) }
        }
    }
}
