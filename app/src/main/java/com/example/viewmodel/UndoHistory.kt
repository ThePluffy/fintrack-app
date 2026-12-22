package com.example.viewmodel

import com.example.data.repository.DataChangedMeanwhileException
import com.example.data.repository.DatabaseChange
import com.example.data.repository.DatabaseChangeRecorder
import com.example.system.AppErrorLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * @param touchesSettings [revert] also puts back settings or the bank state, which are stored outside the database.
 *   It then runs while no bank action or sync runs, so it must not ask for that itself
 *   ([BankStatus.withoutBankActivity] cannot be nested).
 */
data class UndoEntry(
    val label: String,
    val touchesSettings: Boolean,
    val revert: suspend () -> Unit
)

/** An undone [action] and how to bring it back. */
class RedoEntry(val action: UndoEntry, val databaseChange: DatabaseChange, val restoreSettings: suspend () -> Unit)

/**
 * The last item of each list is the next one to undo / redo. [actionCount] tells an undo that is still running
 * whether something new happened meanwhile.
 */
data class UndoStacks(
    val undo: List<UndoEntry> = emptyList(),
    val redo: List<RedoEntry> = emptyList(),
    val actionCount: Int = 0
)

/**
 * The undo and redo steps of all features. An undo step is described by the action itself ([push]); what it changes is
 * recorded while it runs, so every undo can be redone the same way. A new action ends the redo steps, as usual.
 */
class UndoHistory(private val core: ViewModelCore) {

    private val _stacks = MutableStateFlow(UndoStacks())
    val stacks: StateFlow<UndoStacks> = _stacks.asStateFlow()

    private val changeRecorder = DatabaseChangeRecorder(core.repository)

    /** Quick taps run one after the other, in the order of the steps. */
    private val running = Mutex()

    // Atomic updates: steps are pushed and taken from several IO coroutines at once (user actions, bank sync)
    fun push(entry: UndoEntry) {
        _stacks.update { UndoStacks(undo = (it.undo + entry).takeLast(MAX_STEPS), actionCount = it.actionCount + 1) }
        core.snackbarEvents.tryEmit(SnackbarEvent(entry.label, canUndo = true))
    }

    /** Forgets all steps (app reset), also the one an undo still running would add. */
    fun clear() = _stacks.update { UndoStacks(actionCount = it.actionCount + 1) }

    suspend fun undo() = running.withLock {
        var taken: UndoEntry? = null
        var actionCount = 0
        _stacks.update {
            taken = it.undo.lastOrNull()
            actionCount = it.actionCount
            it.copy(undo = it.undo.dropLast(1))
        }
        val entry = taken ?: return@withLock
        val redoEntry = try {
            if (entry.touchesSettings) {
                core.bankStatus.withoutBankActivity { undoWithSettings(entry) }
            } else {
                RedoEntry(entry, changeRecorder.record(entry.revert)) {}
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("Rückgängig", "Rückgängig fehlgeschlagen (${e.javaClass.simpleName})")
            core.emitMessage("Rückgängig fehlgeschlagen: ${entry.label}")
            return@withLock
        }
        var canRedo = false
        _stacks.update {
            canRedo = it.actionCount == actionCount
            if (canRedo) it.copy(redo = it.redo + redoEntry) else it
        }
        core.snackbarEvents.tryEmit(SnackbarEvent("Rückgängig gemacht: ${entry.label}", canRedo = canRedo))
    }

    private suspend fun undoWithSettings(entry: UndoEntry): RedoEntry {
        val settingsBefore = core.preferences.snapshot()
        val bankBefore = core.bankStore.load()
        val databaseChange = changeRecorder.record(entry.revert)
        val settingsAfter = core.preferences.snapshot()
        val bankAfter = core.bankStore.load()
        return RedoEntry(entry, databaseChange) {
            core.preferences.revertChange(settingsBefore, settingsAfter)
            if (bankBefore != bankAfter) core.bankStatus.restore(bankBefore)
        }
    }

    suspend fun redo() = running.withLock {
        var taken: RedoEntry? = null
        // Back on the undo steps right away: an app reset meanwhile then forgets it like all others
        _stacks.update {
            taken = it.redo.lastOrNull()
            it.copy(undo = it.undo + listOfNotNull(taken?.action), redo = it.redo.dropLast(1))
        }
        val entry = taken ?: return@withLock
        try {
            if (entry.action.touchesSettings) core.bankStatus.withoutBankActivity { redoNow(entry) } else redoNow(entry)
            core.snackbarEvents.tryEmit(SnackbarEvent("Wiederholt: ${entry.action.label}", canUndo = true))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The other steps came after this one and build on it
            _stacks.update { stacks -> stacks.copy(undo = stacks.undo.filter { it !== entry.action }, redo = emptyList()) }
            if (e is DataChangedMeanwhileException) {
                core.emitMessage("Wiederholen nicht möglich, die Daten haben sich inzwischen geändert: ${entry.action.label}")
            } else {
                AppErrorLogger.logError("Wiederholen", "Wiederholen fehlgeschlagen (${e.javaClass.simpleName})")
                core.emitMessage("Wiederholen fehlgeschlagen: ${entry.action.label}")
            }
        }
    }

    private suspend fun redoNow(entry: RedoEntry) {
        changeRecorder.revert(entry.databaseChange)
        // Only once the database changes are in
        entry.restoreSettings()
    }

    private companion object {
        const val MAX_STEPS = 20
    }
}
