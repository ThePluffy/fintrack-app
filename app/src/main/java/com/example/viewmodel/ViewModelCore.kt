package com.example.viewmodel

import android.app.Application
import com.example.ai.FinanceAiService
import com.example.bank.BankStore
import com.example.bank.BankSyncManager
import com.example.bank.PayPalNotificationPurposes
import com.example.bank.PsuHeaders
import com.example.data.db.AppDatabase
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Shared state and helpers of [FinanzKompassViewModel] that every feature class (`*Actions.kt`) gets in its
 * constructor: data access, the state flows several features change, the IO launcher, snackbar messages and the
 * undo engine.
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
    val undoStack = MutableStateFlow<List<UndoEntry>>(emptyList())

    /** AI results, the CSV / bank import preview and other short-lived dialog state. */
    val aiState = MutableStateFlow(AiAuxiliaryState())

    val bankStore = BankStore(app)
    val bankSync = BankSyncManager(
        repository = repository,
        committer = importCommitter,
        store = bankStore,
        psuHeaders = { PsuHeaders.build(app, it) }
    )

    val snackbarEvents = MutableSharedFlow<SnackbarEvent>(extraBufferCapacity = 10)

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

    // --- Undo Engine ---

    // Atomic updates: undo steps are pushed and taken from several IO coroutines at once (user actions, bank sync)
    fun pushUndo(label: String, revert: suspend () -> Unit) {
        undoStack.update { (it + UndoEntry(label, revert)).takeLast(20) }
        snackbarEvents.tryEmit(SnackbarEvent(label, canUndo = true))
    }

    fun emitMessage(message: String) {
        snackbarEvents.tryEmit(SnackbarEvent(message, canUndo = false))
    }

    fun undoLastAction() {
        launchIo {
            undoLastActionNow()
        }
    }

    suspend fun undoLastActionNow() {
        var taken: UndoEntry? = null
        undoStack.update { stack ->
            taken = stack.lastOrNull()
            stack.dropLast(1)
        }
        val last = taken ?: return
        val result = runCatching { last.revert() }
        result.exceptionOrNull()?.let { err ->
            AppErrorLogger.logError("Rückgängig", "Rückgängig fehlgeschlagen (${err.javaClass.simpleName})")
        }
        val msg = if (result.isSuccess) "Rückgängig gemacht: ${last.label}" else "Rückgängig fehlgeschlagen: ${last.label}"
        snackbarEvents.tryEmit(SnackbarEvent(msg, canUndo = false))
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
