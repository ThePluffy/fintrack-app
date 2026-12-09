package com.example.domain

import com.example.ai.AiBudgetSuggestion
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType

/**
 * Budgets and categories: budget progress, reallocations (Umlegungen), category order by usage and the filter for
 * AI budget suggestions. Uses [BookingImpactCalculations] and [IouAndLinkedCostCalculations].
 */
object BudgetCalculations {

    /**
     * Sorts categories within each group (Ausgaben / Einnahmen) by transaction usage count descending,
     * preserving previous sortOrder and alphabetical order as tie-breakers, and assigns sequential sortOrder values.
     */
    fun sortCategoriesByUsage(
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>
    ): List<CategoryEntity> {
        val usageCounts = transactions
            .filter { !it.isHidden && it.categoryId != null }
            .groupingBy { it.categoryId!! }
            .eachCount()

        val comparator = compareByDescending<CategoryEntity> { usageCounts[it.id] ?: 0 }
            .thenBy { it.sortOrder }
            .thenBy { it.name.lowercase() }

        val expenses = categories
            .filter { !it.isIncome }
            .sortedWith(comparator)
            .mapIndexed { idx, cat -> cat.copy(sortOrder = idx) }
        val incomes = categories
            .filter { it.isIncome }
            .sortedWith(comparator)
            .mapIndexed { idx, cat -> cat.copy(sortOrder = idx) }
        return expenses + incomes
    }

    /**
     * Whether the reallocation (Umlegung) [alloc] raises [budget] in [yearMonth]: an annual budget for the whole
     * year, a monthly one only in its target month. The annual pool gives the money only once, so an allocation
     * without target month (annual budget switched to monthly, old backups) counts once as well: in the month it
     * was made, or January when that lies in another year.
     */
    fun allocationAppliesTo(alloc: BudgetAllocationEntity, budget: BudgetEntity, yearMonth: String): Boolean {
        if (alloc.budgetId != budget.id || alloc.year != DateUtils.yearOf(yearMonth)) return false
        if (budget.period == BudgetPeriod.ANNUAL) return true
        val target = alloc.targetYearMonth.ifBlank {
            DateUtils.yearMonthOfMillis(alloc.createdAt).takeIf { DateUtils.yearOf(it) == alloc.year }
                ?: DateUtils.formatYearMonthKey(alloc.year, 1)
        }
        return target == yearMonth
    }

    /**
     * Computes progress per budget for [selectedYearMonth] (or the full year for annual budgets).
     * Fixed costs (`fixedItemId != null`, including monthly, quarterly, semi-annual, and annual Fixposten)
     * are already tracked separately under Fixkosten and do not count against budgets – matching the
     * monthly breakdown in the Overview.
     */
    fun computeBudgetProgressList(
        budgets: List<BudgetEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        allocations: List<BudgetAllocationEntity>,
        selectedYearMonth: String,
        iouShares: List<IouShareEntity> = emptyList()
    ): List<BudgetProgress> {
        val visibleTransactions = transactions.filter { !it.isHidden }
        val (frontedByExp, repaidByInc) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, visibleTransactions)
        val refundShares = BookingImpactCalculations.buildRefundShares(visibleTransactions)
        val catMap = categories.associateBy { it.id }
        val selectedYear = DateUtils.yearOf(selectedYearMonth)

