package com.example.viewmodel

import com.example.domain.BackupSerializer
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
interface SettingsActions : ViewModelCore, BankConnectionActions {

    // --- Settings Toggles, Backup & Delete ---

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { preferences.setThemeMode(mode) }

    fun setTransactionSortMode(modeName: String) = viewModelScope.launch { preferences.setTransactionSortMode(modeName) }

    fun setHideAnnualTransactions(hide: Boolean) = viewModelScope.launch { preferences.setHideAnnualTransactions(hide) }

    fun setOnboardingDone(done: Boolean) = viewModelScope.launch { preferences.setOnboardingDone(done) }

    /** Installs that already hold accounts or bookings never see the setup wizard. */
    suspend fun markOnboardingDoneForExistingData() {
        if (preferences.getSettingsOnce().onboardingDone) return
        if (repository.getAccountsOnce().isNotEmpty() || repository.getAllTransactionsOnce().isNotEmpty()) {
            preferences.setOnboardingDone(true)
        }
    }

    fun setBudgetAlertsEnabled(enabled: Boolean) = viewModelScope.launch { preferences.setBudgetAlertsEnabled(enabled) }

    fun setBudgetAlertThreshold(percent: Int) = viewModelScope.launch { preferences.setBudgetAlertThreshold(percent) }

    fun setFinancialMonthStartDay(day: Int) = viewModelScope.launch { preferences.setFinancialMonthStartDay(day) }

    fun setAppLockEnabled(enabled: Boolean) = viewModelScope.launch { preferences.setAppLockEnabled(enabled) }

    fun setSavingsGoalsEnabled(enabled: Boolean) = viewModelScope.launch { preferences.setSavingsGoalsEnabled(enabled) }

    fun setGeminiApiKey(apiKey: String) {
        viewModelScope.launch {
            val cleaned = apiKey.trim()
            try {
                preferences.setGeminiApiKey(cleaned)
                emitMessage(
                    if (cleaned.isEmpty()) "Gemini API Key entfernt"
                    else "Gemini API Key verschlüsselt gespeichert"
                )
            } catch (e: Exception) {
                AppErrorLogger.logError("Einstellungen", "Gemini API Key konnte nicht verschlüsselt werden.", e)
                emitMessage("Gemini API Key konnte nicht sicher gespeichert werden (Android Keystore).")
            }
        }
    }

    fun setAutoMerchantLookupEnabled(enabled: Boolean) =
        viewModelScope.launch { preferences.setAutoMerchantLookupEnabled(enabled) }

    fun setAiFeaturesEnabled(enabled: Boolean) = viewModelScope.launch {
        preferences.setAiFeaturesEnabled(enabled)
        emitMessage(if (enabled) "KI-Funktionen eingeschaltet" else "KI-Funktionen ausgeschaltet – es wird nichts mehr an Google gesendet")
    }

    fun setAiWebSearchEnabled(enabled: Boolean) = viewModelScope.launch {
        preferences.setAiWebSearchEnabled(enabled)
        if (!enabled) preferences.setAutoMerchantLookupEnabled(false)
    }

    /** Answers of the setup wizard's AI step; an entered key is stored encrypted like in the settings. */
    fun applyOnboardingAiChoices(aiEnabled: Boolean, webSearchEnabled: Boolean, tariffCheckEnabled: Boolean, apiKey: String) {
        viewModelScope.launch {
            preferences.setAiChoices(aiEnabled, webSearchEnabled, tariffCheckEnabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(getApplication(), s.tariffCheckEnabled || s.contractDeadlineAlertsEnabled)
            if (aiEnabled && apiKey.isNotBlank()) {
                try {
                    preferences.setGeminiApiKey(apiKey.trim())
                } catch (e: Exception) {
                    AppErrorLogger.logError("Einrichtung", "Gemini API Key konnte nicht verschlüsselt werden.", e)
                    emitMessage("Gemini API Key konnte nicht sicher gespeichert werden (Android Keystore).")
                }
            }
        }
    }

    fun setTariffCheckEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setTariffCheckEnabled(enabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(getApplication(), enabled || s.contractDeadlineAlertsEnabled)
        }
    }

