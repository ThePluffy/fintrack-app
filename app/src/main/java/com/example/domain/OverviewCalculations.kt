package com.example.domain

import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.MonthlyTotalCalculations.CategoryPeriodNet
import kotlin.math.roundToLong

private const val MAX_INDIVIDUAL_BUDGET_SEGMENTS = 4

/**
 * The overview of a month: income, fixed costs, budgets and free money with the bar segments, the daily
 * allowance and the planned free money. Builds on [MonthlyTotalCalculations] and [BudgetCalculations].
 */
object OverviewCalculations {

    fun computePlannedFreeMoneySummary(
        selectedYearMonth: String,
        fixedItems: List<FixedItemEntity>,
        overview: OverviewSummary,
        budgets: List<BudgetEntity> = emptyList(),
        allocations: List<BudgetAllocationEntity> = emptyList()
    ): PlannedFreeMoneySummary {
        val plannedIncome = fixedItems
            .filter { it.type == FixedItemType.INCOME && FixedItemCalculations.isFixedItemActiveInMonth(it, selectedYearMonth) }
            .sumOf { it.monthlyEquivalentCents() }
        val plannedFixed = fixedItems
            .filter { it.type == FixedItemType.EXPENSE && FixedItemCalculations.isFixedItemActiveInMonth(it, selectedYearMonth) }
            .sumOf { it.monthlyEquivalentCents() }
        val monthlyBudgets = budgets.filter { it.period == BudgetPeriod.MONTHLY }
        val plannedMonthlyBudgets = monthlyBudgets.sumOf { it.limitCents }
        val extraAllocatedMonthly = allocations
            .filter { alloc -> monthlyBudgets.any { BudgetCalculations.allocationAppliesTo(alloc, it, selectedYearMonth) } }
            .sumOf { it.amountCents }
        return PlannedFreeMoneySummary(
            plannedFixedIncomeCents = plannedIncome,
            plannedFixedExpensesCents = plannedFixed,
            plannedMonthlyBudgetsCents = plannedMonthlyBudgets,
            extraAllocatedMonthlyCents = extraAllocatedMonthly,
            budgetSpentCents = overview.budgetSpentCents,
            unbudgetedSpentCents = overview.unbudgetedVariableExpensesCents,
            excessRefundCents = overview.unbudgetedExcessRefundCents
        )
    }

    fun computeOverviewSummary(
        selectedYearMonth: String,
        financialMonthStartDay: Int,
        fixedItems: List<FixedItemEntity>,
        budgets: List<BudgetEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        allocations: List<BudgetAllocationEntity>,
        todayDateKey: Int = DateUtils.currentDateKey(),
        iouShares: List<IouShareEntity> = emptyList()
    ): OverviewSummary {
        val remainingDays = DateUtils.remainingDaysInFinancialMonth(
            selectedYearMonth,
            financialMonthStartDay,
            todayDateKey
        )
        val (frontedByExp, repaidByInc) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions)
        val totalIncome = MonthlyTotalCalculations.computeMonthlyIncomeCents(selectedYearMonth, fixedItems, transactions, categories, budgets, iouShares)
        val fixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents(selectedYearMonth, fixedItems, transactions)

        val monthlyProgress = BudgetCalculations.computeBudgetProgressList(
            budgets = budgets.filter { it.period == BudgetPeriod.MONTHLY },
            categories = categories,
            transactions = transactions,
            allocations = allocations,
            selectedYearMonth = selectedYearMonth,
            iouShares = iouShares
        )
        val budgetedCategoryIds = monthlyProgress.map { it.budget.categoryId }.toSet()
        val annualCatIds = MonthlyTotalCalculations.annualScopedCategoryIds(categories, budgets)

        // Budgets only count variable bookings (Fixposten are already part of fixedExp)
        val budgetSpent = monthlyProgress.sumOf { it.netSpentCents }

        val monthlyNets = MonthlyTotalCalculations.computeMonthlyVariableCategoryNets(selectedYearMonth, transactions, categories, budgets, iouShares)
        val unbudgetedNets = monthlyNets.filterKeys { it == null || it !in budgetedCategoryIds }.values
        val unbudgetedCategoryIds = unbudgetedNets
            .filter { it.netExpenseCents > 0L || it.excessRefundCents > 0L }
            .map { it.categoryId }
            .toSet()
        val signedNetUnbudgeted = unbudgetedNets.sumOf { it.netExpenseCents } -
            unbudgetedNets.sumOf { it.excessRefundCents }
        val netUnbudgeted = signedNetUnbudgeted.coerceAtLeast(0L)
        val budgetedExcessRefunds = monthlyNets
            .filterKeys { it != null && it in budgetedCategoryIds }
            .values
            .sumOf { it.excessRefundCents }
        val netMonthlyExcessRefunds = (-signedNetUnbudgeted).coerceAtLeast(0L) + budgetedExcessRefunds

