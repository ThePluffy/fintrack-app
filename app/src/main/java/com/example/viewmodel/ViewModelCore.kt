package com.example.viewmodel

import android.app.Application
import com.example.ai.FinanceAiService
import com.example.bank.BankStore
import com.example.bank.BankSyncManager
import com.example.bank.FirstImport
import com.example.data.db.AppDatabase
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.PlannerItem
import com.example.domain.PlannerProjection
import com.example.domain.PlannerResult
import com.example.system.AppErrorLogger
import com.example.system.BudgetAlerts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CoroutineScope

/**
 * Shared state and helpers every feature file of [FinanzKompassViewModel] builds on.
 * The ViewModel holds the state and overrides these members; this interface only declares them so the feature
 * interfaces (`*Actions.kt`) can use them. Kotlin interfaces cannot have internal members, so they are public,
 * but they are meant for the feature interfaces only. Also holds the IO launcher and the undo engine.
 */
interface ViewModelCore {

    // State held by FinanzKompassViewModel

    val db: AppDatabase
    val repository: FinanceRepository
    val importCommitter: ImportCommitter
    val preferences: UserPreferencesRepository
    val aiService: FinanceAiService
    val _selectedYearMonth: MutableStateFlow<String>
    val _todayDateKey: MutableStateFlow<Int>
    val _undoStack: MutableStateFlow<List<UndoEntry>>
    val _aiState: MutableStateFlow<AiAuxiliaryState>
    val bankStore: BankStore
    val bankSync: BankSyncManager
    val _bankState: MutableStateFlow<BankUiState>
    val bankActionLock: Mutex
    val _balanceTakeover: MutableStateFlow<BalanceTakeoverState?>
    var pendingFirstImport: FirstImport?
    var contractCheckJob: Job?
    var csvWebLookupJob: Job?
    val isCommittingCsvImport: java.util.concurrent.atomic.AtomicBoolean
    var csvParseJob: Job?
    var merchantAiJob: Job?
    val _plannerItems: MutableStateFlow<List<PlannerItem>>
    val _baselinePlannerItems: MutableStateFlow<List<PlannerItem>>
    val _plannerHorizonMonths: MutableStateFlow<Int>
    val _plannerResult: MutableStateFlow<PlannerResult>
    val _plannerProjection: MutableStateFlow<PlannerProjection>
    val _snackbarEvents: MutableSharedFlow<SnackbarEvent>
    val uiState: StateFlow<FinanzKompassUiState>

    /** The ViewModel's lifecycle scope (androidx `viewModelScope`). */
    val viewModelScope: CoroutineScope

    /** Provided by [androidx.lifecycle.AndroidViewModel]. */
    fun <T : Application> getApplication(): T

    /**
     * Background work of a user action. An unexpected error is logged and reported in a snackbar instead of ending
     * the app (an uncaught exception in viewModelScope closes it).
     */
    fun launchIo(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): kotlinx.coroutines.Job =
        viewModelScope.launch(Dispatchers.IO) {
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
        _undoStack.update { (it + UndoEntry(label, revert)).takeLast(20) }
        _snackbarEvents.tryEmit(SnackbarEvent(label, canUndo = true))
    }

    fun emitMessage(message: String) {
        _snackbarEvents.tryEmit(SnackbarEvent(message, canUndo = false))
    }

    fun undoLastAction() {
        launchIo {
            undoLastActionNow()
        }
    }

    suspend fun undoLastActionNow() {
        var taken: UndoEntry? = null
        _undoStack.update { stack ->
            taken = stack.lastOrNull()
            stack.dropLast(1)
        }
        val last = taken ?: return
        val result = runCatching { last.revert() }
        result.exceptionOrNull()?.let { err ->
            AppErrorLogger.logError("Rückgängig", "Rückgängig fehlgeschlagen (${err.javaClass.simpleName})")
        }
        val msg = if (result.isSuccess) "Rückgängig gemacht: ${last.label}" else "Rückgängig fehlgeschlagen: ${last.label}"
        _snackbarEvents.tryEmit(SnackbarEvent(msg, canUndo = false))
    }

    // --- Budget Threshold Notifications ---

    suspend fun checkAndNotifyBudgets(yearMonth: String) =
        BudgetAlerts.checkAndNotify(getApplication(), repository, preferences, yearMonth)
}