    fun setContractDeadlineAlertsEnabled(enabled: Boolean) {
        launchIo {
            preferences.setContractDeadlineAlertsEnabled(enabled)
            val s = preferences.getSettingsOnce()
            TariffCheckJobService.scheduleMonthlyCheck(getApplication(), s.tariffCheckEnabled || enabled)
            if (enabled) {
                BudgetAlerts.checkAndNotifyContractDeadlines(getApplication(), repository, preferences)
            }
        }
    }

    fun setContractDeadlineLeadDays(days: Int) {
        launchIo {
            preferences.setContractDeadlineLeadDays(days)
            BudgetAlerts.checkAndNotifyContractDeadlines(getApplication(), repository, preferences)
        }
    }

    fun setHideWidgetAmountsWhenLocked(hide: Boolean) {
        launchIo {
            preferences.setHideWidgetAmountsWhenLocked(hide)
            runCatching { FinanzKompassWidgetProvider.updateAllWidgets(getApplication()) }
        }
    }

    fun setLiveCaptureEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setLiveCaptureEnabled(enabled)
        }
    }

    fun setLiveCaptureBankAccount(bankId: String, accountId: Long?) {
        viewModelScope.launch {
            preferences.setLiveCaptureBankAccount(bankId, accountId)
        }
    }

    fun setTradeRepublicAccountId(accountId: Long?) {
        viewModelScope.launch {
            preferences.setTradeRepublicAccountId(accountId)
            val currentRef = preferences.getSettingsOnce().tradeRepublicReferenceAccountId
            if (accountId != null && currentRef == accountId) {
                preferences.setTradeRepublicReferenceAccountId(null)
            }
        }
    }

    fun setTradeRepublicReferenceAccountId(accountId: Long?) {
        viewModelScope.launch {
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
            iouShares = repository.getIouSharesOnce()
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
            iouShares = payload.iouShares
        )
    }

    fun restoreFromJsonBackup(jsonText: String) {
        launchIo { restoreFromJsonBackupNow(jsonText) }
    }

    suspend fun restoreFromJsonBackupNow(jsonText: String) {
        val payload = try {
            BackupSerializer.parseFullJson(jsonText)
        } catch (e: com.example.domain.BackupFormatException) {
            // Own texts without file content
            AppErrorLogger.logError("Backup-Wiederherstellung", e.message.orEmpty())
            emitMessage("Backup-Import fehlgeschlagen: ${e.message}")
            return
        } catch (e: Exception) {
            // org.json puts the input into its messages ("… at character N of <whole file>"), i.e. every booking of
            // the backup: only the exception class may go into the log, the snackbar and the stack trace.
            AppErrorLogger.logError(
                "Backup-Wiederherstellung",
                "Datei ist kein gültiges FinTrack-Backup (${e.javaClass.simpleName})"
            )
            emitMessage("Backup-Import fehlgeschlagen: Die Datei ist kein gültiges FinTrack-Backup.")
            return
        }
        try {
            // Any foreign/empty JSON file would otherwise wipe all data and leave only the defaults
            if (payload.accounts.isEmpty() && payload.categories.isEmpty() && payload.transactions.isEmpty()) {
                emitMessage("Backup-Import abgebrochen: Die Datei enthält keine FinTrack-Daten.")
                return
            }
            // Restoring replaces ALL current data – keep a snapshot so the user can undo a wrong file pick
            val previousData = captureFullSnapshot()
            val bankSnapshot = bankStore.load()
            val previousBudgetKeys = preferences.getNotifiedBudgetKeys()
            restoreFullSnapshot(payload)
            resetBankImports(keepAssignments = true)
            preferences.clearNotifiedBudgetKeys()
            pushUndo("Backup wiederhergestellt (${payload.transactions.size} Buchungen)") {
                restoreFullSnapshot(previousData)
                restoreBankState(bankSnapshot)
                // The old data is back, so are its warnings already sent – otherwise they would all come again
                preferences.restoreNotifiedBudgetKeys(previousBudgetKeys)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("Backup-Wiederherstellung", "Wiederherstellung fehlgeschlagen (${e.javaClass.simpleName})")
            emitMessage("Backup-Import fehlgeschlagen: ${e.localizedMessage ?: "Ungültiges Format"}")
        }
    }
}
