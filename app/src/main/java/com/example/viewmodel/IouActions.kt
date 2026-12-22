package com.example.viewmodel

import com.example.data.model.AccountEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.displayName
import com.example.ui.sheets.IouShareInput

/**
 * Lent money ("Verliehenes Geld") of [FinanzKompassViewModel]: IOU shares of an expense and their settlement.
 */
class IouActions(private val core: ViewModelCore) {

    private val repository = core.repository

    /** An undo step, offered once all writes of the action have landed. */
    private class Done(val label: String, val revert: suspend () -> Unit)

    /** Runs all writes of [action] together or not at all. Returns whether it did anything (null = nothing to do). */
    private suspend fun runNow(action: suspend () -> Done?): Boolean {
        val done = repository.atomically(action) ?: return false
        core.pushUndo(done.label) { repository.atomically(done.revert) }
        return true
    }

    fun saveIouSharesForExpense(shown: TransactionEntity, inputs: List<IouShareInput>) {
        core.launchIo {
            if (runNow { saveShares(shown, inputs) }) core.checkAndNotifyBudgets(shown.yearMonth)
        }
    }

    private suspend fun saveShares(shown: TransactionEntity, inputs: List<IouShareInput>): Done? {
        val expenseTx = core.storedBooking(shown) ?: return null
        val previousShares = repository.getIouSharesForExpenseOnce(expenseTx.id)
        val (settledInputs, openInputs) = inputs.filter { it.amountCents > 0L }.partition { it.isSettled }
        // One open row per person: two rows with the same (or no) name are the same lent money
        val validInputs = settledInputs + openInputs.groupBy { it.personName.trim() }.values.map { rows ->
            rows.first().copy(amountCents = rows.sumOf { it.amountCents })
        }
        val totalFronted = validInputs.sumOf { it.amountCents }
        if (totalFronted > expenseTx.amountCents) {
            core.emitMessage("Du kannst nicht mehr zurückbekommen, als du ausgegeben hast.")
            return null
        }
        repository.deleteIouSharesForExpense(expenseTx.id)
        val now = System.currentTimeMillis()
        val savedEntities = if (validInputs.isEmpty()) {
            emptyList()
        } else {
            val toInsert = validInputs.map { inp ->
                IouShareEntity(
                    id = 0L,
                    expenseTransactionId = expenseTx.id,
                    personName = inp.personName.trim(),
                    amountCents = inp.amountCents,
                    isSettled = inp.isSettled,
                    settledByTransactionId = inp.settledByTransactionId,
                    settledAt = inp.settledAt,
                    createdAt = now
                )
            }
            repository.upsertIouShares(toInsert)
            repository.getIouSharesForExpenseOnce(expenseTx.id)
        }

        val label = if (savedEntities.isEmpty()) {
            "„${expenseTx.merchantName}“ zählt nicht mehr als verliehen"
        } else {
            "${CurrencyUtils.formatEuro(totalFronted)} von „${expenseTx.merchantName}“ als verliehen gespeichert"
        }
        return Done(label) {
            repository.deleteIouSharesForExpense(expenseTx.id)
            if (previousShares.isNotEmpty()) {
                repository.upsertIouShares(previousShares)
            }
        }
    }

    fun settleIouShareDirect(share: IouShareEntity, creditCashAccount: Boolean) {
        core.launchIo { runNow { settleDirect(share, creditCashAccount) } }
    }

    private suspend fun settleDirect(share: IouShareEntity, creditCashAccount: Boolean): Done? {
        val current = repository.getIouSharesOnce().firstOrNull { it.id == share.id } ?: return null
        if (current.isSettled) return null
        var previousCashAccount: AccountEntity? = null
        if (creditCashAccount) {
            val cashAcc = CashDepositMatcher.findCashAccount(repository.getAccountsOnce())
            if (cashAcc != null) {
                previousCashAccount = cashAcc
                repository.upsertAccount(
                    cashAcc.copy(
                        initialBalanceCents = cashAcc.initialBalanceCents + current.amountCents,
                        balanceAnchorCents = cashAcc.balanceAnchorCents?.plus(current.amountCents)
                    )
                )
            }
        }
        val updated = current.copy(
            isSettled = true,
            settledByTransactionId = null,
            settledAt = System.currentTimeMillis()
        )
        repository.upsertIouShare(updated)
        return Done("${CurrencyUtils.formatEuro(current.amountCents)} zurückbekommen (${current.displayName})") {
            repository.upsertIouShare(current)
            previousCashAccount?.let { repository.upsertAccount(it) }
        }
    }

    fun settleIouShareWithTransaction(share: IouShareEntity, repaymentTx: TransactionEntity) {
        core.launchIo {
            runNow {
                val current = repository.getIouSharesOnce().firstOrNull { it.id == share.id && !it.isSettled } ?: return@runNow null
                val repayment = repository.getAllTransactionsOnce().firstOrNull { it.id == repaymentTx.id } ?: return@runNow null
                val undo = LentMoneyRepayments(repository).payBack(current, repayment)
                Done("Verliehenes Geld (${current.displayName}) mit Eingang verknüpft") { undo.revert() }
            }
        }
    }
}
