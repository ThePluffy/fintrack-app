package com.example.viewmodel

import android.app.Application
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.prefs.UserSettings
import com.example.data.repository.syncSavingsGoalsForChanges
import com.example.domain.CsvDuplicateDetection
import com.example.domain.DateUtils
import com.example.domain.PlannerCalculations
import com.example.system.AppErrorLogger
import com.example.system.TariffCheckJobService
import kotlinx.coroutines.CancellationException
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.sync.withLock

/**
 * Error log, duplicate cleanup and the delete / reset actions of [FinanzKompassViewModel].
 */
interface DataMaintenanceActions : ViewModelCore, TransactionHelpers, CsvImportActions, SettingsActions, BankConnectionActions {

    // --- Error Log Management ---

    fun clearErrorLogs() {
        AppErrorLogger.clearAll()
        emitMessage("Fehler-Protokoll bereinigt")
    }

    fun removeErrorLogEntry(id: String) {
        AppErrorLogger.removeEntry(id)
    }

    fun formatErrorLogsForClipboard(): String = AppErrorLogger.formatAllForClipboard()

    /** Removes the bookings that are certainly stored twice (same bank booking); possible ones need the user. */
    fun removeDuplicateTransactions() {
        launchIo {
            val pairs = CsvDuplicateDetection.findDuplicates(repository.getAllTransactionsOnce()).certain
            if (pairs.isEmpty()) {
                emitMessage("Keine doppelten Buchungen gefunden.")
                return@launchIo
            }
            deleteDuplicatePairsNow(pairs, "${pairs.size} doppelte Buchung(en) entfernt")
        }
    }

    /**
     * Answer to "Mögliche doppelte Buchungen": [remove] deletes the repeated booking of each pair, otherwise both
     * are kept and the pair is not offered again.
     */
    fun resolvePossibleDuplicates(duplicates: List<TransactionEntity>, remove: Boolean) {
        if (duplicates.isEmpty()) return
        launchIo { resolvePossibleDuplicatesNow(duplicates.map { it.id }.toSet(), remove) }
    }

    suspend fun resolvePossibleDuplicatesNow(duplicateIds: Set<Long>, remove: Boolean) {
        val settings = preferences.getSettingsOnce()
        val pairs = CsvDuplicateDetection.findDuplicates(
            repository.getAllTransactionsOnce().filter { !it.isHidden },
            settings.keptDuplicatePairs
        ).possible.filter { it.duplicate.id in duplicateIds }
        if (pairs.isEmpty()) return
        if (remove) {
            deleteDuplicatePairsNow(pairs, "${pairs.size} doppelte Buchung(en) entfernt")
        } else {
            val keys = pairs.map { it.key }
            preferences.addKeptDuplicatePairs(keys)
            pushUndo("${pairs.size} Buchung(en) als echt behalten") { preferences.removeKeptDuplicatePairs(keys) }
        }
    }

