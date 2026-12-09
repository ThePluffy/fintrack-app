package com.example.viewmodel

import com.example.data.model.AccountEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.ui.sheets.IouShareInput

/**
 * Auslagen-Tracker of [FinanzKompassViewModel]: IOU shares of an expense and their settlement.
 */
class IouActions(private val core: ViewModelCore) {

    private val repository = core.repository

    // --- Auslagen-Tracker (IOU Shares) ---

    fun saveIouSharesForExpense(expenseTx: TransactionEntity, inputs: List<IouShareInput>) {
        core.launchIo {
            val previousShares = repository.getIouSharesForExpenseOnce(expenseTx.id)
            val validInputs = inputs
                .filter { it.personName.trim().isNotBlank() && it.amountCents > 0L }
            val totalFronted = validInputs.sumOf { it.amountCents }
            if (totalFronted > expenseTx.amountCents) {
                core.emitMessage("Auslage übersteigt die Gesamtausgabe.")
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
                "Auslage für „${expenseTx.merchantName}“ entfernt"
            } else {
                "Auslage (${CurrencyUtils.formatEuro(totalFronted)}) für „${expenseTx.merchantName}“ gespeichert"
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
            core.pushUndo("Auslage von ${current.personName} (${CurrencyUtils.formatEuro(current.amountCents)}) erledigt") {
                repository.upsertIouShare(current)
                previousCashAccount?.let { repository.upsertAccount(it) }
            }
        }
    }

    fun settleIouShareWithTransaction(share: IouShareEntity, repaymentTx: TransactionEntity) {
        core.launchIo {
            val current = repository.getIouSharesOnce().firstOrNull { it.id == share.id } ?: return@launchIo
            if (current.isSettled) return@launchIo
            val updated = current.copy(
                isSettled = true,
                settledByTransactionId = repaymentTx.id,
                settledAt = System.currentTimeMillis()
            )
            repository.upsertIouShare(updated)
            core.pushUndo("Auslage von ${current.personName} mit Eingang verknüpft") {
                repository.upsertIouShare(current)
            }
        }
    }
}
