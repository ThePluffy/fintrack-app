package com.example.viewmodel

import android.app.Application
import com.example.ai.FinanceAiService
import com.example.bank.BankStore
import com.example.bank.BankSyncManager
import com.example.bank.PayPalNotificationPurposes
import com.example.bank.PsuHeaders
import com.example.data.db.AppDatabase
import com.example.data.model.TransactionEntity
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.DateUtils
import com.example.system.AppErrorLogger
import com.example.system.BudgetAlerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Shared state and helpers of [FinanzKompassViewModel] that every feature class (`*Actions.kt`) gets in its
 * constructor: data access, the state flows several features change, the IO launcher, snackbar messages and the
 * undo history.
 *
 * @param scope the ViewModel's lifecycle scope (androidx `viewModelScope`)
 */
class ViewModelCore(
    val app: Application,
    val db: AppDatabase,
    val scope: CoroutineScope
) {
    val repository = FinanceRepository(db.dao(), db)
    val importCommitter = ImportCommitter(repository)
    val preferences = UserPreferencesRepository(app)
    val aiService = FinanceAiService.fromPreferences(preferences)

    val selectedYearMonth = MutableStateFlow(DateUtils.currentYearMonth())
    val todayDateKey = MutableStateFlow(DateUtils.currentDateKey())

    /** AI results, the CSV / bank import preview and other short-lived dialog state. */
    val aiState = MutableStateFlow(AiAuxiliaryState())

    val bankStore = BankStore(app)
    val bankSync = BankSyncManager(
        repository = repository,
        committer = importCommitter,
        store = bankStore,
        psuHeaders = { PsuHeaders.build(app, it) }
    )

    val bankStatus = BankStatus(this)

    val snackbarEvents = MutableSharedFlow<SnackbarEvent>(extraBufferCapacity = 10)
    val undoHistory = UndoHistory(this)

    /**
     * Background work of a user action. An unexpected error is logged and reported in a snackbar instead of ending
     * the app (an uncaught exception in viewModelScope closes it).
     */
    fun launchIo(block: suspend CoroutineScope.() -> Unit): Job =
        scope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppErrorLogger.logError("Aktion", "Unerwarteter Fehler (${e.javaClass.simpleName})", e)
                emitMessage("Das hat nicht geklappt – Details stehen im Fehlerprotokoll.")
            }
        }

    // --- Undo and redo, see [UndoHistory] ---

    fun pushUndo(label: String, revert: suspend () -> Unit) = pushUndo(label, touchesSettings = false, revert)

    /** @param touchesSettings see [UndoEntry.touchesSettings] */
    fun pushUndo(label: String, touchesSettings: Boolean, revert: suspend () -> Unit) =
        undoHistory.push(UndoEntry(label, touchesSettings, revert))

    fun emitMessage(message: String) {
        snackbarEvents.tryEmit(SnackbarEvent(message, canUndo = false))
    }

    /**
     * The booking [shown] on the screen as it is stored now: a sync or the duplicate check may have changed it
     * meanwhile. Null, with a message, once it was deleted – it must not be brought back.
     */
    suspend fun storedBooking(shown: TransactionEntity): TransactionEntity? {
        val stored = repository.getAllTransactionsOnce().firstOrNull { it.id == shown.id }
        if (stored == null) emitMessage("Die Buchung wurde inzwischen gelöscht – nichts geändert.")
        return stored
    }

    fun undoLastAction() {
        launchIo { undoHistory.undo() }
    }

    fun redoLastAction() {
        launchIo { undoHistory.redo() }
    }

    // --- PayPal ---

    /** Adds the notes of PayPal notifications to bookings just imported. A failure never fails the import. */
    suspend fun applyPayPalPurposes() {
        try {
            PayPalNotificationPurposes(repository, preferences).apply()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("PayPal", "Verwendungszwecke konnten nicht ergänzt werden (${e.javaClass.simpleName})", e)
        }
    }

    // --- Budget Threshold Notifications ---

    suspend fun checkAndNotifyBudgets(yearMonth: String) =
        BudgetAlerts.checkAndNotify(app, repository, preferences, yearMonth)
}
