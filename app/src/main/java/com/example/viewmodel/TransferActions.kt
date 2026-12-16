package com.example.viewmodel

import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.OwnTransferMatcher
import com.example.domain.PayPalTransferMatcher

/**
 * Transfers between own accounts and the PayPal debit / release decisions of [FinanzKompassViewModel].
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
        OwnTransferMatcher.partnerOf(tx, transactions)?.takeIf { OwnTransferMatcher.isAddedSide(it) }?.let { added ->
            repository.deleteTransactionById(added.id)
            return added
        }
        val released = OwnTransferMatcher.releasedPartner(tx, transactions) ?: return null
        repository.upsertTransaction(released)
        return transactions.firstOrNull { it.id == released.id }
    }

    /** Gives the other side of the transfer [tx] the new amount and returns its previous state for undo. */
    suspend fun resizeTransferPartner(tx: TransactionEntity, newAmountCents: Long): TransactionEntity? {
        val partner = OwnTransferMatcher.partnerOf(tx, repository.getAllTransactionsOnce()) ?: return null
        repository.upsertTransaction(partner.copy(amountCents = newAmountCents))
        return partner
    }

    // --- PayPal debits (transfers to the PayPal account) ---

    /** Stores the user's decision for debits that could not be matched automatically. */
    fun resolvePayPalDebits(debits: List<TransactionEntity>, asTransfer: Boolean) {
        if (debits.isEmpty()) return
        core.launchIo {
            val paypal = PayPalTransferMatcher.findPayPalAccount(repository.getAccountsOnce()) ?: return@launchIo
            debits.forEach {
                repository.upsertTransaction(
                    if (asTransfer) {
                        it.copy(type = TransactionType.TRANSFER, transferAccountId = paypal.id, isTransferReviewed = true)
                    } else {
                        it.copy(isTransferReviewed = true)
                    }
                )
            }
            val what = if (asTransfer) "Umbuchung" else "Ausgabe"
            val count = if (debits.size == 1) "PayPal-Abbuchung" else "${debits.size} PayPal-Abbuchungen"
            core.pushUndo("$count als $what übernommen") {
                debits.forEach { repository.upsertTransaction(it) }
            }
        }
    }

    /** Released PayPal reservations are hidden (restorable), real incomes are just not asked about again. */
    fun resolvePayPalReleases(releases: List<TransactionEntity>, isRealIncome: Boolean) {
        if (releases.isEmpty()) return
        core.launchIo {
            releases.forEach { repository.upsertTransaction(it.copy(isHidden = !isRealIncome, isTransferReviewed = true)) }
            val count = if (releases.size == 1) "PayPal-Rückbuchung" else "${releases.size} PayPal-Rückbuchungen"
            core.pushUndo(if (isRealIncome) "$count als Einnahme behalten" else "$count versteckt") {
                releases.forEach { repository.upsertTransaction(it) }
            }
        }
    }
}
