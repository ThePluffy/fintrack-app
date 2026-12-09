package com.example.domain

import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import kotlin.math.min

/**
 * Money in a booking that is not the user's own: shares fronted for others (IOUs) and costs paid out of an
 * income ("Versand für Verkauf"). Uses no other calculation object.
 */
object IouAndLinkedCostCalculations {

    /**
     * Costs linked to an income ("Versand für Verkauf", [TransactionEntity.costOfIncomeTxId]):
     * - [coveredByExpense]: cents of each cost expense paid out of its income (no longer own spending)
     * - [costByIncome]: cents deducted from each income, which then counts net (also towards its savings goal)
     */
    data class LinkedCostMaps(
        val coveredByExpense: Map<Long, Long>,
        val costByIncome: Map<Long, Long>
    )

    /**
     * Builds lookup maps for fronted IOU shares:
     * - first: total fronted cents per expenseTransactionId (always excluded from own expenses/budgets)
     * - second: total repaid cents per incoming settledByTransactionId (excluded from own income)
     */
    private fun buildIouShareMaps(iouShares: List<IouShareEntity>): Pair<Map<Long, Long>, Map<Long, Long>> {
        if (iouShares.isEmpty()) return emptyMap<Long, Long>() to emptyMap()
        val frontedByExp = mutableMapOf<Long, Long>()
        val repaidByInc = mutableMapOf<Long, Long>()
        for (share in iouShares) {
            if (share.amountCents <= 0L) continue
            frontedByExp[share.expenseTransactionId] = (frontedByExp[share.expenseTransactionId] ?: 0L) + share.amountCents
            val incId = share.settledByTransactionId
            if (share.isSettled && incId != null) {
                repaidByInc[incId] = (repaidByInc[incId] ?: 0L) + share.amountCents
            }
        }
        return frontedByExp to repaidByInc
    }

    /** Whether [tx] can carry costs: a visible variable income. */
    private fun canCarryCosts(tx: TransactionEntity): Boolean =
        !tx.isHidden && tx.type == TransactionType.INCOME && tx.fixedItemId == null

    /** Whether [tx] can be linked as a cost of an income: a visible variable expense. */
    fun canBeIncomeCost(tx: TransactionEntity): Boolean =
        !tx.isHidden && tx.type == TransactionType.EXPENSE && tx.fixedItemId == null

    /**
     * Links every visible variable expense with [TransactionEntity.costOfIncomeTxId] to its visible variable income.
     * The costs fill the income amount in chronological order; what goes beyond it stays normal own spending.
     */
    fun buildLinkedCostMaps(transactions: List<TransactionEntity>): LinkedCostMaps {
        val incomesById = transactions.filter(::canCarryCosts).associateBy { it.id }
        val covered = mutableMapOf<Long, Long>()
        val costs = mutableMapOf<Long, Long>()
        transactions
            .filter { canBeIncomeCost(it) && it.costOfIncomeTxId != null && incomesById.containsKey(it.costOfIncomeTxId) }
            .groupBy { it.costOfIncomeTxId!! }
            .forEach { (incomeId, expenses) ->
                var remaining = incomesById.getValue(incomeId).amountCents.coerceAtLeast(0L)
                expenses.sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id }).forEach { expense ->
                    val part = min(expense.amountCents.coerceAtLeast(0L), remaining)
                    remaining -= part
                    if (part > 0L) {
                        covered[expense.id] = part
                        costs[incomeId] = (costs[incomeId] ?: 0L) + part
                    }
                }
            }
        return LinkedCostMaps(covered, costs)
    }

    /**
     * [buildIouShareMaps] plus the income costs of [transactions]: first = cents per expense that are not own spending
     * (fronted for others or paid out of an income), second = cents per income that are not own income (repaid IOUs or
     * linked costs).
     */
    fun buildExclusionMaps(
        iouShares: List<IouShareEntity>,
        transactions: List<TransactionEntity>
    ): Pair<Map<Long, Long>, Map<Long, Long>> {
        val (frontedByExp, repaidByInc) = buildIouShareMaps(iouShares)
        val costs = buildLinkedCostMaps(transactions)
        if (costs.coveredByExpense.isEmpty()) return frontedByExp to repaidByInc
        val excludedExp = frontedByExp.toMutableMap()
        costs.coveredByExpense.forEach { (id, cents) -> excludedExp[id] = (excludedExp[id] ?: 0L) + cents }
        val excludedInc = repaidByInc.toMutableMap()
        costs.costByIncome.forEach { (id, cents) -> excludedInc[id] = (excludedInc[id] ?: 0L) + cents }
        return excludedExp to excludedInc
    }

    /** What a savings-goal income credits to its goal: its amount minus the costs linked to it. */
    fun netGoalCreditCents(income: TransactionEntity, costByIncome: Map<Long, Long>): Long =
        (income.amountCents - (costByIncome[income.id] ?: 0L)).coerceAtLeast(0L)
}
