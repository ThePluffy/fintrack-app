package com.example.data.repository

import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.IouAndLinkedCostCalculations

/** What each savings-goal income in [incomeIds] credits to its goal: incomeId -> (goalId, net cents after its costs). */
internal fun goalCreditsFor(
    incomeIds: Set<Long>,
    transactions: Collection<TransactionEntity>
): Map<Long, Pair<Long, Long>> {
    if (incomeIds.isEmpty()) return emptyMap()
    val costByIncome = IouAndLinkedCostCalculations.buildLinkedCostMaps(transactions.toList()).costByIncome
    return transactions
        .filter { it.id in incomeIds && !it.isHidden && it.type == TransactionType.INCOME && it.savingsGoalId != null }
        .mapNotNull { tx ->
            val net = IouAndLinkedCostCalculations.netGoalCreditCents(tx, costByIncome)
            if (net > 0L) tx.id to (tx.savingsGoalId!! to net) else null
        }
        .toMap()
}

/**
 * Moves savings-goal progress ([SavingsGoalEntity.currentCents]) along with bookings changed together, each given as
 * (previous, updated) with null for "not there". The credit of an income depends on the costs linked to it
 * ([TransactionEntity.costOfIncomeTxId]), so every income touched by the changes is compared before and after.
 * Works whether the changes are already written or not. Returns the goals as they were, for Undo.
 */
internal suspend fun FinanceRepository.syncSavingsGoalsForChanges(
    changes: List<Pair<TransactionEntity?, TransactionEntity?>>
): List<SavingsGoalEntity> {
    val relevant = changes.filter { (old, new) -> old != new && (old ?: new) != null }
    if (relevant.isEmpty()) return emptyList()
    val affectedIncomeIds = relevant
        .flatMap { (old, new) -> listOfNotNull(old, new) }
        .flatMap { tx -> listOfNotNull(tx.id.takeIf { tx.type == TransactionType.INCOME && it != 0L }, tx.costOfIncomeTxId) }
        .toSet()
    if (affectedIncomeIds.isEmpty()) return emptyList()

    val current = getAllTransactionsOnce().associateBy { it.id }
    val before = current.toMutableMap()
    val after = current.toMutableMap()
    for ((old, new) in relevant) {
        val id = (new ?: old)!!.id
        if (old != null) before[id] = old else before.remove(id)
        if (new != null) after[id] = new else after.remove(id)
    }
    val oldCredits = goalCreditsFor(affectedIncomeIds, before.values)
    val newCredits = goalCreditsFor(affectedIncomeIds, after.values)
    if (oldCredits == newCredits) return emptyList()

    val deltas = mutableMapOf<Long, Long>()
    oldCredits.values.forEach { (goalId, cents) -> deltas[goalId] = (deltas[goalId] ?: 0L) - cents }
    newCredits.values.forEach { (goalId, cents) -> deltas[goalId] = (deltas[goalId] ?: 0L) + cents }

    val allGoals = getSavingsGoalsOnce()
    val snapshots = mutableListOf<SavingsGoalEntity>()
    for ((goalId, delta) in deltas) {
        if (delta == 0L) continue
        val goal = allGoals.firstOrNull { it.id == goalId } ?: continue
        snapshots.add(goal)
        upsertSavingsGoal(goal.copy(currentCents = (goal.currentCents + delta).coerceAtLeast(0L)))
    }
    return snapshots
}