        // Net annual-category expenses occurring in the selected month (informational badge only)
        val annualMonthExpByCat = mutableMapOf<Long, Long>()
        val annualMonthRefByCat = mutableMapOf<Long, Long>()
        val annualMonthIncByCat = mutableMapOf<Long, Long>()
        val annualMonthCats = mutableSetOf<Long>()
        val refundShares = BookingImpactCalculations.buildRefundShares(transactions)
        for (tx in transactions) {
            if (tx.isHidden) continue
            if (tx.fixedItemId != null) continue
            val catId = tx.categoryId ?: continue
            if (catId !in annualCatIds) continue
            when (tx.type) {
                TransactionType.EXPENSE -> {
                    val impact = BookingImpactCalculations.expenseImpactForMonth(tx, selectedYearMonth, frontedByExp[tx.id] ?: 0L)
                    if (impact > 0L) {
                        annualMonthCats.add(catId)
                        annualMonthExpByCat[catId] = (annualMonthExpByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.REFUND -> {
                    val impact = BookingImpactCalculations.refundImpactForMonth(tx, selectedYearMonth, BookingImpactCalculations.refundShareOf(tx, refundShares))
                    if (impact > 0L) {
                        annualMonthCats.add(catId)
                        annualMonthRefByCat[catId] = (annualMonthRefByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.INCOME -> {
                    val ownInc = BookingImpactCalculations.incomeImpactForMonth(tx, selectedYearMonth, repaidByInc[tx.id] ?: 0L)
                    if (!BookingImpactCalculations.isAssignedToSavingsGoal(tx) && ownInc > 0L) {
                        annualMonthCats.add(catId)
                        annualMonthIncByCat[catId] = (annualMonthIncByCat[catId] ?: 0L) + ownInc
                    }
                }
            }
        }
        val annualMonthNets = annualMonthCats.map { catId ->
            CategoryPeriodNet(
                categoryId = catId,
                grossExpenseCents = annualMonthExpByCat[catId] ?: 0L,
                refundCents = annualMonthRefByCat[catId] ?: 0L,
                variableIncomeCents = annualMonthIncByCat[catId] ?: 0L
            )
        }
        val netAnnualInMonth = (
            annualMonthNets.sumOf { it.netExpenseCents } -
                annualMonthNets.sumOf { it.excessRefundCents }
            ).coerceAtLeast(0L)

        val available = totalIncome - fixedExp - budgetSpent - signedNetUnbudgeted + budgetedExcessRefunds

        val segments = mutableListOf<BarSegment>()
        if (fixedExp > 0L) {
            segments.add(
                BarSegment(
                    id = "fixed",
                    label = "Fixkosten",
                    amountCents = fixedExp,
                    colorHex = "#857AF5",
                    targetTab = 2
                )
            )
        }
        // Only money that is really spent; the unspent rest of a budget is still part of "Frei".
        // The first budgets are shown individually, all further ones together with
        // the unbudgeted spending as "Weitere Ausgaben".
        val spentBudgets = monthlyProgress.filter { it.netSpentCents > 0L }
        spentBudgets.take(MAX_INDIVIDUAL_BUDGET_SEGMENTS).forEach { bp ->
            segments.add(
                BarSegment(
                    id = "budget_${bp.budget.id}",
                    label = bp.budget.name,
                    amountCents = bp.netSpentCents,
                    colorHex = bp.budget.colorHex,
                    targetTab = 3,
                    targetBudgetId = bp.budget.id,
                    categoryIds = setOf(bp.budget.categoryId)
                )
            )
        }
        val restBudgets = spentBudgets.drop(MAX_INDIVIDUAL_BUDGET_SEGMENTS)
        val otherExpenses = restBudgets.sumOf { it.netSpentCents } + netUnbudgeted
        if (otherExpenses > 0L) {
            val restCategoryIds = restBudgets.map { it.budget.categoryId }.toSet()
            segments.add(
                BarSegment(
                    id = "other",
                    label = "Weitere Ausgaben",
                    amountCents = otherExpenses,
                    colorHex = "#F59E0B",
                    targetTab = 3,
                    categoryIds = if (netUnbudgeted > 0L) restCategoryIds + unbudgetedCategoryIds else restCategoryIds
                )
            )
        }
        if (available > 0L) {
            segments.add(
                BarSegment(
                    id = "free",
                    label = "Frei",
                    amountCents = available,
                    colorHex = "#34D3C5",
                    targetTab = 1
                )
            )
        }

        val variableExpenseSegments = mutableListOf<BarSegment>()
        spentBudgets
            .sortedByDescending { it.netSpentCents }
            .forEach { bp ->
                variableExpenseSegments.add(
                    BarSegment(
                        id = "budget_${bp.budget.id}",
                        label = bp.budget.name,
                        amountCents = bp.netSpentCents,
                        colorHex = bp.budget.colorHex,
                        targetTab = 3,
                        targetBudgetId = bp.budget.id,
                        categoryIds = setOf(bp.budget.categoryId)
                    )
                )
            }
        if (netUnbudgeted > 0L) {
            variableExpenseSegments.add(
                BarSegment(
                    id = "unbudgeted",
                    label = "Weitere Ausgaben",
                    amountCents = netUnbudgeted,
                    colorHex = "#94A3B8",
                    targetTab = 3,
                    categoryIds = unbudgetedCategoryIds
                )
            )
        }

        val todayYm = DateUtils.formatYearMonthKey(todayDateKey / 10000, (todayDateKey / 100) % 100)
        // remainingDays counts the days after today; a future month has no "today" in it, all its days are left already
        val inclusiveDaysLeft = (if (selectedYearMonth == todayYm) remainingDays + 1 else remainingDays).coerceAtLeast(1)
        // With a month start other than the 1st the days run until the day before the next start: the money for
        // them has to follow the same period (Fixposten belong to the period in which they are due)
        val periodMoney = if (selectedYearMonth == todayYm) {
            available + financialPeriodFixedAdjustment(fixedItems, todayDateKey, financialMonthStartDay)
        } else {
            available
        }
        val dailyAvailable = when {
            selectedYearMonth < todayYm -> 0L
            periodMoney <= 0L -> 0L
            else -> (periodMoney / inclusiveDaysLeft.toDouble()).roundToLong()
        }

        return OverviewSummary(
            selectedYearMonth = selectedYearMonth,
            remainingDays = remainingDays,
            totalMonthlyIncomeCents = totalIncome,
            fixedExpensesCents = fixedExp,
            budgetSpentCents = budgetSpent,
            unbudgetedVariableExpensesCents = netUnbudgeted,
            availableCents = available,
            segments = segments,
            annualCategoryExpensesInMonthCents = netAnnualInMonth,
            annualCategoryIdsInMonth = annualMonthCats.toSet(),
            variableCategoryIds = segments.filter { it.id != "fixed" && it.id != "free" }
                .flatMap { it.categoryIds }
                .toSet(),
            variableExpenseSegments = variableExpenseSegments,
            unbudgetedExcessRefundCents = netMonthlyExcessRefunds,
            dailyAvailableCents = dailyAvailable
        )
    }

    /**
     * Correction of the calendar month's free money to the financial period of [todayDateKey] (month start
     * [startDay], e.g. payday on the 15th). Before the start day the period ends this month: Fixposten due from the
     * start day on already belong to the next period. From the start day on the period reaches into next month:
     * that month's Fixposten due before the start day are paid from today's money. 0 for a month start on the 1st.
     */
    internal fun financialPeriodFixedAdjustment(fixedItems: List<FixedItemEntity>, todayDateKey: Int, startDay: Int): Long {
        val start = startDay.coerceIn(1, 28)
        if (start == 1) return 0L
        val todayYm = DateUtils.formatYearMonthKey(todayDateKey / 10000, (todayDateKey / 100) % 100)
        val today = todayDateKey % 100
        fun signed(item: FixedItemEntity): Long =
            if (item.type == FixedItemType.INCOME) item.monthlyEquivalentCents() else -item.monthlyEquivalentCents()
        return if (today < start) {
            -fixedItems.filter { FixedItemCalculations.isFixedItemActiveInMonth(it, todayYm) && it.dayOfMonth >= start }.sumOf(::signed)
        } else {
            val nextYm = DateUtils.addMonths(todayYm, 1)
            fixedItems.filter { FixedItemCalculations.isFixedItemActiveInMonth(it, nextYm) && it.dayOfMonth < start }.sumOf(::signed)
        }
    }
}
