package com.example.viewmodel

import android.net.Uri
import com.example.BuildConfig
import com.example.bank.BankInfo
import com.example.bank.BankSyncManager
import com.example.bank.SyncTrigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock

private const val MAX_KEY_FILE_BYTES = 64 * 1024

/**
 * Bank connection via Enable Banking of [FinanzKompassViewModel]: access setup, authorization, account
 * assignment, first import (shown in the CSV import preview) and sync.
 */
class BankConnectionActions(
    private val core: ViewModelCore,
    private val transferActions: TransferActions,
    private val csvImportActions: CsvImportActions,
    private val bankStatus: BankStatus
) {
    private val bankStore = core.bankStore
    private val bankSync = core.bankSync

    // --- Bank connection (Enable Banking) ---

    /**
     * Runs one bank action after the other and shows its result in the bank screen. Nothing is dropped: coming back from
     * the bank also starts the automatic sync, and the one-time code must not get lost because of it.
     */
    private fun bankAction(block: suspend () -> String) {
        core.launchIo {
            bankStatus.actionLock.withLock {
                bankStatus.state.update { it.copy(isBusy = true, message = "") }
                val message = try {
                    block()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    BankSyncManager.germanMessage(e)
                }
                runCatching { bankStatus.refresh() }
                bankStatus.state.update { it.copy(isBusy = false, message = message) }
            }
        }
    }

    fun configureBankAccess(applicationId: String, keyFile: Uri) = bankAction {
        val pem = core.app.contentResolver.openInputStream(keyFile)?.use { input ->
            val bytes = ByteArray(MAX_KEY_FILE_BYTES)
            var size = 0
            while (size < bytes.size) {
                val read = input.read(bytes, size, bytes.size - size)
                if (read < 0) break
                size += read
            }
            String(bytes, 0, size, Charsets.UTF_8)
        } ?: throw IllegalStateException("Die Schlüsseldatei konnte nicht gelesen werden.")
        bankSync.configure(applicationId, pem, BuildConfig.BANK_REDIRECT_URL)
            ?: "Zugang geprüft und verschlüsselt gespeichert. Lösche die .pem-Datei jetzt aus den Downloads."
    }

    fun loadBanks() = bankAction {
        val banks = bankSync.availableBanks()
        bankStatus.state.update { it.copy(banks = banks) }
        ""
    }

    fun startBankAuthorization(bank: BankInfo) = bankAction {
        val url = bankSync.startAuthorization(bank, BuildConfig.BANK_REDIRECT_URL)
        bankStatus.state.update { it.copy(openUrl = url) }
        ""
    }

    fun onBankUrlOpened(opened: Boolean) {
        bankStatus.state.update {
            it.copy(openUrl = null, message = if (opened) it.message else "Auf diesem Handy wurde kein Browser gefunden.")
        }
    }

    fun finishBankAuthorization(url: String) = bankAction {
        val connection = bankSync.finishAuthorization(url, BuildConfig.BANK_REDIRECT_URL)
        if (connection == null) {
            "Diese Adresse gehört zu keiner offenen Anmeldung. Starte die Verbindung bitte neu."
        } else {
            core.emitMessage("${connection.bankName} verbunden")
            "${connection.bankName} verbunden. Ordne jetzt die Konten zu."
        }
    }

    fun assignBankAccount(identificationHash: String, localAccountId: Long?) = bankAction {
        bankSync.assignAccount(identificationHash, localAccountId)
        ""
    }

    fun disconnectBank(sessionId: String) = bankAction {
        bankSync.disconnect(sessionId)
        "Verbindung getrennt. Deine Buchungen bleiben erhalten."
    }

    fun removeBankAccess() = bankAction {
        bankStore.load().connections.forEach { bankSync.disconnect(it.sessionId) }
        bankStore.clear()
        "Zugang gelöscht. Deine Buchungen bleiben erhalten."
    }

    /** Shows the first bookings in the import preview. Nothing is stored before the user confirms. */
    fun prepareFirstBankImport(identificationHash: String) = bankAction {
        val first = bankSync.prepareFirstImport(identificationHash)
        if (first.result.items.none { !it.isDuplicate }) {
            bankSync.confirmFirstImport(first)
            "Alles schon vorhanden. Neue Buchungen kommen ab jetzt automatisch. ${first.notice}".trim()
        } else {
            csvImportActions.showBankImportPreview(first)
            first.notice
        }
    }

    fun syncBanks(trigger: SyncTrigger) {
        // Nothing to do without an automatically synced account; don't disturb an open import preview either
        if (core.aiState.value.csvPreview != null) return
        if (trigger == SyncTrigger.APP_OPENED && bankStatus.state.value.connections.none { c -> c.accounts.any { it.firstImportDone } }) return
        bankAction {
            val summary = bankSync.sync(trigger)
            summary.undoSteps.forEach { core.pushUndo(it.label, it.revert) }
            if (summary.importedCount > 0) {
                transferActions.markCertainTransfers()
                core.applyPayPalPurposes()
                summary.months.sorted().forEach { core.checkAndNotifyBudgets(it) }
            }
            when {
                summary.errors.isNotEmpty() -> {
                    if (trigger == SyncTrigger.APP_OPENED) core.emitMessage(summary.errors.first())
                    summary.errors.distinct().joinToString("\n")
                }
                trigger != SyncTrigger.MANUAL -> ""
                summary.importedCount > 0 -> "${summary.importedCount} neue Buchung(en) übernommen."
                summary.attemptedAccounts == 0 -> "Gerade ist kein Abruf möglich (Tageslimit der Bank oder noch kein Konto eingerichtet)."
                else -> "Keine neuen Buchungen."
            }
        }
    }
}
