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
import kotlin.math.abs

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
        val refundShares = BookingImpactCalculations.buildRefundShares(visibleTransactions, iouShares)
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
        val headroom = BudgetHeadroom(monthlyIncomeCents - monthlyFixedExpensesCents, existingBudgets, freeYearMoneyCents)
        val candidates = suggestions.mapNotNull { normalizeSuggestion(it, expenseCategories, existingBudgets) }
        val paired = pairStandaloneChanges(candidates, headroom)
        // Evaluate reductions & neutral/saving reallocations before pure increases so freed headroom is always respected
        return acceptWithinHeadroom(paired.sortedBy { it.netDelta }, headroom)
    }

    /** A usable AI suggestion with its category, period and how much it changes the budget total. */
    private data class BudgetCandidate(
        val sug: AiBudgetSuggestion,
        val targetCat: CategoryEntity,
        val existingTarget: BudgetEntity?,
        val reduceCat: CategoryEntity?,
        val period: String,
        val targetDelta: Long,
        val freedByReduce: Long
    ) {
        val netDelta: Long get() = targetDelta - freedByReduce
        val isPlainIncrease: Boolean get() = !sug.isReallocation && targetDelta > 0L
    }

    /**
     * Money left for budget changes: per month what income leaves after fixed costs and the existing monthly budgets,
     * per year the free year money plus twelve times the monthly headroom (if any). Accepted changes use it up.
     */
    private class BudgetHeadroom(
        private val availableForMonthlyBudgets: Long,
        existingBudgets: List<BudgetEntity>,
        private val freeYearMoneyCents: Long
    ) {
        private val initialMonthly =
            availableForMonthlyBudgets - existingBudgets.filter { it.period == BudgetPeriod.MONTHLY }.sumOf { it.limitCents }
        private val initialAnnual = freeYearMoneyCents.coerceAtLeast(0L) + initialMonthly.coerceAtLeast(0L) * 12L
        private var remainingMonthly = initialMonthly
        private var remainingAnnual = initialAnnual

        private fun hasMoneyFor(period: String): Boolean =
            if (period == BudgetPeriod.MONTHLY) availableForMonthlyBudgets > 0L
            else availableForMonthlyBudgets > 0L || freeYearMoneyCents > 0L

        /** Whether [candidate]'s increase fits into the headroom before any suggestion was accepted. */
        fun fitsAlone(candidate: BudgetCandidate): Boolean {
            val initial = if (candidate.period == BudgetPeriod.MONTHLY) initialMonthly else initialAnnual
            return hasMoneyFor(candidate.period) && candidate.targetDelta <= initial
        }

        /** Takes [candidate]'s net change from the headroom of its period; false (nothing taken) if it doesn't fit. */
        fun take(candidate: BudgetCandidate): Boolean {
            val net = candidate.netDelta
            val isMonthly = candidate.period == BudgetPeriod.MONTHLY
            if (net > 0L) {
                val remaining = if (isMonthly) remainingMonthly else remainingAnnual
                if (!hasMoneyFor(candidate.period) || net > remaining) return false
            } else if (candidate.sug.isReallocation && isMonthly && net == 0L && availableForMonthlyBudgets <= 0L) {
                // Net zero or net reduction: even when currently in deficit, ensure the resulting total budgets
                // after a reallocation don't exceed availableForMonthlyBudgets unless it actively reduces total budgets!
                return false
            }
            // net <= 0 increases or keeps the headroom
            if (isMonthly) remainingMonthly -= net else remainingAnnual -= net
            return true
        }
    }

    /** The expense category named [raw]: exact name first (ignoring case), else one containing it or contained in it. */
    private fun matchExpenseCategory(raw: String, expenseCategories: List<CategoryEntity>): CategoryEntity? {
        val needle = raw.trim()
        if (needle.isEmpty()) return null
        return expenseCategories.firstOrNull { it.name.trim().equals(needle, ignoreCase = true) }
            ?: expenseCategories.firstOrNull {
                it.name.contains(needle, ignoreCase = true) || needle.contains(it.name, ignoreCase = true)
            }
    }

    /**
     * Turns [sug] into a candidate with clean names (existing budget name as title, real category names, trimmed
     * reason, MONTHLY or ANNUAL), or null if it is unusable or changes less than 1 EUR.
     */
    private fun normalizeSuggestion(
        sug: AiBudgetSuggestion,
        expenseCategories: List<CategoryEntity>,
        existingBudgets: List<BudgetEntity>
    ): BudgetCandidate? {
        val cleanReason = sug.reason.trim()
        if (cleanReason.isBlank() || sug.suggestedLimitCents <= 0L) return null
        val targetCat = matchExpenseCategory(sug.categoryName, expenseCategories) ?: return null
        val period = if (sug.period.equals(BudgetPeriod.ANNUAL, ignoreCase = true)) BudgetPeriod.ANNUAL else BudgetPeriod.MONTHLY
        fun existingBudgetOf(cat: CategoryEntity) =
            existingBudgets.firstOrNull { it.categoryId == cat.id && it.period == period }
        val existingTarget = existingBudgetOf(targetCat)
        val targetDelta = sug.suggestedLimitCents - (existingTarget?.limitCents ?: 0L)
        val plain = BudgetCandidate(
            sug = sug.copy(
                title = existingTarget?.name ?: targetCat.name,
                categoryName = targetCat.name,
                period = period,
                reason = cleanReason,
                reduceCategoryName = "",
                reduceToLimitCents = 0L,
                reduceBudgetTitle = ""
            ),
            targetCat = targetCat,
            existingTarget = existingTarget,
            reduceCat = null,
            period = period,
            targetDelta = targetDelta,
            freedByReduce = 0L
        )
        if (!sug.isReallocation) return plain.takeIf { abs(targetDelta) >= 100L }

        val reduceCat = matchExpenseCategory(sug.reduceCategoryName, expenseCategories) ?: return null
        if (reduceCat.id == targetCat.id) return null
        val existingReduce = existingBudgetOf(reduceCat) ?: return null
        val reduceLimit = sug.reduceToLimitCents.coerceAtLeast(100L)
        val freed = existingReduce.limitCents - reduceLimit
        // Reallocation must genuinely lower the source budget (>= 1 EUR) and raise/create the target budget (>= 1 EUR)
        if (freed < 100L || targetDelta < 100L) return null
        return plain.copy(
            sug = plain.sug.copy(
                reduceCategoryName = reduceCat.name,
                reduceToLimitCents = reduceLimit,
                reduceBudgetTitle = existingReduce.name
            ),
            reduceCat = reduceCat,
            freedByReduce = freed
        )
    }

    /**
     * If the AI returned a standalone reduction and a standalone increase in the same period where the increase
     * wouldn't fit into the initial headroom on its own, pair them into one simultaneous reallocation suggestion
     * so they work regardless of array order AND cannot be applied half-way into a deficit! Paired ones come first,
     * then all others in their original order.
     */
    private fun pairStandaloneChanges(candidates: List<BudgetCandidate>, headroom: BudgetHeadroom): List<BudgetCandidate> {
        val consumed = mutableSetOf<Int>()
        val paired = mutableListOf<BudgetCandidate>()
        for ((i, increase) in candidates.withIndex()) {
            if (i in consumed || !increase.isPlainIncrease || headroom.fitsAlone(increase)) continue
            val partnerIdx = candidates.indices.firstOrNull { j ->
                j != i && j !in consumed && canFund(candidates[j], increase)
            } ?: continue
            consumed += i
            consumed += partnerIdx
            paired += combine(increase, candidates[partnerIdx])
        }
        return paired + candidates.filterIndexed { i, _ -> i !in consumed }
    }

    /** Whether [reducer] is a standalone reduction of another existing budget in the same period as [increase]. */
    private fun canFund(reducer: BudgetCandidate, increase: BudgetCandidate): Boolean =
        !reducer.sug.isReallocation &&
            reducer.period == increase.period &&
            reducer.existingTarget != null &&
            reducer.targetCat.id != increase.targetCat.id &&
            reducer.targetDelta < 0L

    /** [increase] as a reallocation that lowers [reducer]'s budget to its suggested limit. */
    private fun combine(increase: BudgetCandidate, reducer: BudgetCandidate): BudgetCandidate {
        val reduceBudget = reducer.existingTarget!!
        val combinedReason = if (increase.sug.reason.equals(reducer.sug.reason, ignoreCase = true)) {
            increase.sug.reason
        } else {
            "${reducer.sug.reason.trimEnd('.')} · ${increase.sug.reason}"
        }
        return increase.copy(
            sug = increase.sug.copy(
                reason = combinedReason,
                reduceCategoryName = reducer.targetCat.name,
                reduceToLimitCents = reducer.sug.suggestedLimitCents,
                reduceBudgetTitle = reduceBudget.name
            ),
            reduceCat = reducer.targetCat,
            freedByReduce = -reducer.targetDelta
        )
    }

    /** Accepts candidates in the given order while they fit the headroom; each budget is changed at most once. */
    private fun acceptWithinHeadroom(ordered: List<BudgetCandidate>, headroom: BudgetHeadroom): List<AiBudgetSuggestion> {
        val touchedKeys = mutableSetOf<Pair<Long, String>>()
        val accepted = mutableListOf<AiBudgetSuggestion>()
        for (cand in ordered) {
            val keys = listOfNotNull(cand.targetCat.id to cand.period, cand.reduceCat?.let { it.id to cand.period })
            if (keys.any { it in touchedKeys }) continue
            if (!headroom.take(cand)) continue
            touchedKeys += keys
            accepted += cand.sug
        }
        return accepted
    }
}
