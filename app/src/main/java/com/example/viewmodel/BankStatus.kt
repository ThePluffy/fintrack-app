package com.example.viewmodel

import com.example.bank.BankState
import com.example.bank.BankSyncJobService
import com.example.system.AppErrorLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The bank connection state shown in the UI and the lock that keeps bank actions in order. Shared by the bank
 * connection, the CSV import (bank first-import preview), accounts, backup restore and the data reset.
 */
class BankStatus(private val core: ViewModelCore) {

    val state = MutableStateFlow(BankUiState())

    /** One bank action (or the full reset) at a time, see [BankConnectionActions]. */
    val actionLock = Mutex()

    /**
     * Runs [block] while no bank action and no bank sync (also the background job) runs: for writes that replace
     * the bookings, the accounts or the stored bank state, which a sync would otherwise mix with old data.
     */
    suspend fun <T> withoutBankActivity(block: suspend () -> T): T =
        actionLock.withLock { core.bankSync.exclusive { block() } }

    /** Loads the stored bank state into [state] and (un)schedules the background sync. */
    fun refresh() {
        val stored: BankState = core.bankStore.load()
        state.update {
            it.copy(
                isConfigured = stored.isConfigured,
                applicationId = stored.applicationId,
                connections = stored.connections,
                isWaitingForReturn = stored.pending != null
            )
        }
        BankSyncJobService.schedule(
            core.app,
            stored.connections.any { c -> c.accounts.any { it.firstImportDone && it.localAccountId != null } }
        )
    }

    /** Puts the Enable Banking state (first import done, seen bookings, account assignment) back for an undo. */
    fun restore(snapshot: BankState) {
        runCatching {
            val current = core.bankStore.load()
            // Only the import state of the same connections; access data changed meanwhile stays as it is
            if (current.connections.map { it.sessionId }.toSet() == snapshot.connections.map { it.sessionId }.toSet()) {
                core.bankSync.restoreStateSnapshot(current.copy(connections = snapshot.connections))
            }
        }.onFailure { AppErrorLogger.logError("Bankverbindung", "Wiederherstellen fehlgeschlagen", it) }
        refresh()
    }

    fun resetImports(keepAssignments: Boolean) {
        runCatching { core.bankSync.onAllDataReplaced(keepAssignments) }
            .onFailure { AppErrorLogger.logError("Bankverbindung", "Zurücksetzen fehlgeschlagen", it) }
        refresh()
    }

    /** Forgets everything shown about the bank connection (app reset), then reloads what is stored. */
    fun clear() {
        state.value = BankUiState()
        refresh()
    }
}