        return budgets.map { budget ->
            val extraAllocated = allocations
                .filter { allocationAppliesTo(it, budget, selectedYearMonth) }
                .sumOf { it.amountCents }

            var spent = 0L
            var refunded = 0L

            for (tx in visibleTransactions) {
                if (tx.categoryId != budget.categoryId) continue
                if (tx.fixedItemId != null) continue

                if (budget.period == BudgetPeriod.MONTHLY) {
                    if (tx.type == TransactionType.EXPENSE) {
                        spent += BookingImpactCalculations.expenseImpactForMonth(tx, selectedYearMonth, frontedByExp[tx.id] ?: 0L)
                    } else if (tx.type == TransactionType.REFUND) {
                        val share = BookingImpactCalculations.refundShareOf(tx, refundShares)
                        refunded += BookingImpactCalculations.refundImpactForMonth(tx, selectedYearMonth, share)
                    } else if (tx.type == TransactionType.INCOME && !BookingImpactCalculations.isAssignedToSavingsGoal(tx) &&
                        tx.incomeAllocationScope != IncomeAllocationScope.ANNUAL
                    ) {
                        // Income assigned to the annual budget goes to the annual pool, not into this month's budget
                        refunded += BookingImpactCalculations.incomeImpactForMonth(tx, selectedYearMonth, repaidByInc[tx.id] ?: 0L)
                    }
                } else {
                    // Annual budget aggregates the full selected year (including cross-year spread slices)
                    if (tx.type == TransactionType.EXPENSE) {
                        spent += BookingImpactCalculations.expenseImpactForYear(tx, selectedYear, frontedByExp[tx.id] ?: 0L)
                    } else if (tx.type == TransactionType.REFUND) {
                        val share = BookingImpactCalculations.refundShareOf(tx, refundShares)
                        refunded += BookingImpactCalculations.refundImpactForYear(tx, selectedYear, share)
                    } else if (tx.type == TransactionType.INCOME && !BookingImpactCalculations.isAssignedToSavingsGoal(tx)) {
                        refunded += BookingImpactCalculations.incomeImpactForYear(tx, selectedYear, repaidByInc[tx.id] ?: 0L)
                    }
                }
            }

            BudgetProgress(
                budget = budget,
                category = catMap[budget.categoryId],
                baseLimitCents = budget.limitCents,
                extraAllocatedCents = extraAllocated,
                effectiveLimitCents = budget.limitCents + extraAllocated,
                spentCents = spent,
                refundedCents = refunded
            )
        }.sortedWith(
            compareBy<BudgetProgress> { it.category?.sortOrder ?: Int.MAX_VALUE }
                .thenBy { it.budget.name.lowercase() }
        )
    }

    fun computeOverdrawnTotalCents(budgetProgressList: List<BudgetProgress>): Long {
        return budgetProgressList.sumOf { it.overdrawnCents }
    }

    /**
     * Post-filters AI budget suggestions:
     * 1) Preserves existing budget names (or clean category names for new budgets) so adopting never renames budgets.
     * 2) Supports simultaneous budget reallocations (lowering one budget while raising another in the same period),
     *    both when returned explicitly via [AiBudgetSuggestion.reduceCategoryName] and when returned as separate
     *    reduction + increase items in any order!
     * 3) Never allows net budget increases when monthly/annual income cannot cover them.
     * 4) Drops empty or no-op suggestions so AI hints stay hidden when there is nothing meaningful to say.
     */
    fun filterValidBudgetSuggestions(
        suggestions: List<AiBudgetSuggestion>,
        categories: List<CategoryEntity>,
        existingBudgets: List<BudgetEntity>,
        monthlyIncomeCents: Long,
        monthlyFixedExpensesCents: Long,
        freeYearMoneyCents: Long = 0L
    ): List<AiBudgetSuggestion> {
        val expenseCategories = categories.filter { !it.isIncome }
        fun matchExpenseCategory(raw: String): CategoryEntity? {
            val needle = raw.trim()
            if (needle.isEmpty()) return null
            return expenseCategories.firstOrNull { it.name.trim().equals(needle, ignoreCase = true) }
                ?: expenseCategories.firstOrNull {
                    it.name.contains(needle, ignoreCase = true) || needle.contains(it.name, ignoreCase = true)
                }
        }

        val availableForMonthlyBudgets = monthlyIncomeCents - monthlyFixedExpensesCents
        val existingMonthlyTotal = existingBudgets
            .filter { it.period == BudgetPeriod.MONTHLY }
            .sumOf { it.limitCents }
        val initialMonthlyHeadroom = availableForMonthlyBudgets - existingMonthlyTotal
        var remainingMonthlyHeadroom = initialMonthlyHeadroom
        var remainingAnnualHeadroom = freeYearMoneyCents.coerceAtLeast(0L) +
            initialMonthlyHeadroom.coerceAtLeast(0L) * 12L

        data class NormalizedCandidate(
            val sug: AiBudgetSuggestion,
            val targetCat: CategoryEntity,
            val existingTarget: BudgetEntity?,
            val reduceCat: CategoryEntity?,
            val existingReduce: BudgetEntity?,
            val period: String,
            val targetDelta: Long,
            val freedByReduce: Long
        ) {
            val netDelta: Long get() = targetDelta - freedByReduce
        }

        val rawCandidates = mutableListOf<NormalizedCandidate>()
        for (sug in suggestions) {
            val cleanReason = sug.reason.trim()
            if (cleanReason.isBlank() || sug.suggestedLimitCents <= 0L) continue
            val targetCat = matchExpenseCategory(sug.categoryName) ?: continue
            val normalizedPeriod = if (sug.period.equals(BudgetPeriod.ANNUAL, ignoreCase = true)) {
                BudgetPeriod.ANNUAL
            } else {
                BudgetPeriod.MONTHLY
            }
            val existingTarget = existingBudgets.firstOrNull {
                it.categoryId == targetCat.id && it.period == normalizedPeriod
            }
            val targetDelta = sug.suggestedLimitCents - (existingTarget?.limitCents ?: 0L)

            if (sug.isReallocation) {
                val reduceCat = matchExpenseCategory(sug.reduceCategoryName) ?: continue
                if (reduceCat.id == targetCat.id) continue
                val existingReduce = existingBudgets.firstOrNull {
                    it.categoryId == reduceCat.id && it.period == normalizedPeriod
                } ?: continue
                val reduceLimit = sug.reduceToLimitCents.coerceAtLeast(100L)
                val freed = existingReduce.limitCents - reduceLimit
                // Reallocation must genuinely lower the source budget (>= 1 EUR) and raise/create the target budget (>= 1 EUR)
                if (freed < 100L || targetDelta < 100L) continue
                rawCandidates.add(
                    NormalizedCandidate(
                        sug = sug.copy(
                            title = existingTarget?.name ?: targetCat.name,
                            categoryName = targetCat.name,
                            period = normalizedPeriod,
                            reason = cleanReason,
                            reduceCategoryName = reduceCat.name,
                            reduceToLimitCents = reduceLimit,
                            reduceBudgetTitle = existingReduce.name
                        ),
                        targetCat = targetCat,
                        existingTarget = existingTarget,
                        reduceCat = reduceCat,
                        existingReduce = existingReduce,
                        period = normalizedPeriod,
                        targetDelta = targetDelta,
                        freedByReduce = freed
                    )
                )
            } else {
                if (kotlin.math.abs(targetDelta) < 100L) continue
                rawCandidates.add(
                    NormalizedCandidate(
                        sug = sug.copy(
                            title = existingTarget?.name ?: targetCat.name,
                            categoryName = targetCat.name,
                            period = normalizedPeriod,
                            reason = cleanReason,
                            reduceCategoryName = "",
                            reduceToLimitCents = 0L,
                            reduceBudgetTitle = ""
                        ),
                        targetCat = targetCat,
                        existingTarget = existingTarget,
                        reduceCat = null,
                        existingReduce = null,
                        period = normalizedPeriod,
                        targetDelta = targetDelta,
                        freedByReduce = 0L
                    )
                )
            }
        }

        // If the AI returned a standalone reduction and a standalone increase in the same period where the increase
        // wouldn't fit into the initial headroom on its own, pair them into one simultaneous reallocation suggestion
        // so they work regardless of array order AND cannot be applied half-way into a deficit!
        val consumedIndices = mutableSetOf<Int>()
        val mergedCandidates = mutableListOf<NormalizedCandidate>()

        for (i in rawCandidates.indices) {
            if (i in consumedIndices) continue
            val cand = rawCandidates[i]
            if (!cand.sug.isReallocation && cand.targetDelta > 0L) {
                val standaloneFits = if (cand.period == BudgetPeriod.MONTHLY) {
                    availableForMonthlyBudgets > 0L && cand.targetDelta <= initialMonthlyHeadroom
                } else {
                    (availableForMonthlyBudgets > 0L || freeYearMoneyCents > 0L) && cand.targetDelta <= remainingAnnualHeadroom
                }
                if (!standaloneFits) {
                    val partnerIdx = rawCandidates.indices.firstOrNull { j ->
                        j != i && j !in consumedIndices &&
                            !rawCandidates[j].sug.isReallocation &&
                            rawCandidates[j].period == cand.period &&
                            rawCandidates[j].existingTarget != null &&
                            rawCandidates[j].targetCat.id != cand.targetCat.id &&
                            rawCandidates[j].targetDelta < 0L
                    }
                    if (partnerIdx != null) {
                        val reducer = rawCandidates[partnerIdx]
                        val reduceBudget = reducer.existingTarget!!
                        val freed = -reducer.targetDelta
                        consumedIndices.add(i)
                        consumedIndices.add(partnerIdx)
                        val combinedReason = if (cand.sug.reason.equals(reducer.sug.reason, ignoreCase = true)) {
                            cand.sug.reason
                        } else {
                            "${reducer.sug.reason.trimEnd('.')} · ${cand.sug.reason}"
                        }
                        mergedCandidates.add(
                            cand.copy(
                                sug = cand.sug.copy(
                                    reason = combinedReason,
                                    reduceCategoryName = reducer.targetCat.name,
                                    reduceToLimitCents = reducer.sug.suggestedLimitCents,
                                    reduceBudgetTitle = reduceBudget.name
                                ),
                                reduceCat = reducer.targetCat,
                                existingReduce = reduceBudget,
                                freedByReduce = freed
                            )
                        )
                        continue
                    }
                }
            }
        }
        rawCandidates.indices.filter { it !in consumedIndices }.forEach { mergedCandidates.add(rawCandidates[it]) }

        // Evaluate reductions & neutral/saving reallocations before pure increases so freed headroom is always respected
        val ordered = mergedCandidates.sortedBy { it.netDelta }
        val touchedKeys = mutableSetOf<Pair<Long, String>>()
        val accepted = mutableListOf<AiBudgetSuggestion>()

        for (cand in ordered) {
            val targetKey = cand.targetCat.id to cand.period
            val reduceKey = cand.reduceCat?.let { it.id to cand.period }
            if (targetKey in touchedKeys || (reduceKey != null && reduceKey in touchedKeys)) continue

            val net = cand.netDelta
            if (net > 0L) {
                if (cand.period == BudgetPeriod.MONTHLY) {
                    if (availableForMonthlyBudgets <= 0L || net > remainingMonthlyHeadroom) continue
                    remainingMonthlyHeadroom -= net
                } else {
                    if ((availableForMonthlyBudgets <= 0L && freeYearMoneyCents <= 0L) || net > remainingAnnualHeadroom) continue
                    remainingAnnualHeadroom -= net
                }
            } else {
                // Net zero or net reduction: even when currently in deficit, ensure the resulting total budgets
                // after a reallocation don't exceed availableForMonthlyBudgets unless it actively reduces total budgets!
                if (cand.sug.isReallocation && cand.period == BudgetPeriod.MONTHLY && net == 0L && availableForMonthlyBudgets <= 0L) {
                    continue
                }
                if (cand.period == BudgetPeriod.MONTHLY) {
                    remainingMonthlyHeadroom -= net // net <= 0 -> increases or keeps headroom
                } else {
                    remainingAnnualHeadroom -= net
                }
            }

            touchedKeys.add(targetKey)
            if (reduceKey != null) touchedKeys.add(reduceKey)
            accepted.add(cand.sug)
        }
        return accepted
    }
}
