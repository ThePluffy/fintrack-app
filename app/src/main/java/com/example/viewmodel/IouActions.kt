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

    fun saveIouSharesForExpense(expenseTx: TransactionEntity, inputs: List<IouShareInput>) {
        core.launchIo {
            val previousShares = repository.getIouSharesForExpenseOnce(expenseTx.id)
            val (settledInputs, openInputs) = inputs.filter { it.amountCents > 0L }.partition { it.isSettled }
            // One open row per person: two rows with the same (or no) name are the same lent money
            val validInputs = settledInputs + openInputs.groupBy { it.personName.trim() }.values.map { rows ->
                rows.first().copy(amountCents = rows.sumOf { it.amountCents })
            }
            val totalFronted = validInputs.sumOf { it.amountCents }
            if (totalFronted > expenseTx.amountCents) {
                core.emitMessage("Du kannst nicht mehr zurückbekommen, als du ausgegeben hast.")
                return@launchIo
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
            core.pushUndo(label) {
                repository.deleteIouSharesForExpense(expenseTx.id)
                if (previousShares.isNotEmpty()) {
                    repository.upsertIouShares(previousShares)
                }
            }
            core.checkAndNotifyBudgets(expenseTx.yearMonth)
        }
    }

    fun settleIouShareDirect(share: IouShareEntity, creditCashAccount: Boolean) {
        core.launchIo {
            val current = repository.getIouSharesOnce().firstOrNull { it.id == share.id } ?: return@launchIo
            if (current.isSettled) return@launchIo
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
            core.pushUndo("${CurrencyUtils.formatEuro(current.amountCents)} zurückbekommen (${current.displayName})") {
                repository.upsertIouShare(current)
                previousCashAccount?.let { repository.upsertAccount(it) }
            }
        }
    }

    fun settleIouShareWithTransaction(share: IouShareEntity, repaymentTx: TransactionEntity) {
        core.launchIo {
            val current = repository.getIouSharesOnce().firstOrNull { it.id == share.id } ?: return@launchIo
            if (current.isSettled) return@launchIo
            val repayment = repository.getAllTransactionsOnce().firstOrNull { it.id == repaymentTx.id } ?: return@launchIo
            val undo = repository.atomically { LentMoneyRepayments(repository).payBack(current, repayment) }
            core.pushUndo("Verliehenes Geld (${current.displayName}) mit Eingang verknüpft") {
                repository.atomically { undo.revert() }
            }
        }
    }
}