    /**
     * Deletes the repeated booking of each pair. Refunds, split bookings and IOU shares that pointed to it are moved
     * to the kept twin first, so no link points into the void; undo restores all of it.
     */
    private suspend fun deleteDuplicatePairsNow(pairs: List<CsvDuplicateDetection.DuplicatePair>, label: String) {
        val removedToKeeper = pairs.associate { it.duplicate.id to it.keeper.id }
        fun moved(id: Long?): Long? = id?.let { removedToKeeper[it] ?: it }
        val allBefore = repository.getAllTransactionsOnce()
        val currentById = allBefore.associateBy { it.id }
        // The kept twin takes over what the user set on the removed one: its cost link ("Versand für Verkauf") and
        // its savings goal, so neither the income's net amount nor the goal's progress gets lost
        val inheritedCostLink = mutableMapOf<Long, Long>()
        val inheritedGoal = mutableMapOf<Long, Long>()
        for (pair in pairs) {
            val dup = currentById[pair.duplicate.id] ?: pair.duplicate
            val keeper = currentById[pair.keeper.id] ?: continue
            dup.costOfIncomeTxId?.takeIf {
                keeper.costOfIncomeTxId == null && keeper.type == TransactionType.EXPENSE && keeper.fixedItemId == null
            }?.let { inheritedCostLink[keeper.id] = it }
            dup.savingsGoalId?.takeIf {
                keeper.savingsGoalId == null && keeper.type == TransactionType.INCOME && keeper.fixedItemId == null
            }?.let { inheritedGoal[keeper.id] = it }
        }
        val linkedBefore = allBefore.filter {
            it.id !in removedToKeeper && (
                it.linkedRefundTxId in removedToKeeper || it.splitParentTxId in removedToKeeper ||
                    it.costOfIncomeTxId in removedToKeeper || it.id in inheritedCostLink || it.id in inheritedGoal
                )
        }
        val sharesBefore = repository.getIouSharesOnce().filter {
            it.expenseTransactionId in removedToKeeper || it.settledByTransactionId in removedToKeeper
        }
        val linkedAfter = linkedBefore.map {
            val goalId = it.savingsGoalId ?: inheritedGoal[it.id]
            it.copy(
                linkedRefundTxId = moved(it.linkedRefundTxId),
                splitParentTxId = moved(it.splitParentTxId),
                costOfIncomeTxId = moved(it.costOfIncomeTxId ?: inheritedCostLink[it.id]),
                savingsGoalId = goalId,
                incomeAllocationScope = if (goalId != null) IncomeAllocationScope.SAVINGS_GOAL else it.incomeAllocationScope
            )
        }
        linkedAfter.forEach { repository.upsertTransaction(it) }
        if (sharesBefore.isNotEmpty()) {
            repository.upsertIouShares(sharesBefore.map {
                it.copy(expenseTransactionId = moved(it.expenseTransactionId)!!, settledByTransactionId = moved(it.settledByTransactionId))
            })
        }
        val removed = pairs.map { it.duplicate }
        removed.forEach { repository.deleteTransactionById(it.id) }
        val goalSnapshots = syncSavingsGoalsForChanges(
            linkedBefore.zip(linkedAfter) + removed.map { (currentById[it.id] ?: it) to null }
        )
        pushUndo(label) {
            repository.insertTransactions(removed)
            linkedBefore.forEach { repository.upsertTransaction(it) }
            if (sharesBefore.isNotEmpty()) repository.upsertIouShares(sharesBefore)
            goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
        }
    }

    fun deleteAllTransactionsOnly() {
        launchIo { deleteAllTransactionsOnlyNow() }
    }

    suspend fun deleteAllTransactionsOnlyNow() {
        val backup = repository.getAllTransactionsOnce()
        val iouBackup = repository.getIouSharesOnce()
        val bankSnapshot = bankStore.load()
        val previousBudgetKeys = preferences.getNotifiedBudgetKeys()
        repository.clearTransactionsOnly()
        resetBankImports(keepAssignments = true)
        preferences.clearNotifiedBudgetKeys()
        pushUndo("Alle Buchungen (${backup.size}) gelöscht") {
            if (backup.isNotEmpty()) repository.insertTransactions(backup)
            if (iouBackup.isNotEmpty()) repository.upsertIouShares(iouBackup)
            restoreBankState(bankSnapshot)
            preferences.restoreNotifiedBudgetKeys(previousBudgetKeys)
        }
    }

    fun deleteEverythingAndReset() {
        launchIo { deleteEverythingAndResetNow() }
    }

    suspend fun deleteEverythingAndResetNow() {
        val snapshot = captureFullSnapshot()
        val bankSnapshot = bankStore.load()
        val previousBudgetKeys = preferences.getNotifiedBudgetKeys()
        val previousSettings = preferences.getSettingsOnce()
        repository.clearAllAndReseed()
        resetBankImports(keepAssignments = false)
        preferences.clearNotifiedBudgetKeys()
        // The accounts are gone and new ones get new ids: live capture would book nowhere and the settings would
        // still show the banks as "Live". Like the Enable Banking assignments, they have to be chosen again.
        preferences.setTradeRepublicAccountId(null)
        preferences.setTradeRepublicReferenceAccountId(null)
        preferences.setLiveCaptureBankAccounts(emptyMap())
        _selectedYearMonth.value = DateUtils.currentYearMonth()
        pushUndo("Alle Daten zurückgesetzt") {
            restoreFullSnapshot(snapshot)
            restoreBankState(bankSnapshot)
            preferences.restoreNotifiedBudgetKeys(previousBudgetKeys)
            // The accounts are back with their old ids, so the old assignments fit again
            preferences.setTradeRepublicAccountId(previousSettings.tradeRepublicAccountId)
            preferences.setTradeRepublicReferenceAccountId(previousSettings.tradeRepublicReferenceAccountId)
            preferences.setLiveCaptureBankAccounts(previousSettings.liveCaptureBankAccounts)
        }
    }

