package com.example.viewmodel

import com.example.data.model.TransactionEntity
import com.example.domain.OwnTransferMatcher

/**
 * Transfers between own accounts of [FinanzKompassViewModel].
 */
class TransferActions(private val core: ViewModelCore) {

    private val repository = core.repository
    private val importCommitter = core.importCommitter

    // --- Transfers between own accounts ---

    /** Turns recognised transfers between own accounts into transfers (each step undoable). */
    suspend fun markCertainTransfers() {
        importCommitter.markCertainTransfers().forEach { core.pushUndo(it.label, it.revert) }
    }

    /** Stores the user's decision for hidden transfers between own accounts. */
    fun resolveHiddenTransfers(pairs: List<OwnTransferMatcher.TransferPair>, asTransfer: Boolean) {
        if (pairs.isEmpty()) return
        core.launchIo {
            val both = pairs.flatMap { listOf(it.outgoing, it.incoming) }
            repository.insertTransactions(
                (if (asTransfer) pairs.flatMap { OwnTransferMatcher.toTransfers(it) } else both).map { it.copy(isTransferReviewed = true) }
            )
            val count = if (pairs.size == 1) "Umbuchung" else "${pairs.size} Umbuchungen"
            core.pushUndo(if (asTransfer) "$count zwischen deinen Konten übernommen" else "$count versteckt gelassen") {
                repository.insertTransactions(both)
            }
        }
    }

    /**
     * Turns the other side of [tx] back into a normal booking and returns its previous state for undo. A side the app
     * only added because the statement was missing disappears with the booking it was added for.
     */
    suspend fun releaseTransferPartner(tx: TransactionEntity): TransactionEntity? {
        val transactions = repository.getAllTransactionsOnce()
        val partner = OwnTransferMatcher.partnerLeftAlone(tx, transactions) ?: return null
        if (OwnTransferMatcher.isAddedSide(partner)) {
            repository.deleteTransactionById(partner.id)
        } else {
            OwnTransferMatcher.releasedPartner(tx, transactions)?.let { repository.upsertTransaction(it) }
        }
        return partner
    }

    /**
     * Gives the hidden transfer [tx], which is about to come back, its released other side again. Returns the previous
     * state of that booking for undo, null when the other side is still there or none fits for certain.
     */
    suspend fun reconnectTransferPartner(tx: TransactionEntity): TransactionEntity? {
        val transactions = repository.getAllTransactionsOnce()
        if (OwnTransferMatcher.partnerOf(tx.copy(isHidden = false), transactions) != null) return null
        val reconnected = OwnTransferMatcher.reconnectedPartner(tx, transactions) ?: return null
        repository.upsertTransaction(reconnected)
        return transactions.first { it.id == reconnected.id }
    }

    /** Gives the other side of the transfer [tx] the new amount and returns its previous state for undo. */
    suspend fun resizeTransferPartner(tx: TransactionEntity, newAmountCents: Long): TransactionEntity? {
        val partner = OwnTransferMatcher.partnerOf(tx, repository.getAllTransactionsOnce()) ?: return null
        repository.upsertTransaction(partner.copy(amountCents = newAmountCents))
        return partner
    }
}
