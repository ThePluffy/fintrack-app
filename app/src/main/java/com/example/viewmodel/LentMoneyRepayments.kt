package com.example.viewmodel

import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.IouMatcher
import com.example.domain.IouShareChanges

/**
 * Keeps the link between money that came in and the lent money ([IouShareEntity]) it pays back. Every change returns
 * an [Undo] that restores exactly the rows it touched.
 */
class LentMoneyRepayments(private val repository: FinanceRepository) {

    class Undo internal constructor(private val steps: List<suspend () -> Unit>) {
        suspend fun revert() = steps.asReversed().forEach { it() }
    }

    /** Pays [share] back with what is left of [repayment]; a rest stays open. */
    suspend fun payBack(share: IouShareEntity, repayment: TransactionEntity): Undo {
        val steps = mutableListOf<suspend () -> Unit>()
        payBack(share, repayment, steps)
        return Undo(steps)
    }

    /** Opens everything the booking [repaymentTxId] paid back. */
    suspend fun release(repaymentTxId: Long): Undo {
        val steps = mutableListOf<suspend () -> Unit>()
        val all = repository.getIouSharesOnce()
        apply(IouMatcher.reopen(all, repaymentTxId), all, steps)
        return Undo(steps)
    }

    /**
     * Brings the link in line with the saved booking [tx]: a refund pays back [repaidShareId] (null = nothing), an
     * income keeps what it already paid back, any other booking pays back nothing. Lent money follows a changed amount.
     */
    suspend fun update(tx: TransactionEntity, repaidShareId: Long?): Undo {
        val steps = mutableListOf<suspend () -> Unit>()
        val all = repository.getIouSharesOnce()
        val current = all.filter { it.isSettled && it.settledByTransactionId == tx.id }
        val wanted = wantedRepayments(tx, repaidShareId, current, all)
        if (wanted.toSet() == current.toSet() && stillFits(tx, current, all)) return Undo(steps)

        apply(IouMatcher.reopen(all, tx.id), all, steps)
        wanted.map { it.expenseTransactionId to it.personName }.distinct().forEach { (expenseId, person) ->
            repository.getIouSharesForExpenseOnce(expenseId)
                .filter { !it.isSettled && it.personName == person }
                .forEach { payBack(it, tx, steps) }
        }
        return Undo(steps)
    }

    /** Whether [update] would change anything for the saved booking [tx]; only reads. */
    suspend fun wouldChange(tx: TransactionEntity, repaidShareId: Long?): Boolean {
        val all = repository.getIouSharesOnce()
        val current = all.filter { it.isSettled && it.settledByTransactionId == tx.id }
        return wantedRepayments(tx, repaidShareId, current, all).toSet() != current.toSet() || !stillFits(tx, current, all)
    }

    /** The lent money [tx] should pay back, [current] being what it pays back now. */
    private fun wantedRepayments(
        tx: TransactionEntity,
        repaidShareId: Long?,
        current: List<IouShareEntity>,
        all: List<IouShareEntity>
    ): List<IouShareEntity> = when (tx.type) {
        TransactionType.INCOME -> current
        TransactionType.REFUND -> {
            val chosen = repaidShareId?.let { id -> all.firstOrNull { it.id == id } }
            when {
                chosen == null -> emptyList()
                chosen in current -> listOf(chosen) + (current - chosen)
                chosen.isSettled -> current
                else -> listOf(chosen)
            }
        }
        else -> emptyList()
    }

    /** Not more paid back than came in, and no open rest the booking could still cover. */
    private fun stillFits(tx: TransactionEntity, paidBack: List<IouShareEntity>, all: List<IouShareEntity>): Boolean {
        val sum = paidBack.sumOf { it.amountCents }
        if (sum > tx.amountCents) return false
        return sum == tx.amountCents || paidBack.none { paid ->
            all.any { !it.isSettled && it.expenseTransactionId == paid.expenseTransactionId && it.personName == paid.personName }
        }
    }

    private suspend fun payBack(share: IouShareEntity, repayment: TransactionEntity, steps: MutableList<suspend () -> Unit>) {
        val all = repository.getIouSharesOnce()
        val used = all.filter { it.isSettled && it.settledByTransactionId == repayment.id }.sumOf { it.amountCents }
        val changes = IouMatcher.payBack(share, repayment.id, repayment.amountCents - used, System.currentTimeMillis())
        apply(changes, all, steps)
    }

    private suspend fun apply(changes: IouShareChanges, before: List<IouShareEntity>, steps: MutableList<suspend () -> Unit>) {
        if (changes.upserts.isEmpty() && changes.deletes.isEmpty()) return
        val touchedIds = (changes.upserts + changes.deletes).map { it.id }.toSet()
        val previous = before.filter { it.id in touchedIds }
        changes.deletes.forEach { repository.deleteIouShare(it) }
        val created = changes.upserts.mapNotNull { row ->
            val id = repository.upsertIouShare(row)
            if (row.id == 0L) row.copy(id = id) else null
        }
        steps += {
            created.forEach { repository.deleteIouShare(it) }
            repository.upsertIouShares(previous)
        }
    }
}