    /**
     * Like a fresh install: besides all data also settings, Gemini API Key, Enable Banking access and error log.
     * There is no undo – the access data can't be kept around for it.
     */
    fun resetAppCompletely() {
        launchIo { resetAppCompletelyNow() }
    }

    suspend fun resetAppCompletelyNow() {
        if (isCommittingCsvImport.get()) {
            emitMessage("Ein Import läuft noch. Bitte danach erneut zurücksetzen.")
            return
        }
        try {
            // No bank action or sync (also the background job) may write old bookings back in between
            bankActionLock.withLock {
                bankSync.exclusive {
                    csvWebLookupJob?.cancel()
                    merchantAiJob?.cancel()
                    contractCheckJob?.cancel()
                    clearCsvPreview()
                    // End the bank sessions where possible; offline the access data is deleted anyway
                    runCatching { bankStore.load().connections.forEach { bankSync.disconnect(it.sessionId) } }
                    // Data first, access data last: an abort never leaves bank access without the app's data reset
                    repository.clearAllAndReseed()
                    preferences.clearAll()
                    bankStore.clear()
                    resetBankImports(keepAssignments = false)
                    AppErrorLogger.clearAll()
                    getApplication<Application>().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                    // "Wie neu installiert": no Keystore keys, no App Check debug settings, no deleted rows left
                    // in free database pages or the write-ahead log
                    com.example.bank.AndroidKeystoreBox.deleteAppKeys()
                    deleteFirebaseLocalSettings(getApplication())
                    runCatching {
                        val sqlDb = db.openHelper.writableDatabase
                        sqlDb.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                        sqlDb.execSQL("VACUUM")
                        sqlDb.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                    }.onFailure { AppErrorLogger.logError("Zurücksetzen", "Datenbank konnte nicht verdichtet werden (${it.javaClass.simpleName})") }
                    TariffCheckJobService.scheduleMonthlyCheck(getApplication(), UserSettings().let {
                        it.tariffCheckEnabled || it.contractDeadlineAlertsEnabled
                    })
                    // Nothing of the old data may stay visible in memory (planner, AI results, bank dialogs)
                    _aiState.value = AiAuxiliaryState()
                    _bankState.value = BankUiState()
                    refreshBankState()
                    _balanceTakeover.value = null
                    _plannerItems.value = emptyList()
                    _baselinePlannerItems.value = emptyList()
                    _plannerResult.value = PlannerCalculations.computePlannerResult(emptyList())
                    _plannerProjection.value =
                        PlannerCalculations.computePlannerProjection(DateUtils.currentYearMonth(), 0L, emptyList())
                    _selectedYearMonth.value = DateUtils.currentYearMonth()
                    // Last, so that no undo step pushed meanwhile could write old data back
                    _undoStack.value = emptyList()
                }
            }
            NotificationManagerCompat.from(getApplication()).cancelAll()
            emitMessage("FinTrack wurde vollständig zurückgesetzt")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("Zurücksetzen", "App konnte nicht vollständig zurückgesetzt werden", e)
            emitMessage("Zurücksetzen fehlgeschlagen. Bitte erneut versuchen.")
        }
    }
}

/** Removes the SharedPreferences Firebase keeps for App Check (debug token) and its own state. */
internal fun deleteFirebaseLocalSettings(context: android.content.Context) {
    val dir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
    dir.listFiles()
        ?.filter { it.name.startsWith("com.google.firebase") && it.name.endsWith(".xml") }
        ?.forEach { file -> runCatching { context.deleteSharedPreferences(file.name.removeSuffix(".xml")) } }
}
