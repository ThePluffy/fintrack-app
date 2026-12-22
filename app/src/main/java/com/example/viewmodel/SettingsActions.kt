package com.example.viewmodel

import com.example.domain.BackupSerializer
import com.example.domain.CashDepositMatcher
import com.example.domain.FullBackupPayload
import com.example.system.AppErrorLogger
import com.example.system.BudgetAlerts
import com.example.system.FinanzKompassWidgetProvider
import com.example.system.TariffCheckJobService
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings toggles and the CSV / JSON backup (export, snapshot, restore) of [FinanzKompassViewModel].
 */
class SettingsActions(
    private val core: ViewModelCore,
    private val bankStatus: BankStatus
) {
    private val repository = core.repository
    private val preferences = core.preferences
    private val bankStore = core.bankStore

    // --- Settings Toggles, Backup & Delete ---

    fun setThemeMode(mode: ThemeMode) = core.scope.launch { preferences.setThemeMode(mode) }

    fun setTransactionSortMode(modeName: String) = core.scope.launch { preferences.setTransactionSortMode(modeName) }

    fun setHideAnnualTransactions(hide: Boolean) = core.scope.launch { preferences.setHideAnnualTransactions(hide) }

    fun setOnboardingDone(done: Boolean) = core.scope.launch { preferences.setOnboardingDone(done) }

    /** Installs that already hold own accounts or bookings never see the setup wizard. */
    suspend fun markOnboardingDoneForExistingData() {
        if (preferences.getSettingsOnce().onboardingDone) return
        if (CashDepositMatcher.hasOwnData(repository.getAccountsOnce(), repository.getAllTransactionsOnce())) {
            preferences.setOnboardingDone(true)
        }
    }

    fun setBudgetAlertsEnabled(enabled: Boolean) = core.scope.launch { preferences.setBudgetAlertsEnabled(enabled) }

    fun setBudgetAlertThreshold(percent: Int) = core.scope.launch { preferences.setBudgetAlertThreshold(percent) }

    fun setFinancialMonthStartDay(day: Int) = core.scope.launch { preferences.setFinancialMonthStartDay(day) }

    fun setAppLockEnabled(enabled: Boolean) = core.scope.launch { preferences.setAppLockEnabled(enabled) }

    fun setSavingsGoalsEnabled(enabled: Boolean) = core.scope.launch { preferences.setSavingsGoalsEnabled(enabled) }

    fun setGeminiApiKey(apiKey: String) {
        core.scope.launch {
            val cleaned = apiKey.trim()
            try {
                preferences.setGeminiApiKey(cleaned)
                core.emitMessage(
                    if (cleaned.isEmpty()) "Gemini API Key entfernt"
                    else "Gemini API Key verschlüsselt gespeichert"
                )
            } catch (e: Exception) {
                AppErrorLogger.logError("Einstellungen", "Gemini API Key konnte nicht verschlüsselt werden.", e)
                core.emitMessage("Gemini API Key konnte nicht sicher gespeichert werden (Android Keystore).")
            }
        }
    }

    fun setAutoMerchantLookupEnabled(enabled: Boolean) =
        core.scope.launch { preferences.setAutoMerchantLookupEnabled(enabled) }

    fun setAiFeaturesEnabled(enabled: Boolean) = core.scope.launch {
        preferences.setAiFeaturesEnabled(enabled)
        core.emitMessage(if (enabled) "KI-Funktionen eingeschaltet" else "KI-Funktionen ausgeschaltet – es wird nichts mehr an Google gesendet")
    }

    fun setAiWebSearchEnabled(enabled: Boolean) = core.scope.launch {
        preferences.setAiWebSearchEnabled(enabled)
        if (!enabled) preferences.setAutoMerchantLookupEnabled(false)
    }

    /** Answers of the setup wizard's AI step; an entered key is stored encrypted like in the settings. */
    fun applyOnboardingAiChoices(aiEnabled: Boolean, webSearchEnabled: Boolean, tariffCheckEnabled: Boolean, apiKey: String) {
        core.scope.launch {
            preferences.setAiChoices(aiEnabled, webSearchEnabled, tariffCheckEnabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(core.app, s.tariffCheckEnabled || s.contractDeadlineAlertsEnabled)
            if (aiEnabled && apiKey.isNotBlank()) {
                try {
                    preferences.setGeminiApiKey(apiKey.trim())
                } catch (e: Exception) {
                    AppErrorLogger.logError("Einrichtung", "Gemini API Key konnte nicht verschlüsselt werden.", e)
                    core.emitMessage("Gemini API Key konnte nicht sicher gespeichert werden (Android Keystore).")
                }
            }
        }
    }

    fun setTariffCheckEnabled(enabled: Boolean) {
        core.scope.launch {
            preferences.setTariffCheckEnabled(enabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(core.app, enabled || s.contractDeadlineAlertsEnabled)
        }
    }

    fun setContractDeadlineAlertsEnabled(enabled: Boolean) {
        core.launchIo {
            preferences.setContractDeadlineAlertsEnabled(enabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(core.app, s.tariffCheckEnabled || enabled)
            if (enabled) {
                BudgetAlerts.checkAndNotifyContractDeadlines(core.app, repository, preferences)
            }
        }
    }

    fun setContractDeadlineLeadDays(days: Int) {
        core.launchIo {
            preferences.setContractDeadlineLeadDays(days)
            BudgetAlerts.checkAndNotifyContractDeadlines(core.app, repository, preferences)
        }
    }

    fun setHideWidgetAmountsWhenLocked(hide: Boolean) {
        core.launchIo {
            preferences.setHideWidgetAmountsWhenLocked(hide)
            runCatching { FinanzKompassWidgetProvider.updateAllWidgets(core.app) }
        }
    }

    fun setLiveCaptureEnabled(enabled: Boolean) {
        core.scope.launch {
            preferences.setLiveCaptureEnabled(enabled)
        }
    }

    fun setLiveCaptureBankAccount(bankId: String, accountId: Long?) {
        core.scope.launch {
            preferences.setLiveCaptureBankAccount(bankId, accountId)
        }
    }

    fun setTradeRepublicAccountId(accountId: Long?) {
        core.scope.launch {
            preferences.setTradeRepublicAccountId(accountId)
            val currentRef = preferences.getSettingsOnce().tradeRepublicReferenceAccountId
            if (accountId != null && currentRef == accountId) {
                preferences.setTradeRepublicReferenceAccountId(null)
            }
        }
    }

    fun setTradeRepublicReferenceAccountId(accountId: Long?) {
        core.scope.launch {
            preferences.setTradeRepublicReferenceAccountId(accountId)
        }
    }

    suspend fun buildCsvExportString(): String = withContext(Dispatchers.IO) {
        BackupSerializer.exportTransactionsCsv(
            transactions = repository.getAllTransactionsOnce(),
            accounts = repository.getAccountsOnce(),
            categories = repository.getCategoriesOnce()
        )
    }

    suspend fun buildFullJsonBackupString(): String = withContext(Dispatchers.IO) {
        BackupSerializer.exportFullJson(captureFullSnapshot())
    }

    suspend fun captureFullSnapshot(): FullBackupPayload {
        return FullBackupPayload(
            accounts = repository.getAccountsOnce(),
            categories = repository.getCategoriesOnce(),
            budgets = repository.getBudgetsOnce(),
            allocations = repository.getBudgetAllocationsOnce(),
            fixedItems = repository.getFixedItemsOnce(),
            transactions = repository.getAllTransactionsOnce(),
            rules = repository.getMerchantRulesOnce(),
            monthlySavings = repository.getMonthlySavingsOnce(),
            savingsGoals = repository.getSavingsGoalsOnce(),
            insuranceChecks = repository.getInsuranceChecksOnce(),
            lifeProfile = repository.getLifeProfileOnce(),
            tariffAlerts = repository.getAllTariffAlertsOnce(),
            iouShares = repository.getIouSharesOnce(),
            monthSettings = repository.getMonthSettingsOnce(),
            plannerScenarios = repository.getPlannerScenariosOnce()
        )
    }

    suspend fun restoreFullSnapshot(payload: FullBackupPayload) {
        repository.restoreFullSnapshot(
            accounts = payload.accounts,
            categories = payload.categories,
            budgets = payload.budgets,
            allocations = payload.allocations,
            fixedItems = payload.fixedItems,
            transactions = payload.transactions,
            rules = payload.rules,
            monthlySavings = payload.monthlySavings,
            savingsGoals = payload.savingsGoals,
            insuranceChecks = payload.insuranceChecks,
            lifeProfile = payload.lifeProfile,
            tariffAlerts = payload.tariffAlerts,
            iouShares = payload.iouShares,
            monthSettings = payload.monthSettings,
            plannerScenarios = payload.plannerScenarios
        )
    }

    fun restoreFromJsonBackup(jsonText: String) {
        core.launchIo { restoreFromJsonBackupNow(jsonText) }
    }

    suspend fun restoreFromJsonBackupNow(jsonText: String) {
        val payload = try {
            BackupSerializer.parseFullJson(jsonText)
        } catch (e: com.example.domain.BackupFormatException) {
            // Own texts without file content
            AppErrorLogger.logError("Backup-Wiederherstellung", e.message.orEmpty())
            core.emitMessage("Backup-Import fehlgeschlagen: ${e.message}")
            return
        } catch (e: Exception) {
            // org.json puts the input into its messages ("… at character N of <whole file>"), i.e. every booking of
            // the backup: only the exception class may go into the log, the snackbar and the stack trace.
            AppErrorLogger.logError(
                "Backup-Wiederherstellung",
                "Datei ist kein gültiges FinTrack-Backup (${e.javaClass.simpleName})"
            )
            core.emitMessage("Backup-Import fehlgeschlagen: Die Datei ist kein gültiges FinTrack-Backup.")
            return
        }
        try {
            // Any foreign/empty JSON file would otherwise wipe all data and leave only the defaults
            if (payload.accounts.isEmpty() && payload.categories.isEmpty() && payload.transactions.isEmpty()) {
                core.emitMessage("Backup-Import abgebrochen: Die Datei enthält keine FinTrack-Daten.")
                return
            }
            // Restoring replaces ALL current data – keep a snapshot so the user can undo a wrong file pick
            // No bank sync may write bookings of the old data into the restored one (or the other way round)
            bankStatus.withoutBankActivity {
                val previousData = captureFullSnapshot()
                val bankSnapshot = bankStore.load()
                val previousBudgetKeys = preferences.getNotifiedBudgetKeys()
                restoreFullSnapshot(payload)
                bankStatus.resetImports(keepAssignments = true)
                preferences.clearNotifiedBudgetKeys()
                core.pushUndo("Backup wiederhergestellt (${payload.transactions.size} Buchungen)") {
                    bankStatus.withoutBankActivity {
                        restoreFullSnapshot(previousData)
                        bankStatus.restore(bankSnapshot)
                        // The old data is back, so are its warnings already sent – otherwise they would all come again
                        preferences.restoreNotifiedBudgetKeys(previousBudgetKeys)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("Backup-Wiederherstellung", "Wiederherstellung fehlgeschlagen (${e.javaClass.simpleName})")
            core.emitMessage("Backup-Import fehlgeschlagen: ${e.localizedMessage ?: "Ungültiges Format"}")
        }
    }
}
